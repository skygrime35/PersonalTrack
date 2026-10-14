package com.personaltrack.eval

import com.personaltrack.data.db.TrackPointEntity
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot

/** A drawn polyline in the truth's plane: vertices with their segment, ts-ascending. */
internal class DrawnPath(points: List<TrackPointEntity>, truth: Truth) {
    val ts = LongArray(points.size) { points[it].ts }
    val east = DoubleArray(points.size) { truth.plane.eastMeters(points[it].lon) }
    val north = DoubleArray(points.size) { truth.plane.northMeters(points[it].lat) }
    val segment = IntArray(points.size) { points[it].segment }
    val size get() = ts.size

    /** First vertex index with ts >= t. */
    fun firstAtOrAfter(t: Long): Int {
        var i = java.util.Arrays.binarySearch(ts, t)
        if (i < 0) i = -i - 1
        return i
    }

    /** Shortest distance from (e, n) to the drawn lines (inside segments) with a vertex in [from, to];
     *  NaN when nothing was drawn there. */
    fun distanceTo(
        e: Double,
        n: Double,
        from: Long,
        to: Long,
    ): Double {
        val start = (firstAtOrAfter(from) - 1).coerceAtLeast(0)
        val end = firstAtOrAfter(to).coerceAtMost(size - 1)
        var best = Double.NaN
        for (k in start..end) {
            val d =
                if (k < end && segment[k + 1] == segment[k]) {
                    Geometry.pointToSegment(e, n, east[k], north[k], east[k + 1], north[k + 1])
                } else {
                    hypot(e - east[k], n - north[k])
                }
            if (best.isNaN() || d < best) best = d
        }
        return best
    }

    /** Length drawn between times t0 and t1, or NaN when that span is not drawn in one segment. */
    fun lengthBetween(
        t0: Long,
        t1: Long,
    ): Double {
        val a = firstAtOrAfter(t0)
        val b = firstAtOrAfter(t1)
        if (a == 0 || b >= size || segment[a - 1] != segment[b]) return Double.NaN
        var length = 0.0
        var (pe, pn) = interpolate(a - 1, t0)
        for (k in a until b) {
            length += hypot(east[k] - pe, north[k] - pn)
            pe = east[k]
            pn = north[k]
        }
        val (ee, en) = interpolate(b - 1, t1)
        return length + hypot(ee - pe, en - pn)
    }

    private fun interpolate(
        k: Int,
        t: Long,
    ): Pair<Double, Double> {
        val f = ((t - ts[k]).toDouble() / (ts[k + 1] - ts[k]).coerceAtLeast(1)).coerceIn(0.0, 1.0)
        return Pair(east[k] + f * (east[k + 1] - east[k]), north[k] + f * (north[k + 1] - north[k]))
    }
}

/** A located problem spot, for the report and the renderer's insets. */
internal class Spot(val ts0: Long, val ts1: Long, val lat: Double, val lon: Double, val value: Double, val detail: Double)

/** Corner and zigzag analysis of a drawn path against the truth. */
internal object ShapeMetrics {
    const val CORNER_MIN_DEG = 45.0
    const val CORNER_ARM_METERS = 15
    const val CORNER_WINDOW_METERS = 25
    const val ZIGZAG_WINDOW_METERS = 50
    const val ZIGZAG_STEP_METERS = 25
    private const val SEARCH_MARGIN_MS = 20_000L
    private const val MAX_WINDOW_MS = 300_000L

    /** The truth resampled every metre of moving arc length: times of each metre mark. */
    fun metreMarks(truth: Truth): LongArray {
        val total = truth.arc.last().toInt()
        val marks = LongArray(total + 1)
        var k = 0
        for (s in 0..total) {
            while (k + 1 < truth.ts.size && truth.arc[k + 1] < s) k++
            val span = truth.arc[(k + 1).coerceAtMost(truth.ts.size - 1)] - truth.arc[k]
            val f = if (span > 0) ((s - truth.arc[k]) / span).coerceIn(0.0, 1.0) else 0.0
            marks[s] = truth.ts[k] + (f * (truth.ts[(k + 1).coerceAtMost(truth.ts.size - 1)] - truth.ts[k])).toLong()
        }
        return marks
    }

    /**
     * Corners: metre marks where the truth heading turns by [CORNER_MIN_DEG] or more between the
     * [CORNER_ARM_METERS] before and after, keeping the sharpest mark of each turn (and only turns the truth covers throughout). A corner's
     * deviation is the largest distance from the truth, within [CORNER_WINDOW_METERS] of the apex,
     * to the drawn lines: a corner cut or rounded off by the drawing scores its depth.
     */
    fun corners(
        truth: Truth,
        marks: LongArray,
        drawn: DrawnPath,
    ): List<Spot> {
        val arm = CORNER_ARM_METERS
        val e = DoubleArray(marks.size)
        val n = DoubleArray(marks.size)
        marks.forEachIndexed { s, t ->
            truth.at(t).let {
                e[s] = it[0]
                n[s] = it[1]
            }
        }
        val turn = DoubleArray(marks.size)
        for (s in arm until marks.size - arm) {
            val inHeading = atan2(e[s] - e[s - arm], n[s] - n[s - arm])
            val outHeading = atan2(e[s + arm] - e[s], n[s + arm] - n[s])
            turn[s] = Math.toDegrees(abs(Geometry.angleDelta(inHeading, outHeading)))
        }
        val spots = ArrayList<Spot>()
        for (s in arm until marks.size - arm) {
            if (turn[s] < CORNER_MIN_DEG) continue
            if ((s - arm..s + arm).any { it != s && (turn[it] > turn[s] || (turn[it] == turn[s] && it < s)) }) continue
            val lo = (s - CORNER_WINDOW_METERS).coerceAtLeast(0)
            val hi = (s + CORNER_WINDOW_METERS).coerceAtMost(marks.size - 1)
            if ((lo..hi).any { !truth.covers(marks[it]) }) continue
            var deviation = 0.0
            for (j in lo..hi) {
                val d = drawn.distanceTo(e[j], n[j], marks[lo] - SEARCH_MARGIN_MS, marks[hi] + SEARCH_MARGIN_MS)
                deviation = if (d.isNaN()) Double.NaN else maxOf(deviation, d)
                if (deviation.isNaN()) break
            }
            spots += Spot(marks[lo], marks[hi], truth.plane.latFromNorth(n[s]), truth.plane.lonFromEast(e[s]), deviation, turn[s])
        }
        return spots
    }

    /**
     * Zigzag: every [ZIGZAG_WINDOW_METERS] of truth (stepping [ZIGZAG_STEP_METERS]), the length the
     * drawing covers over the same time span against the truth's; value = excess, percent. Windows
     * the drawing does not cover in one segment, the truth does not cover throughout, or longer than
     * 5 minutes, are skipped.
     */
    fun zigzag(
        truth: Truth,
        marks: LongArray,
        drawn: DrawnPath,
    ): List<Spot> {
        val spots = ArrayList<Spot>()
        var s = 0
        while (s + ZIGZAG_WINDOW_METERS < marks.size) {
            val t0 = marks[s]
            val t1 = marks[s + ZIGZAG_WINDOW_METERS]
            if (t1 - t0 <= MAX_WINDOW_MS && (s..s + ZIGZAG_WINDOW_METERS).all { truth.covers(marks[it]) }) {
                val length = drawn.lengthBetween(t0, t1)
                if (!length.isNaN()) {
                    val mid = truth.at(marks[s + ZIGZAG_WINDOW_METERS / 2])
                    val excess = 100.0 * (length / ZIGZAG_WINDOW_METERS - 1.0)
                    spots += Spot(t0, t1, truth.plane.latFromNorth(mid[1]), truth.plane.lonFromEast(mid[0]), excess, length)
                }
            }
            s += ZIGZAG_STEP_METERS
        }
        return spots
    }

    /**
     * Zigzag index of the window [excesses] (percent): their mean absolute value. A drawn line longer
     * than the truth over a window (wiggles) and one shorter (a chord cutting a bend) are both off the
     * true shape; until 2026-10-12 the index kept only the positive part ([zigzagPositiveIndex]), so a
     * chord cutting a corner scored 0 and a curve following it slightly wide scored worse.
     */
    fun zigzagIndex(excesses: List<Double>): Double = excesses.map { abs(it) }.average().takeIf { excesses.isNotEmpty() } ?: Double.NaN

    /** The index before the 2026-10-12 revision, reported for comparison: the mean of the positive part. */
    fun zigzagPositiveIndex(excesses: List<Double>): Double =
        excesses.map { maxOf(0.0, it) }.average().takeIf { excesses.isNotEmpty() } ?: Double.NaN

    /**
     * Heading jitter: the drawn line resampled every [HEADING_STEP_METERS] along each segment (so the
     * figure does not depend on the fix rate or the speed), and at each resampled point the drawn
     * turn minus the truth's turn over the same three instants, degrees. Points where the truth
     * moves under 1 m/s or covers under 2 m on either side are skipped.
     */
    fun headingErrors(
        truth: Truth,
        drawn: DrawnPath,
    ): DoubleArray {
        val out = ArrayList<Double>()
        val (e, n, t) = resample(drawn)
        for (k in 1 until t.size - 1) {
            if (t[k - 1] < 0 || t[k] < 0 || t[k + 1] < 0) continue
            val times = longArrayOf(t[k - 1], t[k], t[k + 1])
            if (times.any { !truth.covers(it) } || truth.speedAt(times[1]) < 1.0) continue
            val p = times.map { truth.at(it) }
            if (hypot(p[1][0] - p[0][0], p[1][1] - p[0][1]) < 2.0 || hypot(p[2][0] - p[1][0], p[2][1] - p[1][1]) < 2.0) continue
            val drawnTurn = Geometry.angleDelta(atan2(e[k] - e[k - 1], n[k] - n[k - 1]), atan2(e[k + 1] - e[k], n[k + 1] - n[k]))
            val truthTurn =
                Geometry.angleDelta(atan2(p[1][0] - p[0][0], p[1][1] - p[0][1]), atan2(p[2][0] - p[1][0], p[2][1] - p[1][1]))
            out += Math.toDegrees(Geometry.angleDelta(truthTurn, drawnTurn))
        }
        return out.toDoubleArray()
    }

    /** Points every [step] metres along each drawn segment with their interpolated times; a time of
     *  -1 separates segments. */
    fun resample(
        drawn: DrawnPath,
        step: Double = HEADING_STEP_METERS,
    ): Triple<DoubleArray, DoubleArray, LongArray> {
        val e = ArrayList<Double>()
        val n = ArrayList<Double>()
        val t = ArrayList<Long>()
        var carried = 0.0
        for (k in 0 until drawn.size) {
            if (k == 0 || drawn.segment[k] != drawn.segment[k - 1]) {
                if (k > 0) {
                    e += 0.0
                    n += 0.0
                    t += -1L
                }
                e += drawn.east[k]
                n += drawn.north[k]
                t += drawn.ts[k]
                carried = 0.0
                continue
            }
            val length = hypot(drawn.east[k] - drawn.east[k - 1], drawn.north[k] - drawn.north[k - 1])
            var at = step - carried
            while (at <= length) {
                val f = at / length
                e += drawn.east[k - 1] + f * (drawn.east[k] - drawn.east[k - 1])
                n += drawn.north[k - 1] + f * (drawn.north[k] - drawn.north[k - 1])
                t += drawn.ts[k - 1] + (f * (drawn.ts[k] - drawn.ts[k - 1])).toLong()
                at += step
            }
            carried = length - (at - step)
        }
        return Triple(e.toDoubleArray(), n.toDoubleArray(), t.toLongArray())
    }

    const val HEADING_STEP_METERS = 5.0
}
