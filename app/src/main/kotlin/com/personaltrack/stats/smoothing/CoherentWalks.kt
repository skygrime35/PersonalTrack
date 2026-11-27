package com.personaltrack.stats.smoothing

import com.personaltrack.core.LocalPlane
import com.personaltrack.data.db.TrackPointEntity
import kotlin.math.abs
import kotlin.math.atan2

/**
 * Short walks under the fused provider's uncertain readings, kept when the Doppler's own direction confirms them. Owner
 * principle (2026-11-15): the app follows every movement; a 20 m walk along a smooth, logical trajectory is a real move,
 * an abrupt jump from nowhere is not. On 2026-11-15 a 20 m walk out to a car and back was recorded several times,
 * at 1 Hz under readings of exactly 0 (or 0.4-0.96 m/s within a 1.8-2.7 m/s speed accuracy) while 2-3.5 m fixes stepped
 * 1.5-2 m a second along the walk; [StillStops] took the whole of it for an asserted stop and drew nothing.
 *
 * The positions alone cannot tell such a walk from this phone's indoor drift: during a stationary night, the fixes walk 15-50 m at 1-2.4 m/s
 * along straight 1-2 m steps under the same exact zeros and 3-4 m accuracies (0.26.0 field logs, about a hundred 20 s
 * windows a night pass every [PositionWalks] position test once exact zeros are allowed: 15 m per hour inside the owner's
 * still windows, several hundred metres per hour over a night). What the drift lacks is the provider's velocity seeing
 * the move: a **seed** is a window of [SEED_WINDOW_MILLIS] or more whose fixes pass the [PositionWalks] position tests
 * and at least [SEED_MIN_SHARE] of whose readings read [SEED_MIN_SPEED_MPS] or more under a speed accuracy of
 * [SEED_MAX_SPEED_ACCURACY_MPS] or better, with a real bearing ([FakeBearing]) within [SEED_MAX_BEARING_OFF_DEGREES] of the
 * window's chord. The accuracy bound is the only field found to separate the walk (1.8-2.7 m/s, 2.3 at the median of its
 * agreeing readings) from the drift's own bursts of agreeing readings (2.9-3.3 m/s; 2026-11-02, stationary night: 62-81 m
 * drawn without it): one real walk against two bursts, a thin margin. Every reading of the window reads still or within its
 * own speed accuracy: a confident moving reading is the Doppler's business. Then a **coherent window**
 * ([PositionWalks.WINDOW_MILLIS], the same position tests, readings under 0.5 m/s or within their accuracy, exact zeros
 * allowed) belongs to the walk when it follows a marked fix within [CHAIN_MILLIS]: the walk back to the door after the
 * dwell at the car. Forward only, so a later fix never changes an earlier decision of the live tail.
 *
 * On the delivered fixes of the field logs of trips 14-22 the seeds fire once, on the 2026-11-15 walk (0 -> 50 m drawn);
 * the limits are recorded in `TODO.md` §8.
 *
 * Marked fixes are walk fixes like [PositionWalks]' (no stop, pairs never rest) but keep their readings as measurements
 * ([RunInputs.coherentWalk]): dropping them cost a held-out 1 Hz bench walk 1.2 deg of heading jitter.
 */
internal object CoherentWalks {
    const val SEED_WINDOW_MILLIS = 10_000L
    const val SEED_MIN_SPEED_MPS = 0.3f
    const val SEED_MIN_SHARE = 0.5
    const val SEED_MAX_BEARING_OFF_DEGREES = 45.0
    const val SEED_MAX_SPEED_ACCURACY_MPS = 2.5f
    const val CHAIN_MILLIS = 60_000L

    /** Adds to [out] (entry 0 = [from]) the fixes of `[from, until)` on a coherent walk (see the class doc). */
    fun mark(
        points: List<TrackPointEntity>,
        from: Int,
        until: Int,
        counts: PositionWalks.Counts,
        out: BooleanArray,
    ) {
        if (until - from < PositionWalks.MIN_FIXES) return
        val seeds = windows(points, from, until, SEED_WINDOW_MILLIS) { start, end -> isSeed(points, start, end, counts) }
        if (seeds.none { it }) return
        val coherent =
            windows(points, from, until, PositionWalks.WINDOW_MILLIS) { start, end ->
                uncertain(points, start, end) && PositionWalks.walksAlong(points, start, end, counts)
            }
        var lastMarked = Long.MIN_VALUE
        for (k in from until until) {
            if (k > from && points[k].segment != points[k - 1].segment) lastMarked = Long.MIN_VALUE
            val i = k - from
            val chained = coherent[i] && lastMarked != Long.MIN_VALUE && points[k].ts - lastMarked <= CHAIN_MILLIS
            if (seeds[i] || chained) {
                out[i] = true
                lastMarked = points[k].ts
            }
        }
    }

    /** Marks of the fixes of every window of [span] or more in `[from, until)` that [accept] takes. */
    private inline fun windows(
        points: List<TrackPointEntity>,
        from: Int,
        until: Int,
        span: Long,
        accept: (Int, Int) -> Boolean,
    ): BooleanArray {
        val marks = BooleanArray(until - from)
        var end = from
        for (start in from until until) {
            if (end < start) end = start
            while (end < until - 1 && points[end].ts - points[start].ts < span) end++
            if (points[end].ts - points[start].ts < span) break
            if (end - start + 1 >= PositionWalks.MIN_FIXES && accept(start, end)) marks.fill(true, start - from, end - from + 1)
        }
        return marks
    }

    private fun isSeed(
        points: List<TrackPointEntity>,
        start: Int,
        end: Int,
        counts: PositionWalks.Counts,
    ): Boolean {
        if (!uncertain(points, start, end) || !PositionWalks.walksAlong(points, start, end, counts)) return false
        val plane = LocalPlane(points[start].lat, points[start].lon)
        val chordDegrees =
            Math.toDegrees(atan2(plane.eastMeters(points[end].lon), plane.northMeters(points[end].lat)))
        var readings = 0
        var agreeing = 0
        for (k in start..end) {
            val speed = points[k].speedMps?.takeIf { it.isFinite() } ?: continue
            readings++
            val bearing = points[k].bearingDeg?.takeIf { it.isFinite() && !FakeBearing.isFake(points, k) } ?: continue
            val confident = (points[k].speedAccuracyMps ?: Float.MAX_VALUE) <= SEED_MAX_SPEED_ACCURACY_MPS
            val along = angleBetween(bearing.toDouble(), chordDegrees) <= SEED_MAX_BEARING_OFF_DEGREES
            if (confident && speed >= SEED_MIN_SPEED_MPS && along) {
                agreeing++
            }
        }
        return readings > 0 && agreeing >= SEED_MIN_SHARE * readings
    }

    /** One segment, no long step, and every reading still or within its own speed accuracy ([StillStops.isStill]). */
    private fun uncertain(
        points: List<TrackPointEntity>,
        start: Int,
        end: Int,
    ): Boolean {
        for (k in start + 1..end) {
            val step = points[k].ts - points[k - 1].ts
            if (points[k].segment != points[k - 1].segment || step > SmoothingModel.MAX_GAP_MILLIS) return false
        }
        return (start..end).all { StillStops.isStill(points[it]) }
    }

    private fun angleBetween(
        a: Double,
        b: Double,
    ): Double = abs(((a - b) % 360.0 + 540.0) % 360.0 - 180.0)
}
