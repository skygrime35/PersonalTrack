package com.personaltrack.stats.smoothing

import com.personaltrack.data.db.TrackPointEntity
import kotlin.math.abs

/**
 * The fused provider's placeholder bearing: its heading filter starts at [PLACEHOLDER_DEGREES] (east) whenever a bearing
 * chain opens (on a fix without speed, on the first fix of a segment, or on the first bearing after a fix without one),
 * reports that start, then drifts away from it toward the real heading over the next fixes. On the owner's 2026-10-21
 * trip 16 of 224 bearings read exactly 90.0, 26 deg off the chord heading at the median against 1 deg for the others,
 * and drew 8-10 m hooks at walking arrivals and departures, where the smoother took them for a confident Doppler direction.
 * On the field logs of trips 14-25 (one phone, 633 chain openers within [OPENER_TOLERANCE_DEGREES] of east) the opener
 * and the chain's next bearings that stay within [CHAIN_TOLERANCE_DEGREES] of east carry a bearing accuracy of 180 deg
 * (10th percentile 96 deg on the second bearing, 180 on the third): no direction. On 2026-11-17 a car pulling out of a
 * car park northward read 90.3 then 95.3 at 5.5-6 m/s; taken as east, they drew the departure 47 m off, across a building.
 *
 * A bearing is fake when it lies within [CHAIN_TOLERANCE_DEGREES] of east, and so does every bearing back to a chain
 * opener within [OPENER_TOLERANCE_DEGREES] of east, the chain lasting at most [MAX_CHAIN_MILLIS]. An opener is a fix
 * without speed, a segment's first fix after another segment, or a fix whose predecessor has no speed or no bearing (the
 * list's first point is not judged an opener: a live caller hands a buffer whose start is not the trip's, and the owner's
 * trips open with a fix without speed anyway).
 * A real heading near east reached from a different bearing is kept: it passes through its neighbours' values. A chain
 * on a real eastward heading loses its direction for up to [MAX_CHAIN_MILLIS] and keeps its speed; the positions supply
 * the direction (bench guard: an eastward drive whose first fixes and a chain after a fix without speed read exactly
 * 90.0). No chord test overrides it: at a walking arrival or departure, where the placeholder appears, the fixes are too
 * close for their accuracy to give a heading ([BearingConsistency] needs chords three times their accuracies).
 *
 * Read-time only: the stored bearing stays as received (GPX export, analysis).
 */
internal object FakeBearing {
    const val PLACEHOLDER_DEGREES = 90f

    /** How far from east the provider's reported start of a chain lies (90.26 and 89.29 on the 2026-11-17 trip). */
    const val OPENER_TOLERANCE_DEGREES = 0.5f

    /** How far from east the chain's next bearings may drift and still be the placeholder's. */
    const val CHAIN_TOLERANCE_DEGREES = 10f

    /** A chain lasting longer is a real heading near east (and the backward scan stays bounded). */
    const val MAX_CHAIN_MILLIS = 30_000L

    /** True when the bearing of [points] at [index] is the placeholder (see the class doc). */
    fun isFake(
        points: List<TrackPointEntity>,
        index: Int,
    ): Boolean {
        val ts = points[index].ts
        var i = index
        while (true) {
            val off = points[i].bearingDeg?.let { abs(it - PLACEHOLDER_DEGREES) } ?: return false
            if (off >= CHAIN_TOLERANCE_DEGREES || ts - points[i].ts > MAX_CHAIN_MILLIS) return false
            if (off <= OPENER_TOLERANCE_DEGREES && opensChain(points, i)) return true
            if (points[i].speedMps == null || i == 0) return false
            i--
        }
    }

    private fun opensChain(
        points: List<TrackPointEntity>,
        i: Int,
    ): Boolean {
        if (points[i].speedMps == null) return true
        if (i == 0) return false
        val previous = points[i - 1]
        return previous.segment != points[i].segment || previous.speedMps == null || previous.bearingDeg == null
    }
}
