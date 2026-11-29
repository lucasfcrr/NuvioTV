package com.nuvio.tv.ui.screens.player

import com.nuvio.tv.data.repository.SkipInterval
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IntroDbFileFitTest {
    private fun seg(type: String, start: Double, end: Double, provider: String = "introdb") =
        SkipInterval(startTime = start, endTime = end, type = type, provider = provider)

    private val episode = listOf(seg("intro", 60.0, 120.0), seg("outro", 3_300.0, 3_420.0))

    @Test
    fun outroEndingAtFileEndFits() {
        assertTrue(IntroDbFileFit.fits(episode, 3_430_000L))
        assertTrue(IntroDbFileFit.fits(episode, 3_418_000L))
    }

    @Test
    fun shiftedCutIsDropped() {
        // File 2 min longer than the cut IntroDB was timed on: credits end long before the file does.
        assertFalse(IntroDbFileFit.fits(episode, 3_540_000L))
        // File shorter: credits would end after the file.
        assertFalse(IntroDbFileFit.fits(episode, 3_380_000L))
        val kept = IntroDbFileFit.filter(episode + seg("outro", 3_500.0, 3_540.0, provider = "chapters"), 3_540_000L)
        assertEquals(listOf("chapters"), kept.map { it.provider })
    }

    @Test
    fun nothingToCheck() {
        assertTrue(IntroDbFileFit.fits(episode, 0L))
        assertTrue(IntroDbFileFit.fits(listOf(seg("intro", 60.0, 120.0)), 9_000_000L))
    }
}
