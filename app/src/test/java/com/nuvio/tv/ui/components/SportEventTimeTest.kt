package com.nuvio.tv.ui.components

import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SportEventTimeTest {
    private val br = ZoneId.of("America/Sao_Paulo")
    private val day = LocalDate.of(2026, 12, 30)
    private val utc = "30 Dec 2026 · 19:30 UTC"

    @Test fun localTimesForCardsAndDetails() {
        val game = requireNotNull(SportEventTime.from("sport", utc, br))
        assertEquals("30/12/2026 · 16:30", game.display)
        assertEquals("HOJE 16:30", game.badge(day, "HOJE"))
        assertEquals("30/12/2026 · 13:30", SportEventTime.from("sport", "30 Dec 2026 · 16:30 UTC", br)?.display)
        assertEquals("A vs B\n30/12/2026 · 16:30", game.description("A vs B\n$utc"))
        assertEquals("A vs B\r\n30/12/2026 · 16:30\r\nX", game.description("A vs B\r\n$utc\r\nX"))
    }

    @Test fun surroundingWhitespaceDoesNotChangeTheSchedule() {
        val event = requireNotNull(SportEventTime.from("sport", " $utc \t", br))
        assertEquals("30/12/2026 · 16:30", event.display)
        assertEquals("A vs B\n 30/12/2026 · 16:30 ", event.description("A vs B\n $utc "))
        assertEquals("HOJE 16:30", event.badge(day, "HOJE"))
    }

    @Test fun localDayAndYearCanMoveBack() {
        val game = requireNotNull(SportEventTime.from("SPORT", "1 Jan 2027 · 01:30 UTC", br))
        assertEquals("31/12/2026 · 22:30", game.display)
        assertEquals("HOJE 22:30", game.badge(day.plusDays(1), "HOJE"))
        assertEquals("31/12 22:30", game.badge(day.plusDays(2), "HOJE"))
    }

    @Test fun localDayAndYearCanMoveForward() {
        val game = requireNotNull(SportEventTime.from("sports", "31 Dec 2026 · 22:30 UTC", ZoneId.of("Asia/Kathmandu")))
        assertEquals("01/01/2027 · 04:15", game.display)
        assertEquals("01/01 04:15", game.badge(day.plusDays(1), "HOJE"))
    }

    @Test fun badgeRefreshesAtLocalMidnightWithoutMovingTheGame() {
        val game = requireNotNull(SportEventTime.from("sport", "31 Dec 2026 · 03:00 UTC", br))
        assertEquals("31/12 00:00", game.badge(day, "HOJE"))
        assertEquals("HOJE 00:00", game.badge(day.plusDays(1), "HOJE"))
        assertEquals("31/12 00:00", game.badge(day.plusDays(2), "HOJE"))
    }

    @Test fun zoneChangesAndDaylightSavingUseRulesAtKickoff() {
        assertEquals("30/12/2026 · 19:30", SportEventTime.from("sport", utc, ZoneId.of("UTC"))?.display)
        val zone = ZoneId.of("America/New_York")
        assertEquals("30/12/2026 · 14:30", SportEventTime.from("sport", utc, zone)?.display)
        assertEquals("30/06/2026 · 15:30", SportEventTime.from("sport", "30 Jun 2026 · 19:30 UTC", zone)?.display)
    }

    @Test fun nonSportTypesAreUntouched() {
        listOf("movie", "series", "channel", "tv", "unknown", "", null).forEach {
            assertNull(SportEventTime.from(it, utc, br))
        }
    }

    @Test fun ignoreLiveAmbiguousInvalidAndAlreadyLocalValues() {
        listOf(null, "", "LIVE", "TODAY 19:30 UTC", "2026", "30 Dec 2026 · 19:30", "30 Dec 2026 · 19:30 BRT",
            "31 Feb 2026 · 19:30 UTC", "30 Dec 2026 · 24:00 UTC", "30 Dec 2026 · 16:60 UTC",
            "30 Dec 2026 · 19:30 UTC+1", "30/12/2026 · 16:30", "30 Dec 2026 · 19:30 GMT").forEach {
            assertNull(it, SportEventTime.from("sport", it, br))
        }
    }

    @Test fun noDoubleConversionOrUnrelatedTextEdits() {
        val game = requireNotNull(SportEventTime.from("sport", utc, br))
        assertNull(game.description(null))
        assertEquals("At $utc+1", game.description("At $utc+1"))
        assertEquals("19:30 UTC", game.description("19:30 UTC"))
        assertEquals(game.display, game.description(game.description(utc)))
        assertNull(SportEventTime.from("sport", game.display, br))
    }
}
