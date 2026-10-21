package com.personaltrack.stats.smoothing

import com.personaltrack.core.Geo
import com.personaltrack.data.db.TrackPointEntity

/**
 * Stops the raw positions confirm, at any cadence and however short: a resting rule of [SmoothedTotals.restingPairs]
 * beside the dense 15 s run.
 *
 * A run of still Doppler readings (under [SmoothedTotals.DOPPLER_STILL_MAX_MPS]; a fix without speed is passed over) is
 * either a stop or a dip of the Doppler while the receiver kept moving: the fused provider reads exactly 0 for 1-11 s on
 * foot and holds the position meanwhile, then catches up (the owner's 2026-10-13 walks: a 10-20 s dip ends on a 10 m/s
 * step). Neither the readings nor the run's length tell them apart; the positions on either side do. Bounded by a moving
 * reading on each side, the run is a stop when the raw fixes before and after it lie closer together than
 * [CROSSING_FRACTION] of what their Doppler speeds would cover over the span: the owner's day trip of 2026-10-21 stopped
 * 5-15 s at lights and stops in a bus (exact zeros, frozen positions, the smoothed line coasting through them at
 * 0.3-0.7 m/s and counting it as moving time), and a 7 s or 3 s cadence never reaches the dense rule at all.
 *
 * The span is bounded by [MAX_SPAN_MILLIS], under the live totals' freeze horizon
 * ([LiveSmoothedTotals.FREEZE_AGE_MILLIS]): the run's pairs are still in the live tail when the moving reading that closes it
 * arrives, so the live and the stored figures agree. Longer stops are left to the dense run and the long stillness.
 */
internal object ShortStops {
    /** Share of the bounding readings' mean speed under which the positions did not cross the run at travel speed. */
    const val CROSSING_FRACTION = 0.5

    /** Longest span (moving reading to moving reading) judged. */
    const val MAX_SPAN_MILLIS = 45_000L

    /** For each point from [from] on (entry 0 = the pair into [from]), whether the pair into it lies inside a confirmed stop. */
    fun pairs(
        points: List<TrackPointEntity>,
        from: Int,
    ): BooleanArray {
        val stopped = BooleanArray(points.size - from)
        var i = 0
        while (i < points.size) {
            if (!isStill(points[i])) {
                i++
                continue
            }
            var last = i
            var next = i + 1
            while (next < points.size) {
                val speed = points[next].speedMps
                if (speed != null && speed >= SmoothedTotals.DOPPLER_STILL_MAX_MPS) break
                if (speed != null) last = next
                next++
            }
            var before = i - 1
            while (before >= 0 && points[before].speedMps == null) before--
            if (last > i && before >= 0 && next < points.size && stopped(points, before, next)) {
                for (k in maxOf(i + 1, from)..last) stopped[k - from] = true
            }
            i = next
        }
        return stopped
    }

    private fun isStill(point: TrackPointEntity): Boolean {
        val speed = point.speedMps ?: return false
        return speed < SmoothedTotals.DOPPLER_STILL_MAX_MPS
    }

    /** The fixes at [before] and [after] (moving readings) bound one segment, at most [MAX_SPAN_MILLIS] apart, and lie closer
     *  than [CROSSING_FRACTION] of their mean Doppler speed over that span. */
    private fun stopped(
        points: List<TrackPointEntity>,
        before: Int,
        after: Int,
    ): Boolean {
        val a = points[before]
        val b = points[after]
        val span = b.ts - a.ts
        if (span !in 1..MAX_SPAN_MILLIS || (before..after).any { points[it].segment != a.segment }) return false
        val travel = ((a.speedMps ?: return false) + (b.speedMps ?: return false)) / 2.0 * span / 1000.0
        return Geo.haversineMeters(a.lat, a.lon, b.lat, b.lon) < CROSSING_FRACTION * travel
    }
}
