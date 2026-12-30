@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.nuvio.tv.ui.screens.player

import android.os.SystemClock
import android.widget.Toast
import androidx.media3.common.C
import androidx.media3.common.ColorInfo
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.nuvio.tv.R
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield

/** Main thread only. Player identity fences all asynchronous callbacks, including old streams. */
internal class SportSession(private val owner: PlayerRuntimeController) {
    val mode = MutableStateFlow(SportMode.ORIGINAL)
    private var active: ExoPlayer? = null
    private var activeUrl: String? = null

    private fun matches(player: ExoPlayer) =
        active === player && owner._exoPlayer === player && activeUrl == owner.currentStreamUrl
    private var effect: SportVideoEffect? = null
    private var watch: Job? = null
    private var recovering = false

    private fun message(id: Int) {
        if (!owner.isInBackground) Toast.makeText(owner.context, id, Toast.LENGTH_SHORT).show()
    }

    fun cycle() {
        val player = owner._exoPlayer ?: return
        if (!SportPolicy.event(owner.contentType) || owner.isUsingMpvEngine() || owner.isReleasingPlayer ||
            owner.isInBackground || recovering || owner.isPartySynced) return
        when (mode.value) {
            SportMode.STARTING -> return
            SportMode.ORIGINAL -> {
                if (!owner.hasRenderedFirstFrame || player.playbackState != Player.STATE_READY ||
                    owner.activeAssVideoEffect != null ||
                    !eligible(player)) {
                    message(R.string.sport_video_unavailable)
                    return
                }
                restart(player, enable = true)
            }
            SportMode.COMPARE -> {
                if (!matches(player)) return
                effect?.compare = false
                mode.value = SportMode.ENHANCED
                message(R.string.sport_video_on)
            }
            SportMode.ENHANCED -> if (matches(player)) restart(player, enable = false)
        }
    }

    // Empty effects leave Media3's processing graph running. Recreate the native path on exit.
    private fun restart(player: ExoPlayer?, enable: Boolean, startPaused: Boolean = false) {
        if (owner._exoPlayer !== player || owner.isReleasingPlayer || owner.isInBackground) return
        val paused = startPaused || owner.userPausedManually ||
            (player != null && owner.hasRenderedFirstFrame && !player.playWhenReady && player.playerError == null)
        val state = owner._uiState.value
        val position = SportPolicy.resumePosition(
            live = state.isLive || player?.isCurrentMediaItemLive == true,
            pending = state.pendingSeekPosition,
            current = player?.currentPosition ?: 0L,
            seekable = player?.isCurrentMediaItemSeekable == true
        )
        owner.releasePlayer(flushPlaybackState = false, keepTorrentStream = true)
        owner._uiState.update { it.copy(pendingSeekPosition = position, showLoadingOverlay = it.loadingOverlayEnabled) }
        owner.initializePlayer(
            url = owner.currentStreamUrl,
            headers = owner.currentHeaders,
            overrideInternalPlayerEngine = owner.runtimeInternalPlayerEngineOverride,
            startPaused = paused,
            sportCompare = enable
        )
    }

    fun detach() {
        watch?.cancel()
        watch = null
        active = null
        activeUrl = null
        effect = null
        recovering = false
        mode.value = SportMode.ORIGINAL
    }

    fun attach(player: ExoPlayer) {
        mode.value = SportMode.STARTING
        active = player
        activeUrl = owner.currentStreamUrl
        val shader = SportVideoEffect()
        effect = shader
        player.setVideoEffects(listOf(shader))
        watch = owner.scope.launch {
            val guard = SportFrameWatch()
            var readySince = -1L
            while (matches(player)) {
                delay(1000)
                if (!matches(player)) break
                val now = SystemClock.elapsedRealtime()
                if (owner.isInBackground || player.playbackState != Player.STATE_READY) {
                    readySince = -1L
                    guard.sample(now, false, 0, 0)
                    continue
                }
                if (!owner.hasRenderedFirstFrame) {
                    if (readySince < 0) readySince = now
                    if (now - readySince >= 8_000) recover(player)
                    continue
                }
                val stats = player.videoDecoderCounters ?: continue
                stats.ensureUpdated()
                if (guard.sample(now, player.isPlaying, stats.renderedOutputBufferCount, stats.droppedBufferCount)) {
                    recover(player)
                }
            }
        }
    }

    fun onFrame(player: ExoPlayer) {
        if (!matches(player) || recovering || mode.value != SportMode.STARTING) return
        mode.value = SportMode.COMPARE
        message(R.string.sport_video_split)
    }

    fun checkFormat(player: ExoPlayer, format: Format) {
        if (player === active && !supported(format)) recover(player)
    }

    fun onError(player: ExoPlayer, error: PlaybackException): Boolean {
        if (!matches(player) || owner.isInBackground || owner.isReleasingPlayer) return false
        return SportPolicy.videoError(error.errorCode) && recover(player)
    }

    // The builder can fail before there is a player or effect to detach.
    // Called outside renderer callbacks, only for the still-current trial.
    fun recoverOpening(player: ExoPlayer?, startPaused: Boolean) {
        if (owner.isInBackground) {
            owner.pendingBackgroundCrashRecovery = true
            return
        }
        message(R.string.sport_video_fallback)
        restart(player, enable = false, startPaused = startPaused)
    }

    fun recover(player: ExoPlayer): Boolean {
        if (!matches(player) || owner.isInBackground || owner.isReleasingPlayer) return false
        if (recovering) return true
        recovering = true
        val token = owner.afrPreflightGate.token()
        owner.scope.launch {
            yield() // Never release the renderer from inside its callback.
            if (!matches(player)) return@launch
            recovering = false
            if (!owner.afrPreflightGate.isCurrent(token) || owner.isInBackground || owner.isReleasingPlayer) return@launch
            message(R.string.sport_video_fallback)
            restart(player, enable = false)
        }
        return true
    }

    private fun eligible(player: ExoPlayer): Boolean {
        val current = player.videoFormat ?: return false
        if (!supported(current) || player.currentMediaItem?.localConfiguration?.drmConfiguration != null) return false
        // Refuse mixed HDR/4K ladders before creating a GL surface, even on a lower rendition.
        return player.currentTracks.groups.filter { it.type == C.TRACK_TYPE_VIDEO && it.isSelected }.all { group ->
            (0 until group.length).all { i ->
                !group.isTrackSelected(i) || supported(group.getTrackFormat(i))
            }
        }
    }

    private fun supported(f: Format): Boolean {
        val hdr = ColorInfo.isTransferHdr(f.colorInfo) || f.colorInfo?.hdrStaticInfo != null ||
            f.colorInfo?.colorSpace == C.COLOR_SPACE_BT2020 || f.sampleMimeType == MimeTypes.VIDEO_DOLBY_VISION ||
            f.codecs?.startsWith("dv", ignoreCase = true) == true
        return SportPolicy.supported(f.width, f.height, f.frameRate, hdr, f.drmInitData != null || f.cryptoType != C.CRYPTO_TYPE_NONE)
    }
}
