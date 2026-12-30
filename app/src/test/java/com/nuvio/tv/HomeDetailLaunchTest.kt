package com.nuvio.tv

import android.content.Intent
import com.nuvio.tv.core.deeplink.DeepLinkParser
import com.nuvio.tv.core.sync.knownProfileLocks
import com.nuvio.tv.data.local.startupCandidate
import com.nuvio.tv.data.remote.supabase.SupabaseProfileLockState
import com.nuvio.tv.domain.deeplink.AppDeepLink
import com.nuvio.tv.ui.navigation.Screen
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeDetailLaunchTest {
    private fun link(
        uri: String? = "nuvio://tmdb/movie/52",
        action: String = Intent.ACTION_VIEW,
        marked: Boolean = true,
        fresh: Boolean = true,
        playback: Boolean = false
    ) = PendingDeepLink.capture(uri, action, marked, fresh, playback)

    @Test fun dynamicMovieAndSeriesUseDetailRoutes() {
        for (type in listOf("movie", "series")) {
            for (id in listOf(1L, 345L, 1_001_222L, 2_147_483_648L)) {
                val request = requireNotNull(link("nuvio://tmdb/$type/$id"))
                assertTrue(request.fromHome)
                assertEquals(AppDeepLink.Meta(type, "tmdb:$id"), DeepLinkParser.parse(request.url))
            }
        }
    }

    @Test fun consecutiveMovieAndSportClicksProvideDistinctDetailRoutesWithoutPlayback() {
        val requests = listOf(
            "nuvio://tmdb/movie/52" to AppDeepLink.Meta("movie", "tmdb:52"),
            "nuvio://sport/streamed:football-fulham-arsenal-20817" to
                AppDeepLink.Meta("sport", "streamed:football-fulham-arsenal-20817"),
            "nuvio://sport/alt9:Game_2.A-b" to AppDeepLink.Meta("sport", "alt9:Game_2.A-b")
        )
        val routes = requests.map { (uri, expected) ->
            val request = requireNotNull(link(uri))
            assertTrue(request.fromHome)
            assertNotSame(request, link(uri))
            val meta = DeepLinkParser.parse(request.url) as AppDeepLink.Meta
            assertEquals(expected, meta)
            Screen.Detail.createRoute(itemId = meta.id, itemType = meta.type).also {
                assertTrue(it.startsWith("detail/" + expected.id.replace(":", "%3A") + "/" + expected.type + "?"))
                assertTrue(it.contains("&playOnLoad=false&"))
            }
        }
        assertEquals(3, routes.distinct().size)
    }

    @Test fun sportIdMustBeCanonicalForParserAndHome() {
        val prefix = "nuvio://sport/"
        val longest = "7:" + "x".repeat(158)
        assertEquals(AppDeepLink.Meta("sport", longest), DeepLinkParser.parse(prefix + longest))
        assertTrue(requireNotNull(link(prefix + longest)).fromHome)
        for (id in listOf("", "x", "a:", ":a", "leaf:1", "a:b..c", "a:..", "a:b/c", "/a:b",
            "a:b/", "a:b c", " a:b", "a:b ", "a:b\t", "a:b\n", "a:b+c", "a:b:c", "a:b?profileId=2",
            "a:b#x", "A:b", "a:á", "a%3Ab", "a:%2F", "a:b%20", "a:%2e%2e", longest + "x")) {
            val uri = prefix + id
            assertNull(uri, link(uri))
            assertNull(uri, DeepLinkParser.parse(uri))
            assertNull(uri, link(uri, marked = false)?.let { DeepLinkParser.parse(it.url) })
        }
        for (uri in listOf("nuvio://u@sport/a:b", "nuvio://sport:80/a:b", "nuvio://SPORT/a:b", " " + prefix + "a:b")) {
            assertNull(uri, link(uri))
            assertNull(uri, DeepLinkParser.parse(uri))
        }
    }

    @Test fun sportUsesSameIntentAndProfileChecksAsMovie() {
        val uri = "nuvio://sport/a:b"
        assertFalse(requireNotNull(link(uri, marked = false)).fromHome)
        assertNull(link(uri, action = Intent.ACTION_MAIN))
        assertNull(link(uri, fresh = false))
        assertNull(link(uri, playback = true))
        val request = requireNotNull(link(uri))
        val id = startupCandidate(listOf(1, 2), 2, request.fromHome, false, false, false)
        assertEquals(2, id)
        assertEquals(HomeProfileStep.Check, homeProfileStep(false, false, id, null))
        for (locks in listOf(mapOf(2 to true), emptyMap())) {
            assertEquals(HomeProfileStep.Ask, homeProfileStep(false, false, id, HomeProfileCheck(2, locks)))
        }
        assertEquals(HomeProfileStep.Ask, homeProfileStep(false, true, id, unlocked))
        assertEquals(HomeProfileStep.Open, homeProfileStep(false, false, id, unlocked))
        assertEquals(HomeProfileStep.KeepSession, homeProfileStep(true, false, id, null))
    }

    @Test fun unrelatedLinksAndDockHaveNoShortcut() {
        assertEquals("com.nuvio.tv.extra.FROM_HOME", EXTRA_FROM_HOME)
        assertNull(link(null, Intent.ACTION_MAIN, marked = false))
        assertNull(link(action = Intent.ACTION_MAIN))
        assertNull(link(playback = true))
        assertFalse(requireNotNull(link(marked = false)).fromHome)
        for (other in listOf("nuvio://party/ABC234", "nuvio://imdb/movie/tt123",
                "stremio://example.org/manifest.json", "nuvio://auth/callback")) {
            assertNull(link(other))
            assertEquals(other, link(other, marked = false)?.url)
        }
    }

    @Test fun invalidPathsNeverAutoSelect() {
        for (part in listOf("movie/-1", "movie/0", "series/3/episode/1", "movie/03", "series/",
            "movie/3#x", "series/3?profileId=1", "movie/%31", "movie/+1", "movie/ 1", "person/1",
            "movie/9223372036854775808")) {
            assertNull(part, link("nuvio://tmdb/$part"))
        }
    }

    @Test fun recentsAndRecreationDoNotReopenTheTitle() {
        assertNull(link(fresh = isFreshLaunchIntent(true, 0)))
        assertNull(link(fresh = isFreshLaunchIntent(false, Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)))
        assertNotSame(link(), link())
    }

    private val unlocked = HomeProfileCheck(2, mapOf(1 to true, 2 to false))

    @Test fun partialOrAmbiguousResponseCannotUnlockOrEraseAnotherPin() {
        val rows = Json.decodeFromString<List<SupabaseProfileLockState>>(
            """[{"profile_index":1,"pin_enabled":true},{"profile_index":2,"pin_enabled":false},
                {"profile_index":3},{"profile_index":4,"pin_enabled":null},
                {"profile_index":1,"pin_enabled":false},{"profile_index":5,"pin_enabled":false},
                {"profile_index":5,"pin_enabled":false}]"""
        )
        assertEquals(unlocked.locks, knownProfileLocks(rows))
        assertEquals(unlocked.locks, knownProfileLocks(rows.reversed()))
    }

    @Test fun coldStartWaitsAndNeverUsesThePlaceholder() {
        assertEquals(HomeProfileStep.Check, homeProfileStep(false, false, 1, null))
        assertEquals(HomeProfileStep.Ask, homeProfileStep(false, false, 1, unlocked))
        assertEquals(HomeProfileStep.Ask, homeProfileStep(false, false, null, unlocked))
        assertEquals(HomeProfileStep.Open, homeProfileStep(false, false, 2, unlocked))
    }

    @Test fun warmSessionAndExplicitSwitchWin() {
        assertEquals(HomeProfileStep.KeepSession, homeProfileStep(true, false, 2, null))
        assertEquals(HomeProfileStep.KeepSession, homeProfileStep(true, true, 1, unlocked))
        assertEquals(HomeProfileStep.Ask, homeProfileStep(false, true, 2, unlocked))
        assertEquals(HomeProfileStep.Ask, homeProfileStep(false, true, 2, null))
    }

    @Test fun pinOrMissingLockNeverAuthorizesAnAutomaticSelection() {
        for (locks in listOf(mapOf(2 to true), mapOf(1 to false), emptyMap())) {
            assertEquals(HomeProfileStep.Ask, homeProfileStep(false, false, 2, HomeProfileCheck(2, locks)))
        }
        assertEquals(HomeProfileStep.Ask, homeProfileStep(false, false, 2, HomeProfileCheck()))
    }

    @Test fun bothChecksReferToTheSameSavedProfile() = runTest {
        assertEquals(unlocked, checkHomeProfile({ 2 }, { unlocked.locks }))
        var id = 2
        val changed = checkHomeProfile({ id }, { id = 1; unlocked.locks })
        assertNull(changed.selectedId)
        assertEquals(HomeProfileStep.Ask, homeProfileStep(false, false, 2, changed))
        assertEquals(HomeProfileStep.Ask, homeProfileStep(false, false, 1, changed))
    }

    @Test fun noSelectionOrUnavailableDataFallsBack() = runTest {
        assertEquals(HomeProfileCheck(locks = unlocked.locks), checkHomeProfile({ null }, { unlocked.locks }))
        assertEquals(HomeProfileCheck(), checkHomeProfile({ 2 }, { null }))
        assertEquals(HomeProfileCheck(), checkHomeProfile({ 2 }, { error("offline") }))
        assertEquals(HomeProfileCheck(), checkHomeProfile({ error("unreadable") }, { unlocked.locks }))
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test fun timeoutReleasesThePicker() = runTest {
        assertEquals(HomeProfileCheck(), checkHomeProfile({ 2 }, { awaitCancellation() }))
        assertEquals(3_000L, testScheduler.currentTime)
    }

    @Test fun replacingARequestDoesNotPublishThePreviousResult() = runTest {
        var result: HomeProfileCheck? = null
        val job = launch { result = checkHomeProfile({ 1 }, { awaitCancellation() }) }
        testScheduler.runCurrent()
        job.cancelAndJoin()
        assertNull(result)
    }

    @Test fun iconAndHomeUseDifferentRulesForMultipleProfiles() {
        val ids = listOf(1, 2)
        assertNull(startupCandidate(ids, 2, false, false, false, false))
        assertEquals(2, startupCandidate(ids, 2, true, false, false, false))
        assertEquals(2, startupCandidate(ids, 2, false, true, false, false))
        assertEquals(2, startupCandidate(ids, 2, false, false, false, true))
        assertNull(startupCandidate(ids, null, true, false, false, true))
        assertNull(startupCandidate(listOf(1), 2, true, false, false, false))
        assertNull(startupCandidate(listOf(1), null, true, false, false, false))
    }

    @Test fun localPrimaryDoesNotRequireAnAccountOrASelection() = runTest {
        val id = startupCandidate(listOf(1), null, true, false, true, false)
        assertEquals(1, id)
        assertNull(startupCandidate(listOf(1, 2), 2, true, false, true, false))
        val local = checkHomeProfile({ id }, { throw AssertionError() }, local = true)
        assertEquals(HomeProfileStep.Open, homeProfileStep(false, false, 1, local))
        val locked = checkHomeProfile({ id }, { throw AssertionError() }, { mapOf(1 to true) }, true)
        assertEquals(HomeProfileStep.Ask, homeProfileStep(false, false, 1, locked))
    }

    @Test fun changingIntentKeepsPinsAndNeverReusesAnUnlock() = runTest {
        val required = requiredProfilePins(emptySet(), unlocked.locks)
        assertEquals(setOf(1), required)
        assertEquals(HomeProfileStep.Check, homeProfileStep(false, false, 1, null))
        val offline = checkHomeProfile({ 1 }, { null })
        assertEquals(required, requiredProfilePins(required, offline.locks))
        assertEquals(HomeProfileStep.Ask, homeProfileStep(false, false, 1, offline))
        assertEquals(HomeProfileStep.Ask, homeProfileStep(false, false, 2, offline))
        assertEquals(setOf(1, 2), requiredProfilePins(required, mapOf(2 to true)))
        assertTrue(requiredProfilePins(required, mapOf(1 to false)).isEmpty())
    }

    @Test fun cachedUnlockNeverSufficesOnTimeout() = runTest {
        val result = checkHomeProfile({ 2 }, { awaitCancellation() }, { unlocked.locks })
        assertEquals(mapOf(1 to true), result.locks)
        assertEquals(HomeProfileStep.Ask, homeProfileStep(false, false, 2, result))
    }
}
