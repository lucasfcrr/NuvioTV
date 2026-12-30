@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.nuvio.tv.ui.screens.player

import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.TrackGroup
import androidx.media3.common.util.Clock
import androidx.media3.exoplayer.trackselection.AdaptiveTrackSelection
import androidx.media3.exoplayer.upstream.BandwidthMeter
import com.google.common.collect.ImmutableList

/** Keep Media3's bandwidth estimate, adaptation delay and exclusions, including lower renditions. */
internal class SportTrackFactory(private val increaseMs: Int) : AdaptiveTrackSelection.Factory(
    increaseMs, AdaptiveTrackSelection.DEFAULT_MAX_DURATION_FOR_QUALITY_DECREASE_MS,
    AdaptiveTrackSelection.DEFAULT_MIN_DURATION_TO_RETAIN_AFTER_DISCARD_MS,
    AdaptiveTrackSelection.DEFAULT_BANDWIDTH_FRACTION
) {
    override fun createAdaptiveTrackSelection(
        group: TrackGroup, tracks: IntArray, type: Int, bandwidthMeter: BandwidthMeter,
        adaptationCheckpoints: ImmutableList<AdaptiveTrackSelection.AdaptationCheckpoint>
    ): AdaptiveTrackSelection {
        if (group.type != C.TRACK_TYPE_VIDEO) {
            return super.createAdaptiveTrackSelection(group, tracks, type, bandwidthMeter, adaptationCheckpoints)
        }
        return object : AdaptiveTrackSelection(
            group, tracks, type, bandwidthMeter, increaseMs.toLong(),
            DEFAULT_MAX_DURATION_FOR_QUALITY_DECREASE_MS.toLong(),
            DEFAULT_MIN_DURATION_TO_RETAIN_AFTER_DISCARD_MS.toLong(),
            DEFAULT_MAX_WIDTH_TO_DISCARD, DEFAULT_MAX_HEIGHT_TO_DISCARD, DEFAULT_BANDWIDTH_FRACTION,
            DEFAULT_BUFFERED_FRACTION_TO_LIVE_EDGE_FOR_QUALITY_INCREASE, adaptationCheckpoints, Clock.DEFAULT
        ) {
            override fun canSelectFormat(format: Format, trackBitrate: Int, effectiveBitrate: Long): Boolean {
                if (!super.canSelectFormat(format, trackBitrate, effectiveBitrate)) return false
                if (!SportPolicy.preferMotion(format.height, format.frameRate)) return true
                val now = SystemClock.elapsedRealtime()
                for (i in 0 until length()) {
                    val alt = getFormat(i)
                    if (!isTrackExcluded(i, now) && SportPolicy.smoothOption(
                            alt.width, alt.height, alt.frameRate, alt.bitrate, effectiveBitrate
                        )) return false
                }
                return true
            }
        }
    }
}
