package com.nuvio.tv.ui.screens.player

import androidx.media3.common.PlaybackException
import org.junit.Assert.assertNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SportModeTest {
    @Test fun onlySports() {
        for (s in listOf("sport", "Sport", "sports")) assertTrue(SportPolicy.event(s))
        for (s in listOf("channel", "tv", "movie", "series", null, "", "esports")) assertFalse(SportPolicy.event(s))
    }

    @Test fun bypassUnsupported() {
        assertTrue(SportPolicy.supported(1920, 1080, 60f, false, false))
        assertTrue(SportPolicy.supported(1280, 720, 59.94f, false, false))
        for ((w,h) in listOf(0 to 0, 3840 to 2160, 1921 to 1080, 1280 to 1081, 720 to 1080)) {
            assertFalse(SportPolicy.supported(w, h, 25f, false, false))
        }
        assertFalse(SportPolicy.supported(1280, 720, 120f, false, false))
        assertFalse(SportPolicy.supported(1280, 720, 60f, true, false))
        assertFalse(SportPolicy.supported(1280, 720, 60f, false, true))
    }

    @Test fun allowLowBandwidthRungsWithoutBlockingAnEntireHdLadder() {
        for ((w, h) in listOf(256 to 144, 426 to 240, 640 to 360, 854 to 480, 1280 to 720, 1920 to 1080)) {
            assertTrue(SportPolicy.supported(w, h, -1f, false, false))
        }
        assertFalse(SportPolicy.preferMotion(240, 25f))
        assertFalse(SportPolicy.preferMotion(1080, -1f))
        assertFalse(SportPolicy.preferMotion(1080, 50f))
        assertTrue(SportPolicy.preferMotion(1080, 29.97f))
    }

    @Test fun boundedScale() {
        assertEquals(1920, SportPolicy.outputWidth(1280, 720))
        assertEquals(1920, SportPolicy.outputWidth(1920, 1080))
        for (width in 160..1920 step 7) for (height in 90..minOf(width,1080) step 3) {
            val out = SportPolicy.outputWidth(width, height)
            assertTrue(out in width..minOf(width * 3 / 2,1920))
            assertTrue((height * out + width / 2) / width <= 1080)
        }
    }

    @Test fun preferMotionOnlyWithinAdaptiveBudget() {
        for (fps in listOf(50f, 59.94f, 60f)) {
            assertTrue(SportPolicy.smoothOption(1280, 720, fps, 3000000, 3000000))
            assertFalse(SportPolicy.smoothOption(1280, 720, fps, 3000000, 2999999))
        }
        for (fps in listOf(25f, 30f, -1f, 120f)) assertFalse(SportPolicy.smoothOption(1920, 1080, fps, 1, 2))
        assertFalse(SportPolicy.smoothOption(1280, 720, 60f, -1, 2000))
        assertFalse(SportPolicy.smoothOption(854, 480, 60f, 2000, 4000))
    }

    @Test fun twoBadWindowsRestoreNative() {
        val guard = SportFrameWatch()
        assertFalse(guard.sample(0, true, 50, 11))
        assertFalse(guard.sample(1000, true, 52, 20))
        assertFalse(guard.sample(2000, true, 130, 22))
        assertTrue(guard.sample(4000, true, 207, 30))
    }

    @Test fun noPenaltyForStartingPausedOrTransientDrops() {
        val guard = SportFrameWatch()
        assertFalse(guard.sample(0, true, 100, 50))
        assertFalse(guard.sample(2000, true, 168, 82))
        assertFalse(guard.sample(3000, false, 168, 82))
        assertFalse(guard.sample(6000, true, 168, 82))
        assertFalse(guard.sample(8000, true, 238, 111))
        assertFalse(guard.sample(10000, true, 337, 112))
        assertFalse(guard.sample(12000, true, 411, 135))
        assertFalse(guard.sample(14000, true, 4, 0))
        assertFalse(guard.sample(22000, true, 5, 4))
    }

    @Test fun decoderResetStartsAFreshObservationWindow() {
        val guard = SportFrameWatch()
        assertFalse(guard.sample(0, true, 411, 135))
        assertFalse(guard.sample(2000, true, 4, 0))
        assertFalse(guard.sample(4000, true, 94, 10))
        assertTrue(guard.sample(6000, true, 184, 20))
    }

    @Test fun preserveSeekAcrossStartupFailureAndNeverSeekLive() {
        assertEquals(127000L, SportPolicy.resumePosition(false, 127000L, 0L, false))
        assertEquals(127000L, SportPolicy.resumePosition(false, 127000L, 12L, true))
        assertEquals(127012L, SportPolicy.resumePosition(false, null, 127012L, true))
        assertNull(SportPolicy.resumePosition(true, 127000L, 73L, true))
        assertNull(SportPolicy.resumePosition(false, null, 0L, false))
    }

    @Test fun retryOnlyTheCurrentTrialOnce() {
        for (mask in 0..31) {
            val retry = SportPolicy.canRetryOpening(
                mask and 1 != 0, mask and 2 != 0, mask and 4 != 0, mask and 8 != 0, mask and 16 != 0
            )
            assertEquals(mask == 15, retry)
        }
    }

    @Test fun restoreNativeOnVideoFailureOnly() {
        for (code in 4001..4006) assertTrue(SportPolicy.videoError(code))
        assertTrue(SportPolicy.videoError(PlaybackException.ERROR_CODE_VIDEO_FRAME_PROCESSOR_INIT_FAILED))
        assertTrue(SportPolicy.videoError(PlaybackException.ERROR_CODE_VIDEO_FRAME_PROCESSING_FAILED))
        assertFalse(SportPolicy.videoError(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED))
        assertFalse(SportPolicy.videoError(PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED))
        assertFalse(SportPolicy.videoError(PlaybackException.ERROR_CODE_DRM_LICENSE_EXPIRED))
    }

    @Test fun stalledRenderer() {
        val guard = SportFrameWatch()
        assertFalse(guard.sample(0, true, 3, 0))
        assertTrue(guard.sample(2000, true, 3, 0))
    }
}
