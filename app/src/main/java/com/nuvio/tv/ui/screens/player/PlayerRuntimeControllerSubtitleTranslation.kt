package com.nuvio.tv.ui.screens.player

import android.util.Log
import com.nuvio.tv.domain.model.Subtitle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Fork: follows a subtitle that the SubMaker addon is still translating with AI.
 *
 * While a translation runs, SubMaker serves the lines done so far plus a last cue reading
 * "TRADUÇÃO EM ANDAMENTO" / "TRANSLATION IN PROGRESS" and (lucasbay fork) a line such as
 * "Progresso: 54% (500/923 falas) · traduzido até 00:30:00". The player polls it, shows the
 * percentage and reloads the subtitle as it grows, then says when it is ready.
 */
internal object SubtitleTranslationProgress {
    private val IN_PROGRESS_MARKERS = listOf("TRADUÇÃO EM ANDAMENTO", "TRANSLATION IN PROGRESS")
    // SubMaker answers with this cue when the user already has too many translations running.
    private val QUEUE_MARKERS = listOf("traduções simultâneas", "concurrent translations")
    private val PROGRESS_LINE = Regex("""Progresso:\s*(\d{1,3})%(?:.*?traduzido até\s*([0-9:]+))?""")

    data class Status(val percent: Int?, val translatedUntil: String?, val queued: Boolean = false)

    /** URLs that SubMaker translates on demand. */
    fun isTranslationUrl(url: String): Boolean = url.contains("/translate/")

    /** The in-progress status, or null when the subtitle is complete (no marker). */
    fun parse(body: String): Status? {
        if (QUEUE_MARKERS.any { body.contains(it, ignoreCase = true) }) return Status(null, null, queued = true)
        if (IN_PROGRESS_MARKERS.none { body.contains(it) }) return null
        val match = PROGRESS_LINE.find(body)
        return Status(
            percent = match?.groupValues?.get(1)?.toIntOrNull()?.coerceIn(0, 99) ?: 0,
            translatedUntil = match?.groupValues?.get(2)?.takeIf { it.isNotBlank() }
        )
    }

    fun label(status: Status): String =
        if (status.queued) "Legenda na fila: aguardando outra tradução terminar"
        else "Traduzindo legenda: ${status.percent ?: 0}%"
}

/**
 * Fork: SubMaker's "Traduzir" buttons are not subtitles. Fetching one makes the server run a paid AI
 * translation, so only an explicit pick by the user may load them: never auto-selection, never AutoSync.
 * The "PT-BR · IA" entry (id "ready_…") is the translation made for this episode and may be auto-selected.
 */
internal fun Subtitle.isOnDemandTranslation(): Boolean =
    url.contains("/translate/") && !id.startsWith("ready_")

/** Any SubMaker translation URL (on-demand or ready): AutoSync must not fetch them as alternatives. */
internal fun Subtitle.isAddonTranslationUrl(): Boolean = url.contains("/translate/")

/** Addon subtitles the player may pick on its own. */
internal fun List<Subtitle>.autoSelectable(): List<Subtitle> = filterNot { it.isOnDemandTranslation() }

private const val TRANSLATION_POLL_MS = 5_000L
private const val TRANSLATION_RELOAD_MIN_MS = 30_000L // subtitle reloads stay rare so it does not flicker
private const val TRANSLATION_MAX_POLLS_TOTAL = 720 // ~1 h
private const val TRANSLATION_READY_NOTICE_MS = 5_000L

/** Starts (or stops) following the selected addon subtitle. Called on every addon subtitle selection. */
internal fun PlayerRuntimeController.watchSubtitleTranslationIfNeeded(subtitle: Subtitle) {
    if (!SubtitleTranslationProgress.isTranslationUrl(subtitle.url)) {
        stopSubtitleTranslationWatch()
        return
    }
    // A reload by the watcher itself re-selects the same subtitle: keep the running watcher.
    if (subtitleTranslationWatchUrl == subtitle.url && subtitleTranslationWatchJob?.isActive == true) return

    stopSubtitleTranslationWatch()
    subtitleTranslationWatchUrl = subtitle.url
    subtitleTranslationWatchJob = scope.launch {
        var lastReloadedPercent: Int? = null
        var lastReloadAt = System.currentTimeMillis()
        repeat(TRANSLATION_MAX_POLLS_TOTAL) { poll ->
            // The selection itself just loaded the subtitle: wait before asking again.
            if (poll > 0) delay(TRANSLATION_POLL_MS) else delay(3_000L)
            if (_uiState.value.selectedAddonSubtitle?.url != subtitle.url && poll > 0) {
                _uiState.update { it.copy(subtitleTranslationStatus = null) }
                return@launch
            }
            val body = try {
                downloadSubtitleBody(subtitle.url, subtitle.lang, subtitle.headers)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(PlayerRuntimeController.TAG, "SubtitleTranslation: poll failed: ${e.message}")
                null
            }
            if (body != null) {
                val status = SubtitleTranslationProgress.parse(body)
                if (status == null) {
                    // Done: load the full subtitle (unless the first poll already had it) and say so.
                    if (poll > 0) reloadAddonSubtitle(subtitle)
                    if (poll > 0) {
                        _uiState.update { it.copy(subtitleTranslationStatus = "Legenda traduzida pronta ✓") }
                        delay(TRANSLATION_READY_NOTICE_MS)
                    }
                    _uiState.update { it.copy(subtitleTranslationStatus = null) }
                    Log.i(PlayerRuntimeController.TAG, "SubtitleTranslation: complete after $poll polls")
                    return@launch
                }
                _uiState.update { it.copy(subtitleTranslationStatus = SubtitleTranslationProgress.label(status)) }
                val now = System.currentTimeMillis()
                val dueForReload = now - lastReloadAt >= TRANSLATION_RELOAD_MIN_MS
                if (dueForReload && (status.queued || status.percent != lastReloadedPercent)) {
                    reloadAddonSubtitle(subtitle)
                    lastReloadedPercent = status.percent
                    lastReloadAt = now
                }
            }
        }
        _uiState.update { it.copy(subtitleTranslationStatus = null) }
    }
}

internal fun PlayerRuntimeController.stopSubtitleTranslationWatch() {
    subtitleTranslationWatchJob?.cancel()
    subtitleTranslationWatchJob = null
    subtitleTranslationWatchUrl = null
    if (_uiState.value.subtitleTranslationStatus != null) {
        _uiState.update { it.copy(subtitleTranslationStatus = null) }
    }
}

/** Loads the newest version of an addon subtitle that is already selected. */
private fun PlayerRuntimeController.reloadAddonSubtitle(subtitle: Subtitle) {
    if (_uiState.value.selectedAddonSubtitle?.url != subtitle.url) return
    Log.d(PlayerRuntimeController.TAG, "SubtitleTranslation: reloading ${subtitle.id}")
    _uiState.update { it.copy(selectedAddonSubtitle = null) }
    selectAddonSubtitle(subtitle)
}
