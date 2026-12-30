package com.nuvio.tv.ui.components

import com.nuvio.tv.data.mapper.toDomain
import com.nuvio.tv.data.mapper.toDomainOrNull
import com.nuvio.tv.data.remote.dto.MetaDto
import com.nuvio.tv.data.remote.dto.MetaPreviewDto
import com.nuvio.tv.domain.model.CatalogRow
import com.nuvio.tv.ui.screens.home.ModernPayload
import com.nuvio.tv.ui.screens.home.buildCatalogItem
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class SportPresentationTest {
    private val utc = "30 Dec 2026 · 19:30 UTC"
    private val br = ZoneId.of("America/Sao_Paulo")

    @Test fun expandedCardKeepsTheTimeAndNormalReleaseYears() {
        val event = requireNotNull(SportEventTime.from("sport", "$utc ", br))
        assertEquals("30/12/2026 · 16:30", expandedCardReleaseLabel("$utc ", event))
        assertEquals("2026", expandedCardReleaseLabel("2026", null))
        assertEquals("2022–2026", expandedCardReleaseLabel("2022 - 2026", null))
        assertEquals("2026", expandedCardReleaseLabel("December 2026", null))
    }

    @Test fun catalogToModernHeroRetainsSourceAndAction() {
        val item = requireNotNull(MetaPreviewDto(
            id = "game", name = "A vs B", posterShape = "landscape", poster = "poster",
            background = "background", description = "A vs B\n$utc", releaseInfo = utc
        ).toDomainOrNull("sport"))
        val row = CatalogRow("provider", "Events", "base", "today", "Today", item.type, item.apiType, listOf(item))
        for (landscape in listOf(false, true)) {
            val card = buildCatalogItem(item, row, landscape, 0)
            val hero = card.heroPreview
            val time = requireNotNull(SportEventTime.from(hero.apiType, hero.yearText, br))
            assertEquals("A vs B\n30/12/2026 · 16:30", time.description(hero.description))
            assertSame(item, card.metaPreview)
            assertEquals(if (landscape) "background" else "poster", card.imageUrl)
            assertEquals(utc, item.releaseInfo)
            val action = card.payload as ModernPayload.Catalog
            assertEquals("game", action.itemId)
            assertEquals("sport", action.itemType)
            assertEquals(utc, action.trailerReleaseInfo)
        }
    }

    @Test fun detailUsesSameLocalTimeWithoutMutatingMetadata() {
        val meta = MetaDto("game", "sport", "A vs B", description = "A vs B\n$utc", releaseInfo = utc).toDomain()
        val time = requireNotNull(SportEventTime.from(meta.apiType, meta.releaseInfo, br))
        assertEquals("A vs B\n30/12/2026 · 16:30", time.description(meta.description))
        assertEquals("A vs B\n$utc", meta.description)
        assertEquals(utc, meta.releaseInfo)
    }
}
