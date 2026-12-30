@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.nuvio.tv.ui.screens.player

import androidx.media3.common.PlaybackException

/** One explicitly requested trial per playback. No account or global player preference. */
internal enum class SportMode { ORIGINAL, STARTING, COMPARE, ENHANCED }

internal object SportPolicy {
    fun event(type: String?) = type.equals("sport", true) || type.equals("sports", true)

    fun supported(width: Int, height: Int, fps: Float, hdr: Boolean, protected: Boolean): Boolean =
        !hdr && !protected && width in 160..1920 && height in 90..1080 &&
            width >= height && fps <= 60.1f

    // Fit within HD, preserve aspect ratio. Never request more than 1.5x in either axis.
    fun outputWidth(w: Int, h: Int): Int =
        minOf(w * 3 / 2, 1920, 1080 * w / h).coerceAtLeast(w)

    // A failed startup may not yet have a timeline. Keep the pending same-source seek until READY.
    fun resumePosition(live: Boolean, pending: Long?, current: Long, seekable: Boolean): Long? =
        if (live) null else pending?.takeIf { it >= 0L } ?: current.takeIf { seekable && it > 0L }

    fun canRetryOpening(trial: Boolean, current: Boolean, sameSource: Boolean, samePlayer: Boolean, releasing: Boolean) =
        trial && current && sameSource && samePlayer && !releasing

    fun videoError(code: Int): Boolean = when (code) {
        PlaybackException.ERROR_CODE_VIDEO_FRAME_PROCESSOR_INIT_FAILED,
        PlaybackException.ERROR_CODE_VIDEO_FRAME_PROCESSING_FAILED,
        PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
        PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED,
        PlaybackException.ERROR_CODE_DECODING_FAILED,
        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED -> true
        else -> false
    }

    fun preferMotion(height: Int, fps: Float) = height in 720..1080 && fps in 1f..48.99f

    fun smoothOption(width: Int, height: Int, fps: Float, bitrate: Int, budget: Long): Boolean =
        width in 1280..1920 && height in 720..1080 && fps in 49f..60.1f && bitrate > 0 && bitrate <= budget
}

/** Observe intervals of uninterrupted playback, ignoring startup, seeks and pauses. */
internal class SportFrameWatch {
    private var lastTime = -1L
    private var lastRendered = 0
    private var lastDropped = 0
    private var badWindows = 0

    fun sample(now: Long, playing: Boolean, rendered: Int, dropped: Int): Boolean {
        if (!playing || rendered < lastRendered || dropped < lastDropped) {
            // Start a fresh window immediately when MediaCodec replaces its counters.
            lastTime = if (playing) now else -1L
            lastRendered = rendered
            lastDropped = dropped
            badWindows = 0
            return false
        }
        if (lastTime >= 0 && now - lastTime < 2_000) return false
        val shown = rendered - lastRendered
        val lost = dropped - lastDropped
        val valid = lastTime >= 0 && now - lastTime <= 3_500
        lastTime = now
        lastRendered = rendered
        lastDropped = dropped
        if (!valid) {
            badWindows = 0
            return false
        }
        if (shown == 0) return true
        badWindows = if (lost >= 3 && lost * 100L >= (shown + lost) * 4L) badWindows + 1 else 0
        return badWindows >= 2
    }
}
