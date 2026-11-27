package com.personaltrack.stats.smoothing

import com.personaltrack.core.Geo
import com.personaltrack.core.LocalPlane
import com.personaltrack.data.db.TrackPointEntity
import kotlin.math.hypot
import kotlin.math.max

/**
 * Stops at any cadence, decided on the raw fixes over the whole smoothing window ([RobustTrackSmoother]) before any run is
 * smoothed. The long stillness ([RunInputs.longStill]) and the dense resting run ([SmoothedTotals.restingPairs]) only see
 * a stop whose Doppler reads under 0.5 m/s fix after fix and whose fixes drift under 30 m a minute, and resting pairs need
 * 1 Hz. With auto-pause off the test phone lay still during a long indoor stay for hours
 * (0.26.0 field logs, 2026-11-01 to 2026-11-08) and the drawn line scribbled 10-60 m loops, counting 160-230 m and 3-4
 * minutes of moving time per hour at 3, 7 and 12 s (87 m and 1.3 minutes at 1 Hz): the readings were exact zeros
 * under a 3-5 m/s speed accuracy while the fixes swept 30-200 m, or 0.2-0.3 m/s within their own speed accuracy while
 * the fixes looped within 15 m.
 *
 * A fix belongs to a stop when it lies in either of:
 * - a **quiet window**: [QUIET_WINDOW_MILLIS] or more whose readings are all still ([isStill]: under
 *   [SmoothingModel.LOW_SPEED_LINEARIZATION_MPS] or within the reading's own speed accuracy, or no reading) and whose fixes
 *   lie within max([QUIET_EXTENT_FLOOR_METERS], [QUIET_EXTENT_ACCURACY_FACTOR] times their median accuracy) of their mean,
 *   but for lone fixes (both neighbours within), one in [QUIET_OUTLIER_DIVISOR] at most: the positions confirm what the
 *   Doppler cannot (a walker at 0.5 m/s leaves 30 m in a minute), and a lone GNSS fix 50-65 m off every 2 minutes during a long indoor stay
 *   does not deny it (tolerating any one in ten fixes off let a slow walk's first fixes in);
 * - an **asserted stop**: a run of fixes without speed or reading within their own speed accuracy, bounded by *uncertain
 *   zeros* (exactly 0 under a speed accuracy of [ASSERTED_MIN_SPEED_ACCURACY_MPS] or more), at least
 *   [ASSERTED_MIN_READINGS] of them and [ASSERTED_MIN_ZERO_SHARE] of its readings, lasting [ASSERTED_MIN_MILLIS] or more,
 *   whose first and last fixes lie under [TRAVEL_MAX_SPEED_MPS] apart over its span (fixes without speed just before or
 *   after it belong to it). Indoors the fused provider asserts a standstill it cannot measure (92-93 % of the exact zeros
 *   of days during a long indoor stay read an accuracy of 1 m/s or more, 3 m/s at the median) while its fixes sweep 30-200 m; its positions
 *   do not override that, as in [PositionWalks]. A walking Doppler reads exactly 0 for 12 s at most. An exact 0 under a
 *   confident accuracy is a GNSS receiver holding a stop whose fixes hold too (the bench's walks start and end on 1-3
 *   minutes of them, which the long stillness already pins; taking them as stops cost those walks the stop drift their
 *   totals had counted, a hard constraint of the bench), and an exact 0 without any accuracy (an imported track writing 0
 *   for an unknown speed) asserts nothing.
 * Both need one segment and no step over [MAX_STEP_MILLIS]; a walk the positions show ([PositionWalks]) is never a stop.
 *
 * A stop's fixes are a long stillness whatever their Doppler window and drift ([RunInputs.stillStop]): a pure zero-velocity
 * update and a near-zero process noise, so the smoother draws the stop as one robust position, its steps are resting pairs
 * ([SmoothedTrack.longStillStep]: no distance, no moving time) and its 100-200 m GNSS excursions of a night (exact zeros
 * at 6-17 m, out and back within 15-136 s) keep the smallest robust weight. A gap of up to [MAX_STEP_MILLIS] between two
 * fixes of one stop never cuts the run ([bridges]): during a long indoor stay the fused provider slips in a fix without speed every 20 s,
 * and each one cut the stop into runs collapsed apart.
 */
internal object StillStops {
    const val QUIET_WINDOW_MILLIS = 120_000L
    const val QUIET_EXTENT_FLOOR_METERS = 15.0
    const val QUIET_EXTENT_ACCURACY_FACTOR = 2.0
    const val QUIET_MIN_FIXES = 5
    const val QUIET_OUTLIER_DIVISOR = 10
    const val ASSERTED_MIN_MILLIS = 60_000L
    const val ASSERTED_MIN_READINGS = 3
    const val ASSERTED_MIN_ZERO_SHARE = 0.5
    const val ASSERTED_MIN_SPEED_ACCURACY_MPS = 1.0f
    const val TRAVEL_MAX_SPEED_MPS = 0.5
    const val MAX_STEP_MILLIS = 60_000L
    const val DEPARTURE_MIN_METERS = 5.0
    const val DEPARTURE_ACCURACY_FACTOR = 2.0

    /** The gap into `points[index]` lies inside one stop of [stops] (marks from [windowStart]): the smoother keeps both ends
     *  in one run, a stationary bridge whatever their Doppler (fixes without speed every 20 s cut a stop during a long indoor stay). */
    fun bridges(
        points: List<TrackPointEntity>,
        index: Int,
        windowStart: Int,
        stops: BooleanArray,
    ): Boolean = stops[index - 1 - windowStart] && stops[index - windowStart] && continues(points[index - 1], points[index])

    /** First index the stops of a window starting at [windowStart] are decided from: [QUIET_WINDOW_MILLIS] earlier, so a
     *  live tail window (60 s of overlap) sees the whole of a quiet window ending in it, as a full smoothing does. */
    fun contextStart(
        points: List<TrackPointEntity>,
        windowStart: Int,
    ): Int {
        if (windowStart >= points.size) return windowStart
        val horizon = points[windowStart].ts - QUIET_WINDOW_MILLIS
        var start = windowStart
        while (start > 0 && points[start - 1].ts >= horizon) start--
        return start
    }

    /** Whether each point of `[from, until)` (entry 0 = [from]) belongs to a stop (see the class doc). */
    fun mark(
        points: List<TrackPointEntity>,
        from: Int,
        until: Int,
    ): BooleanArray {
        val out = BooleanArray(until - from)
        markQuiet(points, from, until, out)
        markAsserted(points, from, until, out)
        val walks = BooleanArray(until - from)
        PositionWalks.mark(points, from, until, walks)
        for (k in out.indices) if (walks[k]) out[k] = false
        var first = from
        while (first < until) {
            if (!out[first - from]) {
                first++
                continue
            }
            var last = first
            while (last + 1 < until && out[last + 1 - from] && continues(points[last], points[last + 1])) last++
            val kept = withoutApproachAndDeparture(points, first, last, from, until)
            for (k in first..last) if (k !in kept) out[k - from] = false
            first = last + 1
        }
        return out
    }

    private fun markQuiet(
        points: List<TrackPointEntity>,
        from: Int,
        until: Int,
        out: BooleanArray,
    ) {
        var start = from
        while (start < until) {
            if (!isStill(points[start])) {
                start++
                continue
            }
            var end = start
            while (end + 1 < until && isStill(points[end + 1]) && continues(points[end], points[end + 1])) end++
            markQuietRun(points, start, end, from, out)
            start = end + 1
        }
    }

    /** Marks every window of [QUIET_WINDOW_MILLIS] or more inside the still run `[first, last]` that is quiet. */
    private fun markQuietRun(
        points: List<TrackPointEntity>,
        first: Int,
        last: Int,
        from: Int,
        out: BooleanArray,
    ) {
        var end = first
        for (start in first..last) {
            if (end < start) end = start
            while (end < last && points[end].ts - points[start].ts < QUIET_WINDOW_MILLIS) end++
            if (points[end].ts - points[start].ts < QUIET_WINDOW_MILLIS) return
            if (end - start + 1 >= QUIET_MIN_FIXES && isQuiet(points, start, end)) out.fill(true, start - from, end - from + 1)
        }
    }

    private fun isQuiet(
        points: List<TrackPointEntity>,
        start: Int,
        end: Int,
    ): Boolean {
        val count = end - start + 1
        val plane = LocalPlane(points[start].lat, points[start].lon)
        var east = 0.0
        var north = 0.0
        val accuracies = DoubleArray(count)
        for (k in start..end) {
            east += plane.eastMeters(points[k].lon)
            north += plane.northMeters(points[k].lat)
            accuracies[k - start] = accuracyOf(points[k])
        }
        east /= count
        north /= count
        accuracies.sort()
        val limit = max(QUIET_EXTENT_FLOOR_METERS, QUIET_EXTENT_ACCURACY_FACTOR * accuracies[count / 2])
        val outside =
            BooleanArray(count) {
                hypot(plane.eastMeters(points[start + it].lon) - east, plane.northMeters(points[start + it].lat) - north) > limit
            }
        // A lone fix off (both neighbours within) is tolerated, one in [QUIET_OUTLIER_DIVISOR] at most; two in a row are not.
        val lone = (0 until count).count { outside[it] && it > 0 && it < count - 1 && !outside[it - 1] && !outside[it + 1] }
        return lone == outside.count { it } && lone <= count / QUIET_OUTLIER_DIVISOR
    }

    private fun markAsserted(
        points: List<TrackPointEntity>,
        from: Int,
        until: Int,
        out: BooleanArray,
    ) {
        var start = from
        while (start < until) {
            if (!isAssertedZero(points[start])) {
                start++
                continue
            }
            var last = start
            var zeros = 1
            var readingsToLast = 1
            var readings = 1
            var next = start + 1
            while (next < until && isUncertain(points[next]) && continues(points[next - 1], points[next])) {
                if (points[next].speedMps != null) readings++
                if (isAssertedZero(points[next])) {
                    last = next
                    zeros++
                    readingsToLast = readings
                }
                next++
            }
            val asserted = zeros >= ASSERTED_MIN_READINGS && zeros >= ASSERTED_MIN_ZERO_SHARE * readingsToLast
            if (asserted && isStop(points[start], points[last])) {
                var first = start
                while (first > from && points[first - 1].speedMps == null && continues(points[first - 1], points[first])) first--
                var end = last
                while (end + 1 < until && points[end + 1].speedMps == null && continues(points[end], points[end + 1])) end++
                out.fill(true, first - from, end - from + 1)
            }
            start = last + 1
        }
    }

    /**
     * `[start, last]` (one stop) without the fixes of a walk away from (or towards) it that still read still: the fused
     * provider goes on asserting a standstill for the first fixes of a walk out (three at 3 s on the owner's 2026-10-21 day
     * trip), and a quiet window's extent can hold them. A
     * departure is the run's suffix whose distance from the run's median position grows fix after fix and ends farther
     * than max([DEPARTURE_MIN_METERS], [DEPARTURE_ACCURACY_FACTOR] times its accuracy), followed by a confident moving
     * reading ([isConfidentMove]: the walk goes on); the stop keeps the suffix's first fix. An approach is the mirror at the
     * run's start, after a confident moving reading. Without one the suffix is a sweep of the fixes during a long indoor stay, and stays.
     */
    private fun withoutApproachAndDeparture(
        points: List<TrackPointEntity>,
        start: Int,
        last: Int,
        from: Int,
        until: Int,
    ): IntRange {
        val plane = LocalPlane(points[start].lat, points[start].lon)
        val east = DoubleArray(last - start + 1) { plane.eastMeters(points[start + it].lon) }
        val north = DoubleArray(last - start + 1) { plane.northMeters(points[start + it].lat) }
        val centerEast = east.sortedArray()[east.size / 2]
        val centerNorth = north.sortedArray()[north.size / 2]
        val distance = DoubleArray(east.size) { hypot(east[it] - centerEast, north[it] - centerNorth) }

        fun beyond(k: Int) = distance[k] > max(DEPARTURE_MIN_METERS, DEPARTURE_ACCURACY_FACTOR * accuracyOf(points[start + k]))
        var end = distance.size - 1
        while (end > 0 && distance[end] > distance[end - 1]) end--
        val walksAway = last + 1 < until && isConfidentMove(points[last + 1])
        if (end == distance.size - 1 || !beyond(distance.size - 1) || !walksAway) end = distance.size - 1
        var first = 0
        while (first < end && distance[first] > distance[first + 1]) first++
        val walkedIn = start > from && isConfidentMove(points[start - 1])
        if (first == 0 || !beyond(0) || !walkedIn) first = 0
        return start + first..start + end
    }

    /** [a] to [b] lasts [ASSERTED_MIN_MILLIS] or more and the fixes did not travel over it. */
    private fun isStop(
        a: TrackPointEntity,
        b: TrackPointEntity,
    ): Boolean {
        val span = b.ts - a.ts
        if (span < ASSERTED_MIN_MILLIS) return false
        return Geo.haversineMeters(a.lat, a.lon, b.lat, b.lon) < TRAVEL_MAX_SPEED_MPS * span / 1_000.0
    }

    /** No reading, or one under [SmoothingModel.LOW_SPEED_LINEARIZATION_MPS] or within its own speed accuracy. */
    internal fun isStill(point: TrackPointEntity): Boolean {
        val speed = point.speedMps?.takeIf { it.isFinite() } ?: return true
        val accuracy = point.speedAccuracyMps
        return speed < SmoothingModel.LOW_SPEED_LINEARIZATION_MPS || (accuracy != null && speed <= accuracy)
    }

    /** No reading, or one within its own speed accuracy: no evidence of movement (a slow walker's confident 0.3 m/s is). */
    private fun isUncertain(point: TrackPointEntity): Boolean {
        val speed = point.speedMps?.takeIf { it.isFinite() } ?: return true
        val accuracy = point.speedAccuracyMps ?: return false
        return speed <= accuracy
    }

    /** A reading of [SmoothingModel.LOW_SPEED_LINEARIZATION_MPS] or more over its own speed accuracy. */
    private fun isConfidentMove(point: TrackPointEntity): Boolean {
        val speed = point.speedMps?.takeIf { it.isFinite() } ?: return false
        return speed >= SmoothingModel.LOW_SPEED_LINEARIZATION_MPS && speed > (point.speedAccuracyMps ?: 0f)
    }

    /** A reading of exactly 0 under a speed accuracy of [ASSERTED_MIN_SPEED_ACCURACY_MPS] or more: the fused provider
     *  asserting a standstill it cannot measure. */
    private fun isAssertedZero(point: TrackPointEntity): Boolean =
        point.speedMps == 0f && (point.speedAccuracyMps ?: 0f) >= ASSERTED_MIN_SPEED_ACCURACY_MPS

    private fun continues(
        a: TrackPointEntity,
        b: TrackPointEntity,
    ): Boolean = a.segment == b.segment && b.ts - a.ts in 1..MAX_STEP_MILLIS

    private fun accuracyOf(point: TrackPointEntity): Double =
        point.accuracyMeters?.toDouble()?.takeIf { it.isFinite() } ?: SmoothingModel.FALLBACK_ACCURACY_METERS
}
