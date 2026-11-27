package com.personaltrack.stats.smoothing

import com.personaltrack.core.Geo
import com.personaltrack.data.db.TrackPointEntity
import kotlin.math.hypot

/**
 * Walks the positions show while the Doppler reads still: over a window of at least [WINDOW_MILLIS], every Doppler reading
 * is under [SmoothingModel.LOW_SPEED_LINEARIZATION_MPS], yet the fixes move straight on at walking pace, far past their
 * noise. The position evidence then overrides the Doppler: those fixes are no Doppler-still stop ([RunInputs.dopplerStill],
 * hence no long stillness either), their readings are no velocity measurement, and their pairs never rest
 * ([SmoothedTotals.restingPairs]).
 *
 * Indoors the fused provider can walk its fixes along a smooth path at 0.6-1.1 m/s while its Doppler reads 0.06-0.15 m/s
 * (the owner's walks into an indoor venue, 2026-10-13 and 2026-10-21, 15-30 m over 20-35 s at a 3.0-4.1 m accuracy). The
 * zero-velocity update and the stop collapse cut that walk and parked the stop 15-20 m off the stop point the fixes reached.
 *
 * A window is a walk when all of these hold (the five field trips, 29 679 windows of 20 s whose readings all read still:
 * the 64 inside the indoor walk-ins pass every test; 84 others pass, in four episodes of 11-14 m under a nonzero Doppler, in a
 * short visit and in the venue where the phone may have been carried; the drift around them does not):
 * - a net displacement (chord) of at least [MIN_SPEED_MPS] over its span: the other windows stay under 0.21 m/s at p95 and
 *   0.44 m/s at p99, the walks read 0.60-1.11 m/s; the same 0.5 m/s as the long stillness's drift guard
 *   ([SmoothingModel.LONG_STILL_MAX_DRIFT_METERS] per minute), over a third of the time;
 * - at most [SmoothingModel.WALK_MAX_SPEED_MPS]: faster, the fixes are not a walk the Doppler missed;
 * - a chord at least [MIN_STRAIGHTNESS] of the path between the fixes (walks 0.89-0.98), no single step over
 *   [MAX_STEP_SHARE] of the chord (walks at most 0.11) nor faster than the walking ceiling over at least a second: a
 *   straight walk, not a scribble nor a run of jumps (the 2026-10-19 indoor evening at 3 s jumped 9-15 m between clusters);
 * - a chord past [NOISE_SIGMAS] times the combined accuracy of its two ends (8.5 m at 3 m; the walks reach 1.9 times that at the median);
 * - fewer than half of its readings exactly 0: the provider reports exactly 0 when it asserts a standstill (the
 *   2026-10-13 indoor evening read 0 at every fix while its fixes swept 25-90 m at 1.3-4.5 m/s; the venue's 5 886 readings
 *   held none), and the positions do not override that;
 * - one segment, no step longer than [SmoothingModel.MAX_GAP_MILLIS], at least [MIN_FIXES] fixes (4 let random 7 s scatter
 *   of the bench's harsh dense indoor stop pass now and then).
 *
 * Its fixes are every fix of a qualifying window.
 *
 * **Beyond walking speed** (since 2026-11-01): a drive away whose Doppler stays frozen at a confident standstill. On the
 * owner's 2026-10-23 drive the first 99 m read 0.05-0.1 m/s under a 0.1 m/s speed accuracy while the fixes (3.7-4.5 m)
 * stepped 14-27 m every 3 s straight away from the car park: the zero-velocity update held the line there and cut 79 m.
 * At least [FAST_MIN_STEPS] consecutive steps, each longer than [FAST_STEP_ACCURACY_FACTOR] times the accuracy of its two
 * fixes, every fix at [FAST_MAX_ACCURACY_METERS] or better and reading under
 * [SmoothingModel.LOW_SPEED_LINEARIZATION_MPS], each fix farther from the first one than the previous: those fixes are
 * marked too. On the six field trips that run is the only one (at 4 m it would miss the 4.5 m step; nothing else qualifies
 * at 5 m).
 *
 * **Under uncertain readings, exact zeros included** (since 2026-11-15): [CoherentWalks], a walk whose fixes pass the
 * same position tests and that the Doppler's own direction confirms, is marked too.
 */
internal object PositionWalks {
    const val WINDOW_MILLIS = 20_000L
    const val MIN_FIXES = 5
    const val MIN_SPEED_MPS = 0.5
    const val MIN_STRAIGHTNESS = 0.7
    const val MAX_STEP_SHARE = 0.4
    const val NOISE_SIGMAS = 2.0
    const val FAST_MIN_STEPS = 3
    const val FAST_STEP_ACCURACY_FACTOR = 3.0
    const val FAST_MAX_ACCURACY_METERS = 5.0

    /** Writes into [out] (entry 0 = [from]) whether each point of `[from, until)` belongs to a walk the positions show;
     *  into [coherentOnly], when given, whether it does through [CoherentWalks] alone (its readings stay measurements). */
    fun mark(
        points: List<TrackPointEntity>,
        from: Int,
        until: Int,
        out: BooleanArray,
        coherentOnly: BooleanArray? = null,
    ) {
        out.fill(false, 0, until - from)
        markFastSteps(points, from, until, out)
        val counts = Counts(points, from, until)
        var end = from
        for (start in from until until) {
            if (end < start) end = start
            while (end < until - 1 && points[end].ts - points[start].ts < WINDOW_MILLIS) end++
            if (points[end].ts - points[start].ts < WINDOW_MILLIS) break
            if (isWalk(points, start, end, counts)) out.fill(true, start - from, end - from + 1)
        }
        val coherent = BooleanArray(until - from)
        CoherentWalks.mark(points, from, until, counts, coherent)
        for (k in coherent.indices) {
            coherentOnly?.set(k, coherent[k] && !out[k])
            if (coherent[k]) out[k] = true
        }
    }

    /** Marks the runs of fast steps under a still Doppler (see the class doc, beyond walking speed). */
    private fun markFastSteps(
        points: List<TrackPointEntity>,
        from: Int,
        until: Int,
        out: BooleanArray,
    ) {
        var start = from
        while (start < until - FAST_MIN_STEPS) {
            var end = start
            while (end + 1 < until && isFastStep(points, start, end, end + 1)) end++
            if (end - start >= FAST_MIN_STEPS) {
                out.fill(true, start - from, end - from + 1)
                start = end
            } else {
                start++
            }
        }
    }

    /** The step from [a] to [b] continues a run of fast steps begun at [first]. */
    private fun isFastStep(
        points: List<TrackPointEntity>,
        first: Int,
        a: Int,
        b: Int,
    ): Boolean {
        val p = points[a]
        val q = points[b]
        if (q.segment != p.segment || q.ts - p.ts !in 1..SmoothingModel.MAX_GAP_MILLIS || !readsStill(p) || !readsStill(q)) return false
        val worst = maxOf(accuracyOf(p), accuracyOf(q))
        if (worst > FAST_MAX_ACCURACY_METERS) return false
        if (Geo.haversineMeters(p.lat, p.lon, q.lat, q.lon) <= FAST_STEP_ACCURACY_FACTOR * worst) return false
        val origin = points[first]
        return Geo.haversineMeters(origin.lat, origin.lon, q.lat, q.lon) > Geo.haversineMeters(origin.lat, origin.lon, p.lat, p.lon)
    }

    private fun readsStill(point: TrackPointEntity): Boolean {
        val speed = point.speedMps ?: return false
        return speed.isFinite() && speed < SmoothingModel.LOW_SPEED_LINEARIZATION_MPS
    }

    /** Walk marks of every point of [points], for the totals ([SmoothedTotals.restingPairs]). */
    fun of(points: List<TrackPointEntity>): BooleanArray = BooleanArray(points.size).also { mark(points, 0, points.size, it) }

    private fun isWalk(
        points: List<TrackPointEntity>,
        start: Int,
        end: Int,
        counts: Counts,
    ): Boolean {
        if (end - start + 1 < MIN_FIXES || !counts.stillWindow(start, end)) return false
        return walksAlong(points, start, end, counts)
    }

    /** The fixes of `[start, end]` (one segment, no long step: the caller checks) walk straight on at walking pace, far
     *  past their noise, in steps that are no jumps: the position tests of the class doc, also [CoherentWalks]'. */
    fun walksAlong(
        points: List<TrackPointEntity>,
        start: Int,
        end: Int,
        counts: Counts,
    ): Boolean {
        val a = points[start]
        val b = points[end]
        val chord = Geo.haversineMeters(a.lat, a.lon, b.lat, b.lon)
        val speed = chord * 1_000.0 / (b.ts - a.ts)
        if (speed < MIN_SPEED_MPS || speed > SmoothingModel.WALK_MAX_SPEED_MPS) return false
        if (chord < MIN_STRAIGHTNESS * counts.path(start, end)) return false
        if (chord < NOISE_SIGMAS * hypot(accuracyOf(a), accuracyOf(b))) return false
        return (start + 1..end).all { k ->
            val step = counts.step(k)
            val seconds = maxOf(points[k].ts - points[k - 1].ts, 1_000L) / 1_000.0
            step <= MAX_STEP_SHARE * chord && step / seconds <= SmoothingModel.WALK_MAX_SPEED_MPS
        }
    }

    private fun accuracyOf(point: TrackPointEntity): Double =
        point.accuracyMeters?.toDouble()?.takeIf { it.isFinite() } ?: SmoothingModel.FALLBACK_ACCURACY_METERS

    /** Prefix sums over `[from, until)`: path length, breaks (a new segment or a step over [SmoothingModel.MAX_GAP_MILLIS]),
     *  readings, moving readings and exact zeros. */
    class Counts(
        points: List<TrackPointEntity>,
        private val from: Int,
        until: Int,
    ) {
        private val steps = DoubleArray(until - from)
        private val path = DoubleArray(until - from + 1)
        private val breaks = IntArray(until - from + 1)
        private val readings = IntArray(until - from + 1)
        private val moving = IntArray(until - from + 1)
        private val zeros = IntArray(until - from + 1)

        init {
            for (k in from until until) {
                val i = k - from
                val point = points[k]
                if (k > from) {
                    val previous = points[k - 1]
                    steps[i] = Geo.haversineMeters(previous.lat, previous.lon, point.lat, point.lon)
                    val broken = point.segment != previous.segment || point.ts - previous.ts > SmoothingModel.MAX_GAP_MILLIS
                    breaks[i + 1] = breaks[i] + if (broken) 1 else 0
                } else {
                    breaks[i + 1] = breaks[i]
                }
                path[i + 1] = path[i] + steps[i]
                val speed = point.speedMps?.toDouble()?.takeIf { it.isFinite() && it >= 0.0 }
                readings[i + 1] = readings[i] + if (speed != null) 1 else 0
                moving[i + 1] = moving[i] + if (speed != null && speed >= SmoothingModel.LOW_SPEED_LINEARIZATION_MPS) 1 else 0
                zeros[i + 1] = zeros[i] + if (speed == 0.0) 1 else 0
            }
        }

        /** No break and no moving reading inside `[start, end]`, at least one reading, under half of them exactly 0. */
        fun stillWindow(
            start: Int,
            end: Int,
        ): Boolean {
            val s = start - from
            val e = end - from + 1
            // A break into `start` lies outside the window: only the steps after it count.
            if (breaks[e] - breaks[s + 1] > 0 || moving[e] - moving[s] > 0) return false
            val read = readings[e] - readings[s]
            return read > 0 && 2 * (zeros[e] - zeros[s]) < read
        }

        /** Path length from [start] to [end] along the fixes. */
        fun path(
            start: Int,
            end: Int,
        ): Double = path[end - from + 1] - path[start - from + 1]

        /** Length of the step into [k]. */
        fun step(k: Int): Double = steps[k - from]
    }
}
