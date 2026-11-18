package com.personaltrack.eval

import com.personaltrack.data.db.TrackPointEntity
import com.personaltrack.recording.ReplayResult
import com.personaltrack.recording.presentStored
import com.personaltrack.recording.replayCurrent
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt

/** One trace replayed at one interval: its metrics, the samples the aggregates pool, the worst spots. */
internal class CaseResult(
    val trace: BenchTrace,
    val intervalSeconds: Int,
    val delivered: List<TrackPointEntity>,
    val replay: ReplayResult,
    val metrics: LinkedHashMap<String, Any?>,
    val timedErrors: DoubleArray,
    val crossErrors: DoubleArray,
    val rawCrossErrors: DoubleArray,
    val corners: List<Spot>,
    val zigzags: List<Spot>,
    val headingErrors: DoubleArray,
    val truthMeters: Double,
) {
    val key get() = "${trace.id}@${intervalSeconds}s"
}

internal object BenchCase {
    private const val CROSS_WINDOW_MS = 60_000L
    private const val MOVING_GAP_METERS = 30.0
    private const val MIN_COVERAGE_FOR_TOTALS = 0.9

    /**
     * What the fused provider would deliver at [intervalMillis] out of a 1 Hz log: with
     * `setMinUpdateIntervalMillis(interval)` (the service's normal mode) deliveries are at least one
     * interval apart, so keep a fix once the interval (less half a second of timestamp jitter) has
     * elapsed since the last kept one. At 1 s every fix passes.
     */
    fun resample(
        fixes: List<TrackPointEntity>,
        intervalMillis: Long,
    ): List<TrackPointEntity> {
        val out = ArrayList<TrackPointEntity>()
        var last = Long.MIN_VALUE
        for (fix in fixes) {
            if (last == Long.MIN_VALUE || fix.ts - last >= intervalMillis - 500) {
                out += fix
                last = fix.ts
            }
        }
        return out
    }

    fun run(
        trace: BenchTrace,
        intervalSeconds: Int,
    ): CaseResult {
        val intervalMillis = intervalSeconds * 1_000L
        val delivered = if (trace.fixedIntervalSeconds != null) trace.fixes else resample(trace.fixes, intervalMillis)
        val started = System.nanoTime()
        val replay =
            if (trace.prerecorded) {
                presentStored(delivered)
            } else {
                replayCurrent(delivered, intervalMillis, autoPause = trace.autoPause)
            }
        val runtimeMs = (System.nanoTime() - started) / 1e6
        return measure(trace, intervalSeconds, delivered, replay, runtimeMs)
    }

    private fun measure(
        trace: BenchTrace,
        intervalSeconds: Int,
        delivered: List<TrackPointEntity>,
        replay: ReplayResult,
        runtimeMs: Double,
    ): CaseResult {
        val truth = trace.truth
        // Offsets are sampled at the presented points (one per stored fix), as before the map drew
        // curves: the vertices a curve inserts sit only where the line bends, and sampling them would
        // weigh bends more than straights. The shape metrics read the whole line.
        val drawn = DrawnPath(replay.drawn, truth)
        val line = DrawnPath(replay.line, truth)
        val timed = ArrayList<Double>()
        val cross = ArrayList<Double>()
        for (k in 0 until drawn.size) {
            val t = drawn.ts[k]
            if (!truth.covers(t)) continue
            val p = truth.at(t)
            timed += hypot(drawn.east[k] - p[0], drawn.north[k] - p[1])
            cross += truth.distanceToPath(drawn.east[k], drawn.north[k], t - CROSS_WINDOW_MS, t + CROSS_WINDOW_MS)
        }
        val raw = DrawnPath(delivered, truth)
        val rawCross =
            (0 until raw.size).filter { truth.covers(raw.ts[it]) }.map {
                truth.distanceToPath(raw.east[it], raw.north[it], raw.ts[it] - CROSS_WINDOW_MS, raw.ts[it] + CROSS_WINDOW_MS)
            }
        val marks = ShapeMetrics.metreMarks(truth)
        val corners = ShapeMetrics.corners(truth, marks, line)
        val zigzags = ShapeMetrics.zigzag(truth, marks, line)
        val heading = ShapeMetrics.headingErrors(truth, line)
        val first = delivered.first().ts.coerceAtLeast(truth.ts.first())
        val last = delivered.last().ts.coerceAtMost(truth.ts.last())
        val truthMeters = truth.arcAt(last) - truth.arcAt(first)
        val metrics =
            linkedMapOf<String, Any?>(
                "delivered" to delivered.size,
                "stored" to replay.stored.size,
                "curve_vertices" to replay.line.size - replay.drawn.size,
                "truth_km" to truthMeters / 1000,
                "timed_rms_m" to rms(timed),
                "timed_p50_m" to Stats.percentile(timed, 0.5),
                "timed_p95_m" to Stats.percentile(timed, 0.95),
                "timed_max_m" to (timed.maxOrNull() ?: Double.NaN),
                "cross_rms_m" to rms(cross),
                "cross_p50_m" to Stats.percentile(cross, 0.5),
                "cross_p95_m" to Stats.percentile(cross, 0.95),
                "cross_max_m" to (cross.maxOrNull() ?: Double.NaN),
                "raw_cross_p50_m" to Stats.percentile(rawCross, 0.5),
                "raw_cross_p95_m" to Stats.percentile(rawCross, 0.95),
            )
        metrics.putAll(shapeMetrics(corners, zigzags, heading))
        val coverage = delivered.count { truth.covers(it.ts) }.toDouble() / delivered.size
        metrics["truth_coverage"] = coverage
        metrics.putAll(totalsMetrics(truth, delivered, replay, truthMeters, first, last, coverage >= MIN_COVERAGE_FOR_TOTALS))
        metrics.putAll(gapMetrics(truth, delivered, replay.drawn, intervalSeconds * 1_000L))
        metrics.putAll(DrawnArtifacts.of(replay.drawn, truth))
        metrics.putAll(RenderedLineMetrics.of(replay.drawn, replay.line, truth, marks))
        metrics["runtime_ms"] = runtimeMs
        metrics["runtime_us_per_fix"] = 1000.0 * runtimeMs / delivered.size
        return CaseResult(
            trace, intervalSeconds, delivered, replay, metrics, timed.toDoubleArray(), cross.toDoubleArray(),
            rawCross.toDoubleArray(), corners, zigzags, heading, truthMeters,
        )
    }

    private fun shapeMetrics(
        corners: List<Spot>,
        zigzags: List<Spot>,
        heading: DoubleArray,
    ): Map<String, Any?> {
        val deviations = corners.map { it.value }.filter { !it.isNaN() }
        val excess = zigzags.map { it.value }
        return linkedMapOf(
            "corners" to corners.size,
            "corners_undrawn" to corners.count { it.value.isNaN() },
            "corner_mean_m" to (deviations.average().takeIf { deviations.isNotEmpty() } ?: Double.NaN),
            "corner_p95_m" to Stats.percentile(deviations, 0.95),
            "corner_max_m" to (deviations.maxOrNull() ?: Double.NaN),
            "zigzag_windows" to zigzags.size,
            "zigzag_index_pct" to ShapeMetrics.zigzagIndex(excess),
            "zigzag_pos_pct" to ShapeMetrics.zigzagPositiveIndex(excess),
            "zigzag_mean_pct" to (excess.average().takeIf { excess.isNotEmpty() } ?: Double.NaN),
            "zigzag_p95_pct" to Stats.percentile(excess, 0.95),
            "heading_jitter_rms_deg" to rms(heading.toList()),
        )
    }

    private fun totalsMetrics(
        truth: Truth,
        delivered: List<TrackPointEntity>,
        replay: ReplayResult,
        truthMeters: Double,
        first: Long,
        last: Long,
        truthComplete: Boolean,
    ): Map<String, Any?> {
        var truthMoving = 0L
        for (k in 1 until truth.ts.size) {
            if (truth.ts[k] <= first || truth.ts[k - 1] >= last) continue
            if (truth.arc[k] > truth.arc[k - 1]) truthMoving += truth.ts[k] - truth.ts[k - 1]
        }
        // Across truth holes the truth length is a chord: totals are only judged on a near-complete truth.
        val unknown = Double.NaN
        return linkedMapOf(
            "distance_err_pct" to if (truthComplete) 100.0 * (replay.finalDistanceMeters - truthMeters) / truthMeters else unknown,
            "moving_time_err_pct" to
                if (truthComplete) 100.0 * (replay.finalMovingMillis - truthMoving) / truthMoving.coerceAtLeast(1) else unknown,
            "live_vs_final_pct" to 100.0 * (replay.liveDistanceMeters - replay.finalDistanceMeters) / replay.finalDistanceMeters,
            "raw_sum_err_pct" to if (truthComplete) 100.0 * (rawLength(delivered) - truthMeters) / truthMeters else unknown,
        )
    }

    /**
     * Breaks between drawn segments. A break is a "moving gap" when the truth travelled more than
     * [MOVING_GAP_METERS] across it, and "spurious" when, on top of that, fixes kept arriving at the
     * interval (no delivered gap past 3 intervals): the recorder cut a trace that was not interrupted.
     */
    private fun gapMetrics(
        truth: Truth,
        delivered: List<TrackPointEntity>,
        drawn: List<TrackPointEntity>,
        intervalMillis: Long,
    ): Map<String, Any?> {
        var breaks = 0
        var moving = 0
        var spurious = 0
        var maxGap = 0.0
        for (k in 1 until drawn.size) {
            if (drawn[k].segment == drawn[k - 1].segment) continue
            breaks++
            val a = drawn[k - 1].ts
            val b = drawn[k].ts
            val travelled = truth.arcAt(b) - truth.arcAt(a)
            maxGap = maxOf(maxGap, travelled)
            if (travelled <= MOVING_GAP_METERS) continue
            moving++
            val inside = delivered.filter { it.ts in a..b }.map { it.ts }
            val longest = inside.zipWithNext { x, y -> y - x }.maxOrNull() ?: (b - a)
            if (longest <= 3 * intervalMillis) spurious++
        }
        return linkedMapOf(
            "segments" to breaks + 1,
            "breaks" to breaks,
            "moving_gaps" to moving,
            "spurious_breaks" to spurious,
            "max_gap_truth_m" to maxGap,
        )
    }

    private fun rawLength(points: List<TrackPointEntity>): Double =
        points.zipWithNext { a, b -> com.personaltrack.core.Geo.haversineMeters(a.lat, a.lon, b.lat, b.lon) }.sum()

    fun rms(values: List<Double>): Double = if (values.isEmpty()) Double.NaN else sqrt(values.sumOf { it * it } / values.size)

    fun absMax(values: List<Double>): Double = values.filter { !it.isNaN() }.maxOfOrNull { abs(it) } ?: Double.NaN
}

internal object Stats {
    fun percentile(
        values: List<Double>,
        share: Double,
    ): Double {
        if (values.isEmpty()) return Double.NaN
        val sorted = values.sorted()
        return sorted[(share * (sorted.size - 1)).toInt()]
    }
}
