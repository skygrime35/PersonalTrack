package com.personaltrack.stats.smoothing

import com.personaltrack.core.Geo
import com.personaltrack.data.db.TrackPointEntity
import kotlin.math.max

/**
 * A speed the positions deny, the mirror of [PositionWalks]: for [WINDOW_MILLIS] or more every Doppler reading is a
 * confident movement (at least [SmoothingModel.LOW_SPEED_LINEARIZATION_MPS] and over its own speed accuracy), yet the fixes
 * stay within their own noise of one place while the speed integrates far more. The readings then measure nothing: those
 * fixes are still ([RunInputs.coasting]: a zero-velocity reading, hence Doppler-still), and their pairs rest
 * ([SmoothedTotals.restingPairs]), so they draw no curve and count no distance nor moving time.
 *
 * During a long stationary night, the test phone coasted for 20 minutes at 1.33 m/s decaying to 1.02 m/s under a speed accuracy of
 * 0.03-0.06 m/s, its course turning round a circle of about 10 m radius, while its fixes stayed within 24 m at a 31-45 m
 * accuracy (2026-10-30, 1.5 km of speed counted, 20 minutes of moving time). A window is such a coast when:
 * - its fixes stay within max([EXTENT_FLOOR_METERS], [EXTENT_ACCURACY_FACTOR] times their median accuracy) of their mean
 *   position: the positions cannot resolve the motion the speed claims (a runner lapping a 15 m radius at a 3-4 m accuracy
 *   sweeps 15-18 m, past 10 m and 1.5 x 4 m: the laps count);
 * - the speed integrates at least [PATH_FACTOR] times that extent (the coast: 137 m over 2 minutes within 14 m);
 * - one segment, no step longer than [SmoothingModel.MAX_GAP_MILLIS].
 * On the six field trips it marks 155 fixes, all inside that night's coast, and nothing else.
 */
internal object CoastingSpeed {
    const val WINDOW_MILLIS = 120_000L
    const val EXTENT_FLOOR_METERS = 10.0
    const val EXTENT_ACCURACY_FACTOR = 1.5
    const val PATH_FACTOR = 5.0

    /** Writes into [out] (entry 0 = [from]) whether each point of `[from, until)` lies in a coast the positions deny. */
    fun mark(
        points: List<TrackPointEntity>,
        from: Int,
        until: Int,
        out: BooleanArray,
    ) {
        out.fill(false, 0, until - from)
        var start = from
        while (start < until) {
            if (!confident(points[start])) {
                start++
                continue
            }
            var end = start
            while (end + 1 < until && confident(points[end + 1]) && continues(points[end], points[end + 1])) end++
            markRun(points, start, end, from, out)
            start = end + 1
        }
    }

    /** Coast marks of every point of [points], for the totals ([SmoothedTotals.restingPairs]). */
    fun of(points: List<TrackPointEntity>): BooleanArray = BooleanArray(points.size).also { mark(points, 0, points.size, it) }

    /** Marks every window of [WINDOW_MILLIS] or more inside the confident run `[first, last]` that is a coast. */
    private fun markRun(
        points: List<TrackPointEntity>,
        first: Int,
        last: Int,
        from: Int,
        out: BooleanArray,
    ) {
        var end = first
        for (start in first..last) {
            if (end < start) end = start
            while (end < last && points[end].ts - points[start].ts < WINDOW_MILLIS) end++
            if (points[end].ts - points[start].ts < WINDOW_MILLIS) return
            if (isCoast(points, start, end)) out.fill(true, start - from, end - from + 1)
        }
    }

    private fun isCoast(
        points: List<TrackPointEntity>,
        start: Int,
        end: Int,
    ): Boolean {
        val count = end - start + 1
        var lat = 0.0
        var lon = 0.0
        val accuracies = DoubleArray(count)
        var path = 0.0
        for (k in start..end) {
            lat += points[k].lat
            lon += points[k].lon
            accuracies[k - start] =
                points[k].accuracyMeters?.toDouble()?.takeIf { it.isFinite() } ?: SmoothingModel.FALLBACK_ACCURACY_METERS
            if (k > start) path += (points[k - 1].speedMps ?: 0f) * (points[k].ts - points[k - 1].ts) / 1_000.0
        }
        lat /= count
        lon /= count
        accuracies.sort()
        val limit = max(EXTENT_FLOOR_METERS, EXTENT_ACCURACY_FACTOR * accuracies[count / 2])
        var extent = 0.0
        for (k in start..end) {
            extent = max(extent, Geo.haversineMeters(lat, lon, points[k].lat, points[k].lon))
            if (extent > limit) return false
        }
        return path >= PATH_FACTOR * max(extent, EXTENT_FLOOR_METERS)
    }

    /** A Doppler reading of movement the receiver does not doubt: at least the linearization speed, over its own accuracy. */
    private fun confident(point: TrackPointEntity): Boolean {
        val speed = point.speedMps?.takeIf { it.isFinite() } ?: return false
        val accuracy = point.speedAccuracyMps
        return speed >= SmoothingModel.LOW_SPEED_LINEARIZATION_MPS && (accuracy == null || speed > accuracy)
    }

    private fun continues(
        a: TrackPointEntity,
        b: TrackPointEntity,
    ): Boolean = a.segment == b.segment && b.ts - a.ts in 1..SmoothingModel.MAX_GAP_MILLIS
}
