package com.nuvio.tv.ui.screens.player

import android.util.Log
import com.nuvio.tv.R
import com.nuvio.tv.core.debrid.DirectDebridPlayableResult
import com.nuvio.tv.core.player.StreamAutoPlaySelector
import com.nuvio.tv.data.local.PlayerSettings
import com.nuvio.tv.data.local.StreamAutoPlayMode
import com.nuvio.tv.domain.model.Stream
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

private const val SOURCE_FALLBACK_POLL_COUNT = 30
private const val SOURCE_FALLBACK_POLL_INTERVAL_MS = 500L
internal const val FORK_MAX_FAILURES_PER_ADDON_BEFORE_SKIP = 2
internal const val FORK_HTTP_FALLBACK_MAX_SOURCES = 4

/**
 * Startup HTTP status codes that indicate a broken/unavailable stream on the server side
 * (e.g. StremThru 500 panic, 404/410 removed, 502/503/504 gateway errors) where retrying
 * the same URL or switching ExoPlayer->MPV will not help.
 */
internal fun isStartupHttpSourceFailure(httpStatusCode: Int?): Boolean =
    httpStatusCode != null && (httpStatusCode == 404 || httpStatusCode == 410 || httpStatusCode in 500..599)

/**
 * Cross-addon jumping is safe when the stream was auto-selected or came from the primary
 * (first-ordered) addon. When the user manually picked a secondary addon (e.g. a dedicated
 * dubbed manifest), fallback stays within that addon instead of surprising them with another.
 */
internal fun shouldAllowCrossAddonFallback(
    isAutoSelected: Boolean,
    failedAddonName: String?,
    installedAddonOrder: List<String>
): Boolean {
    if (isAutoSelected) return true
    if (failedAddonName.isNullOrBlank()) return true
    if (installedAddonOrder.isEmpty()) return false
    return installedAddonOrder.first() == failedAddonName
}

/**
 * Treats a source that shows no first frame within the configured start-up time as failed, so it
 * falls back to the next matching source. It has an effect only where that fallback applies. It
 * runs for both engines; the mpv startup watchdog keeps its own limits, so whichever fires first
 * starts the fallback.
 */
internal fun PlayerRuntimeController.scheduleSourceStartupTimeout() {
    sourceStartupTimeoutJob?.cancel()
    val url = currentStreamUrl
    sourceStartupTimeoutJob = scope.launch {
        val timeoutSeconds = streamAutoPlayFallbackStartupTimeoutSeconds
        delay(timeoutSeconds * 1_000L)
        if (hasRenderedFirstFrame || currentStreamUrl != url) return@launch
        if (_uiState.value.error != null || isInBackground) return@launch
        // The last source allowed keeps loading, as it would without the fallback.
        if (sourceFallbackAttempts >= streamAutoPlayFallbackMaxSources) return@launch
        val message = context.getString(R.string.player_error_source_startup_timeout, timeoutSeconds)
        if (tryFallbackToNextSourceAfterError(message)) {
            Log.w(PlayerRuntimeController.TAG, "Source showed no first frame in ${timeoutSeconds}s, falling back")
        }
    }
}

/**
 * Starts the fallback over for a stream that replaced the playing one in place, such as the next
 * episode. Only a stream auto source selection picked falls back, [autoSelection] then holds the
 * sources tried before it, and the count belongs to the episode the sources were tried for.
 */
internal fun PlayerRuntimeController.restartSourceFallback(
    playbackUrl: String,
    autoSelection: SourceFallbackHandoff.TriedSources?
) {
    sourceFallbackJob?.cancel()
    autoSelectedSourceUrl = playbackUrl.takeIf { url ->
        autoSelection != null && url.isNotBlank() && !url.startsWith("torrent://")
    }
    sourceFallbackAttempts = autoSelection?.attempts ?: 0
    sourceFallbackTriedKeys.clear()
    sourceFallbackFailedAddonCounts.clear()
    autoSelection?.let { tried -> sourceFallbackTriedKeys += tried.keys }
}

/** Shows [errorMessage] as the playback error unless the next matching source is tried instead. */
internal fun PlayerRuntimeController.showErrorUnlessSourceFallback(
    errorMessage: String,
    httpStatusCode: Int? = null
) {
    if (tryFallbackToNextSourceAfterError(errorMessage, httpStatusCode = httpStatusCode)) return
    _uiState.update {
        it.copy(
            error = errorMessage,
            isBuffering = false,
            showLoadingOverlay = false,
            showPauseOverlay = false
        )
    }
}

/**
 * When a source fails before playback starts, quietly plays the next matching source:
 * - For auto-selected sources with fallback enabled, follows the configured fallback settings.
 * - Fork: for startup HTTP failures (404, 410, 5xx) on HTTP streams, activates even when
 *   auto-fallback is off or engine failover is on (switching ExoPlayer->MPV cannot fix HTTP 500),
 *   and skips an addon after [FORK_MAX_FAILURES_PER_ADDON_BEFORE_SKIP] failures so playback
 *   falls through to the next addon (e.g. Usenet -> Debrid).
 *
 * Returns `true` when a fallback was started and the error must not be shown yet.
 */
internal fun PlayerRuntimeController.tryFallbackToNextSourceAfterError(
    errorMessage: String,
    httpStatusCode: Int? = null
): Boolean {
    if (sourceFallbackJob?.isActive == true) return true
    if (hasRenderedFirstFrame && !tunneledFirstFrameAssumed) return false
    val failedUrl = currentStreamUrl
    if (failedUrl.isBlank()) return false

    val isHttpUrl = failedUrl.startsWith("http://", ignoreCase = true) ||
        failedUrl.startsWith("https://", ignoreCase = true)
    val httpSourceFailure = isHttpUrl && isStartupHttpSourceFailure(httpStatusCode)
    val wasAutoSelected = failedUrl == autoSelectedSourceUrl
    val regularFallbackAllowed =
        streamAutoPlayFallbackActive && !autoSwitchInternalPlayerOnErrorEnabled && wasAutoSelected
    if (!regularFallbackAllowed && !httpSourceFailure) return false

    val maxSources = if (httpSourceFailure) {
        maxOf(streamAutoPlayFallbackMaxSources, FORK_HTTP_FALLBACK_MAX_SOURCES)
    } else {
        streamAutoPlayFallbackMaxSources
    }
    if (sourceFallbackAttempts >= maxSources) {
        // The last source tried was saved for reuse when it started playing, but it failed.
        streamCacheKey?.let { key -> scope.launch { streamLinkCacheDataStore.remove(key) } }
        return false
    }
    val videoId = currentVideoId ?: contentId ?: return false

    val state = _uiState.value
    val failedAddonName = currentAddonName
    val failedInfoHash = state.currentStreamInfoHash ?: navigationArgs.infoHash
    sourceFallbackTriedKeys += "url:$failedUrl"
    if (!failedAddonName.isNullOrBlank()) {
        sourceFallbackFailedAddonCounts[failedAddonName] =
            (sourceFallbackFailedAddonCounts[failedAddonName] ?: 0) + 1
    }
    val season = currentSeason
    val episode = currentEpisode

    sourceFallbackJob = scope.launch {
        showRecoveryOverlay()
        // Joins the shared source search, so results the stream screen already found are reused.
        loadSourceStreams(forceRefresh = false)
        val settings = playerSettingsDataStore.playerSettings.first()
        val installedAddonOrder = streamAddonsFor(videoId).map { it.displayName }
        val installedAddonNames = installedAddonOrder.toSet()
        val allowCrossAddon = shouldAllowCrossAddonFallback(
            isAutoSelected = wasAutoSelected,
            failedAddonName = failedAddonName,
            installedAddonOrder = installedAddonOrder
        )

        var polls = 0
        while (sourceFallbackAttempts < maxSources) {
            val sources = _uiState.value
            val searchDone = !sources.isLoadingSourceStreams &&
                (sources.sourceAllStreams.isNotEmpty() || sources.sourceStreamsError != null)
            val next = nextSourceFallbackCandidate(
                streams = sources.sourceAllStreams,
                settings = settings,
                installedAddonNames = installedAddonNames,
                triedKeys = sourceFallbackTriedKeys,
                failedAddonName = failedAddonName,
                failedInfoHash = failedInfoHash,
                failedAddonCounts = sourceFallbackFailedAddonCounts,
                allowCrossAddon = allowCrossAddon,
                fallbackFromManualOnHttpError = httpSourceFailure,
                allowDeprioritizedFallback = searchDone || polls >= SOURCE_FALLBACK_POLL_COUNT
            )
            if (next == null) {
                if (searchDone || polls >= SOURCE_FALLBACK_POLL_COUNT) break
                delay(SOURCE_FALLBACK_POLL_INTERVAL_MS)
                polls++
                continue
            }
            sourceFallbackTriedKeys += next.sourceFallbackKey()
            sourceFallbackAttempts++

            val playable = (directDebridResolver.resolveToPlayableStream(next, season, episode)
                as? DirectDebridPlayableResult.Success)?.stream
            val url = playable?.getStreamUrl()
            if (playable == null || url.isNullOrBlank() || url == failedUrl || "url:$url" in sourceFallbackTriedKeys) {
                if (next.addonName.isNotBlank()) {
                    sourceFallbackFailedAddonCounts[next.addonName] =
                        (sourceFallbackFailedAddonCounts[next.addonName] ?: 0) + 1
                }
                Log.d(PlayerRuntimeController.TAG, "Fallback source from ${next.addonName} has no new playable link, trying the next one")
                continue
            }
            val failedCount = failedAddonName?.let { sourceFallbackFailedAddonCounts[it] } ?: 0
            Log.i(
                PlayerRuntimeController.TAG,
                "SourceFallback: http=$httpStatusCode failedAddon=$failedAddonName($failedCount) " +
                    "crossAddon=$allowCrossAddon -> ${playable.name ?: playable.addonName} from ${playable.addonName}"
            )
            switchToSourceStream(playable)
            if (wasAutoSelected) {
                autoSelectedSourceUrl = currentStreamUrl
            }
            sourceFallbackTriedKeys += "url:$currentStreamUrl"
            return@launch
        }

        // The last source that failed may have been saved for reuse.
        streamCacheKey?.let { streamLinkCacheDataStore.remove(it) }
        _uiState.update {
            it.copy(
                error = errorMessage,
                isBuffering = false,
                showLoadingOverlay = false,
                showPauseOverlay = false
            )
        }
    }
    return true
}

/**
 * The best stream auto source selection would pick from [streams], leaving out the sources
 * already tried and other copies of the torrent that failed.
 *
 * Fork: when an addon reaches [maxFailuresPerAddonBeforeSkip] failures in this fallback run and
 * [allowCrossAddon] is true, streams from other addons are preferred first so a broken addon
 * (e.g. StremThru returning HTTP 500 across multiple links) falls through to the next addon.
 */
internal fun nextSourceFallbackCandidate(
    streams: List<Stream>,
    settings: PlayerSettings,
    installedAddonNames: Set<String>,
    triedKeys: Set<String>,
    failedAddonName: String?,
    failedInfoHash: String?,
    failedAddonCounts: Map<String, Int> = emptyMap(),
    maxFailuresPerAddonBeforeSkip: Int = FORK_MAX_FAILURES_PER_ADDON_BEFORE_SKIP,
    allowCrossAddon: Boolean = true,
    fallbackFromManualOnHttpError: Boolean = false,
    allowDeprioritizedFallback: Boolean = true
): Stream? {
    val untried = streams.filterNot { stream ->
        stream.sourceFallbackKey() in triedKeys ||
            (failedInfoHash != null && stream.addonName == failedAddonName &&
                stream.getEffectiveInfoHash().equals(failedInfoHash, ignoreCase = true))
    }
    val effectiveMode = if (fallbackFromManualOnHttpError && settings.streamAutoPlayMode == StreamAutoPlayMode.MANUAL) {
        StreamAutoPlayMode.FIRST_STREAM
    } else {
        settings.streamAutoPlayMode
    }
    fun selectFrom(pool: List<Stream>): Stream? = StreamAutoPlaySelector.selectAutoPlayStream(
        streams = pool,
        mode = effectiveMode,
        regexPattern = settings.streamAutoPlayRegex,
        source = settings.streamAutoPlaySource,
        installedAddonNames = installedAddonNames,
        selectedAddons = settings.streamAutoPlaySelectedAddons,
        selectedPlugins = settings.streamAutoPlaySelectedPlugins
    )

    if (!allowCrossAddon && !failedAddonName.isNullOrBlank()) {
        return selectFrom(untried.filter { it.addonName == failedAddonName })
    }

    val deprioritizedAddons = failedAddonCounts
        .filterValues { it >= maxFailuresPerAddonBeforeSkip }
        .keys
    if (deprioritizedAddons.isEmpty()) {
        return selectFrom(untried)
    }

    val preferred = selectFrom(untried.filterNot { it.addonName in deprioritizedAddons })
    if (preferred != null) return preferred
    return if (allowDeprioritizedFallback) selectFrom(untried) else null
}

/** Identifies a source across fresh, prepared and resolved copies of the same stream. */
internal fun Stream.sourceFallbackKey(): String =
    getEffectiveInfoHash()?.lowercase()?.let { hash -> "torrent:$addonName:$hash:${getEffectiveFileIdx() ?: -1}" }
        ?: getStreamUrl()?.let { url -> "url:$url" }
        ?: "meta:$addonName:${name.orEmpty()}:${description.orEmpty()}"
