package com.nuvio.tv

import android.content.Intent
import com.nuvio.tv.core.deeplink.DeepLinkParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

internal const val EXTRA_FROM_HOME = "com.nuvio.tv.extra.FROM_HOME"
private val tmdbDetail = Regex("""nuvio://tmdb/(?:movie|series)/([1-9][0-9]*)""")

// One object per click. A later click on the same URL must not inherit an earlier check.
// The marker is a routing hint only: never take a profile or an unlock result from the caller.
internal class PendingDeepLink private constructor(val url: String, val fromHome: Boolean) {
    companion object {
        fun capture(
            url: String?,
            action: String?,
            marked: Boolean,
            fresh: Boolean,
            hasPlaybackExtras: Boolean
        ): PendingDeepLink? {
            if (url.isNullOrBlank()) return null
            // Let the parser handle whitespace per scheme, keeping sport IDs byte-for-byte intact.
            if (!marked) return PendingDeepLink(url, false)
            if (!fresh || hasPlaybackExtras || action != Intent.ACTION_VIEW) return null
            val tmdbId = tmdbDetail.matchEntire(url)?.groupValues?.get(1)?.toLongOrNull()
            if (tmdbId == null && DeepLinkParser.sportId(url) == null) return null
            return PendingDeepLink(url, true)
        }
    }
}

internal data class HomeProfileCheck(
    val selectedId: Int? = null,
    val locks: Map<Int, Boolean> = emptyMap()
)

internal enum class HomeProfileStep { KeepSession, Check, Ask, Open }

internal fun homeProfileStep(
    inSession: Boolean,
    manualSelection: Boolean,
    activeId: Int?,
    check: HomeProfileCheck?
): HomeProfileStep = when {
    inSession -> HomeProfileStep.KeepSession
    manualSelection -> HomeProfileStep.Ask
    check == null -> HomeProfileStep.Check
    activeId != null && check.selectedId == activeId && check.locks[activeId] == false ->
        HomeProfileStep.Open
    else -> HomeProfileStep.Ask
}

// Retain only positive PIN requirements across intents. Never reuse a previous unlock.
internal fun requiredProfilePins(previous: Set<Int>, current: Map<Int, Boolean>): Set<Int> =
    (previous - current.keys) + current.filterValues { it }.keys

// A missing remote row, stale selection or slow network falls back to the ordinary picker.
// Read cached locks before the network so even a timeout keeps previously known PINs.
internal suspend fun checkHomeProfile(
    readSelection: suspend () -> Int?,
    readLocks: suspend () -> Map<Int, Boolean>?,
    readCachedLocks: suspend () -> Map<Int, Boolean> = { emptyMap() },
    local: Boolean = false
): HomeProfileCheck {
    var cachedPins = emptyMap<Int, Boolean>()
    return try {
        withTimeoutOrNull(3_000L) {
            cachedPins = readCachedLocks().filterValues { it }
            val selectedId = readSelection()
            val locks = if (local) {
                if (selectedId == null) cachedPins
                else cachedPins + (selectedId to (cachedPins[selectedId] == true))
            } else {
                cachedPins + (readLocks() ?: return@withTimeoutOrNull null)
            }
            cachedPins = locks.filterValues { it }
            HomeProfileCheck(selectedId?.takeIf { it == readSelection() }, locks)
        } ?: HomeProfileCheck(locks = cachedPins)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        HomeProfileCheck(locks = cachedPins)
    }
}
