package com.nuvio.tv.ui.screens.player

import com.nuvio.tv.data.local.PlayerPreference
import com.nuvio.tv.data.local.PlayerSettings
import com.nuvio.tv.data.local.StreamAutoPlayMode
import com.nuvio.tv.domain.model.Stream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SourceFallbackTest {
    private val settings = PlayerSettings(
        streamAutoPlayFallbackOnFailure = true,
        streamAutoPlayMode = StreamAutoPlayMode.FIRST_STREAM
    )
    private val candidates = (1..5).map { index -> stream(name = "Source $index", url = "https://example.com/source-$index.mkv") }

    private fun stream(
        name: String = "4K",
        url: String? = null,
        infoHash: String? = null,
        debridResolved: Boolean = false,
        addonName: String = "Test"
    ) = Stream(
        name = name,
        title = null,
        description = null,
        url = url,
        ytId = null,
        infoHash = infoHash,
        fileIdx = null,
        externalUrl = null,
        behaviorHints = null,
        addonName = addonName,
        addonLogo = null,
        debridResolved = debridResolved
    )

    @Test
    fun resolvedDebridCopyHasTheSameKeyAsTheTorrent() {
        val torrent = stream(infoHash = "ABC")
        val resolved = stream(url = "https://cdn.example.com/dld/file?token=1", infoHash = "abc", debridResolved = true)

        assertEquals(torrent.sourceFallbackKey(), resolved.sourceFallbackKey())
    }

    @Test
    fun differentLinksHaveDifferentKeys() {
        assertNotEquals(
            stream(url = "https://example.com/a.mkv").sourceFallbackKey(),
            stream(url = "https://example.com/b.mkv").sourceFallbackKey()
        )
    }

    @Test
    fun fallbackAppliesOnlyWithAutoSelectionAndTheInternalPlayer() {
        val enabled = PlayerSettings(streamAutoPlayFallbackOnFailure = true, streamAutoPlayMode = StreamAutoPlayMode.FIRST_STREAM)

        assertTrue(enabled.streamAutoPlayFallbackActive)
        assertFalse(enabled.copy(streamAutoPlayMode = StreamAutoPlayMode.MANUAL).streamAutoPlayFallbackActive)
        assertFalse(enabled.copy(playerPreference = PlayerPreference.EXTERNAL).streamAutoPlayFallbackActive)
        assertFalse(enabled.copy(streamAutoPlayFallbackOnFailure = false).streamAutoPlayFallbackActive)
    }

    @Test
    fun nextCandidateIsTheFirstMatchNotTriedYet() {
        val next = next(candidates, triedKeys = setOf(candidates[0].sourceFallbackKey()))

        assertEquals(candidates[1], next)
    }

    @Test
    fun otherCopiesOfTheFailedTorrentAreSkipped() {
        val sameTorrent = stream(name = "Same", url = "https://example.com/same.mkv", infoHash = HASH)

        assertEquals(candidates[0], next(listOf(sameTorrent, candidates[0]), failedInfoHash = HASH))
    }

    @Test
    fun noCandidateWhenEverySourceWasTried() {
        assertNull(next(candidates, triedKeys = candidates.map { it.sourceFallbackKey() }.toSet()))
    }

    @Test
    fun regexModeOnlyFallsBackToMatchingSources() {
        val regexSettings = settings.copy(streamAutoPlayMode = StreamAutoPlayMode.REGEX_MATCH, streamAutoPlayRegex = "Source 3")

        assertEquals(candidates[2], next(candidates, settings = regexSettings))
    }

    @Test
    fun singleFailureOnAddonStillTriesNextStreamInSameAddon() {
        val usenet1 = stream(name = "Usenet 1", url = "https://v2.example.com/u1", addonName = "AIOStreams | Usenet")
        val usenet2 = stream(name = "Usenet 2", url = "https://v2.example.com/u2", addonName = "AIOStreams | Usenet")
        val debrid1 = stream(name = "Debrid 1", url = "https://v2.example.com/d1", addonName = "AIOStreams | Debrid")

        val next = nextSourceFallbackCandidate(
            streams = listOf(usenet1, usenet2, debrid1),
            settings = settings,
            installedAddonNames = setOf("AIOStreams | Usenet", "AIOStreams | Debrid"),
            triedKeys = setOf(usenet1.sourceFallbackKey()),
            failedAddonName = "AIOStreams | Usenet",
            failedInfoHash = null,
            failedAddonCounts = mapOf("AIOStreams | Usenet" to 1)
        )

        assertEquals(usenet2, next)
    }

    @Test
    fun twoFailuresOnSameAddonJumpDirectlyToNextAddon() {
        val usenet1 = stream(name = "Usenet 1", url = "https://v2.example.com/u1", addonName = "AIOStreams | Usenet")
        val usenet2 = stream(name = "Usenet 2", url = "https://v2.example.com/u2", addonName = "AIOStreams | Usenet")
        val usenet3 = stream(name = "Usenet 3", url = "https://v2.example.com/u3", addonName = "AIOStreams | Usenet")
        val debrid1 = stream(name = "Debrid 1", url = "https://v2.example.com/d1", addonName = "AIOStreams | Debrid")

        val next = nextSourceFallbackCandidate(
            streams = listOf(usenet1, usenet2, usenet3, debrid1),
            settings = settings,
            installedAddonNames = setOf("AIOStreams | Usenet", "AIOStreams | Debrid"),
            triedKeys = setOf(usenet1.sourceFallbackKey(), usenet2.sourceFallbackKey()),
            failedAddonName = "AIOStreams | Usenet",
            failedInfoHash = null,
            failedAddonCounts = mapOf("AIOStreams | Usenet" to 2)
        )

        assertEquals(debrid1, next)
    }

    @Test
    fun waitsForOtherAddonsWhileLoadingBeforeFallingBackToDeprioritizedAddon() {
        val usenet1 = stream(name = "Usenet 1", url = "https://v2.example.com/u1", addonName = "AIOStreams | Usenet")
        val usenet2 = stream(name = "Usenet 2", url = "https://v2.example.com/u2", addonName = "AIOStreams | Usenet")
        val usenet3 = stream(name = "Usenet 3", url = "https://v2.example.com/u3", addonName = "AIOStreams | Usenet")

        val whileLoading = nextSourceFallbackCandidate(
            streams = listOf(usenet1, usenet2, usenet3),
            settings = settings,
            installedAddonNames = setOf("AIOStreams | Usenet", "AIOStreams | Debrid"),
            triedKeys = setOf(usenet1.sourceFallbackKey(), usenet2.sourceFallbackKey()),
            failedAddonName = "AIOStreams | Usenet",
            failedInfoHash = null,
            failedAddonCounts = mapOf("AIOStreams | Usenet" to 2),
            allowDeprioritizedFallback = false
        )
        assertNull(whileLoading)

        val afterLoadingDone = nextSourceFallbackCandidate(
            streams = listOf(usenet1, usenet2, usenet3),
            settings = settings,
            installedAddonNames = setOf("AIOStreams | Usenet", "AIOStreams | Debrid"),
            triedKeys = setOf(usenet1.sourceFallbackKey(), usenet2.sourceFallbackKey()),
            failedAddonName = "AIOStreams | Usenet",
            failedInfoHash = null,
            failedAddonCounts = mapOf("AIOStreams | Usenet" to 2),
            allowDeprioritizedFallback = true
        )
        assertEquals(usenet3, afterLoadingDone)
    }

    @Test
    fun manualSecondaryAddonStaysInsideSameAddonWhenCrossAddonDisallowed() {
        val usenet1 = stream(name = "Usenet 1", url = "https://v2.example.com/u1", addonName = "AIOStreams | Usenet")
        val dub1 = stream(name = "Dub 1", url = "https://v2.example.com/dub1", addonName = "AIOStreams | Dublados")
        val dub2 = stream(name = "Dub 2", url = "https://v2.example.com/dub2", addonName = "AIOStreams | Dublados")
        val manualSettings = PlayerSettings(
            streamAutoPlayFallbackOnFailure = false,
            streamAutoPlayMode = StreamAutoPlayMode.MANUAL
        )

        val next = nextSourceFallbackCandidate(
            streams = listOf(usenet1, dub1, dub2),
            settings = manualSettings,
            installedAddonNames = setOf("AIOStreams | Usenet", "AIOStreams | Dublados"),
            triedKeys = setOf(dub1.sourceFallbackKey()),
            failedAddonName = "AIOStreams | Dublados",
            failedInfoHash = null,
            failedAddonCounts = mapOf("AIOStreams | Dublados" to 2),
            allowCrossAddon = false,
            fallbackFromManualOnHttpError = true
        )
        assertEquals(dub2, next)

        val exhausted = nextSourceFallbackCandidate(
            streams = listOf(usenet1, dub1, dub2),
            settings = manualSettings,
            installedAddonNames = setOf("AIOStreams | Usenet", "AIOStreams | Dublados"),
            triedKeys = setOf(dub1.sourceFallbackKey(), dub2.sourceFallbackKey()),
            failedAddonName = "AIOStreams | Dublados",
            failedInfoHash = null,
            failedAddonCounts = mapOf("AIOStreams | Dublados" to 2),
            allowCrossAddon = false,
            fallbackFromManualOnHttpError = true
        )
        assertNull(exhausted)
    }

    @Test
    fun manualModeHttpFailureJumpsFromPrimaryAddonToNextAddonAfterTwoFailures() {
        val usenet1 = stream(name = "Usenet 1", url = "https://v2.example.com/u1", addonName = "AIOStreams | Usenet")
        val usenet2 = stream(name = "Usenet 2", url = "https://v2.example.com/u2", addonName = "AIOStreams | Usenet")
        val usenet3 = stream(name = "Usenet 3", url = "https://v2.example.com/u3", addonName = "AIOStreams | Usenet")
        val debrid1 = stream(name = "Debrid 1", url = "https://v2.example.com/d1", addonName = "AIOStreams | Debrid")
        val manualSettings = PlayerSettings(
            streamAutoPlayFallbackOnFailure = false,
            streamAutoPlayMode = StreamAutoPlayMode.MANUAL
        )

        val next = nextSourceFallbackCandidate(
            streams = listOf(usenet1, usenet2, usenet3, debrid1),
            settings = manualSettings,
            installedAddonNames = setOf("AIOStreams | Usenet", "AIOStreams | Debrid"),
            triedKeys = setOf(usenet1.sourceFallbackKey(), usenet2.sourceFallbackKey()),
            failedAddonName = "AIOStreams | Usenet",
            failedInfoHash = null,
            failedAddonCounts = mapOf("AIOStreams | Usenet" to 2),
            allowCrossAddon = true,
            fallbackFromManualOnHttpError = true
        )

        assertEquals(debrid1, next)
    }

    @Test
    fun startupHttpSourceFailureMatchesOnlyServerAndMissingStatuses() {
        assertTrue(isStartupHttpSourceFailure(500))
        assertTrue(isStartupHttpSourceFailure(502))
        assertTrue(isStartupHttpSourceFailure(503))
        assertTrue(isStartupHttpSourceFailure(504))
        assertTrue(isStartupHttpSourceFailure(404))
        assertTrue(isStartupHttpSourceFailure(410))

        assertFalse(isStartupHttpSourceFailure(null))
        assertFalse(isStartupHttpSourceFailure(200))
        assertFalse(isStartupHttpSourceFailure(206))
        assertFalse(isStartupHttpSourceFailure(401))
        assertFalse(isStartupHttpSourceFailure(403))
        assertFalse(isStartupHttpSourceFailure(416))
        assertFalse(isStartupHttpSourceFailure(429))
    }

    @Test
    fun crossAddonAllowedForAutoSelectedAndPrimaryAddonButNotSecondaryManualPick() {
        val order = listOf("AIOStreams | Usenet", "AIOStreams | Debrid", "AIOStreams | Dublados")

        assertTrue(shouldAllowCrossAddonFallback(isAutoSelected = true, failedAddonName = "AIOStreams | Dublados", installedAddonOrder = order))
        assertTrue(shouldAllowCrossAddonFallback(isAutoSelected = false, failedAddonName = "AIOStreams | Usenet", installedAddonOrder = order))
        assertFalse(shouldAllowCrossAddonFallback(isAutoSelected = false, failedAddonName = "AIOStreams | Dublados", installedAddonOrder = order))
        assertFalse(shouldAllowCrossAddonFallback(isAutoSelected = false, failedAddonName = "AIOStreams | Debrid", installedAddonOrder = order))
    }

    private fun next(
        streams: List<Stream>,
        settings: PlayerSettings = this.settings,
        triedKeys: Set<String> = emptySet(),
        failedInfoHash: String? = null
    ) = nextSourceFallbackCandidate(
        streams = streams,
        settings = settings,
        installedAddonNames = setOf("Test"),
        triedKeys = triedKeys,
        failedAddonName = "Test",
        failedInfoHash = failedInfoHash
    )

    private companion object {
        const val HASH = "0123456789abcdef0123456789abcdef01234567"
    }
}
