package com.personaltrack.eval

import com.personaltrack.recording.drawnLine
import com.personaltrack.stats.smoothing.BadBearingScenarios
import com.personaltrack.stats.smoothing.SyntheticRoutes
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale
import kotlin.math.PI
import kotlin.math.hypot

/**
 * A device whose bearing is wrong (constant 0 like the Android emulator, frozen, random) while its
 * speed and positions are sound must not wreck the drawn trace: the urban car route of
 * [BadBearingScenarios] through the production pipeline and the bench's own metrics, against the same
 * route with a sound bearing. The roundabout's signed loop area (counter-clockwise positive) is what
 * collapsed in 0.22.0: about 4 fixes per loop at 7 s, and a confident wrong Doppler direction folded
 * them into a spike.
 */
class BadBearingTraceTest {
    private class Row(val name: String, val metrics: Map<String, Any?>, val loopArea: Double, val rawLoopArea: Double)

    private val rows: List<Row> by lazy {
        BadBearingScenarios.scenarios().map { scenario ->
            val trace = BenchTraces.synthetic(scenario)
            val case = BenchCase.run(trace, scenario.intervalSeconds)
            val window = roundaboutWindow(trace.truth)
            Row(
                scenario.name,
                case.metrics,
                loopArea(DrawnPath(case.replay.line, trace.truth), window),
                loopArea(DrawnPath(drawnLine(case.replay.stored), trace.truth), window),
            )
        }
    }

    @Test
    fun `prints the bad-bearing table`() {
        println(table())
    }

    @Test
    fun `a wrong bearing stream leaves the trace about as good as a sound one`() {
        val sound = rows.filter { "bearing none" in it.name }.associateBy { it.name.substringAfter(" @") }
        rows.filter { "bearing none" !in it.name }.forEach { row ->
            val reference = sound.getValue(row.name.substringAfter(" @"))
            for ((metric, slack) in listOf("cross_p95_m" to 1.5, "corner_mean_m" to 2.0)) {
                val value = row.metrics[metric] as Double
                val limit = reference.metrics[metric] as Double + slack
                assertTrue("${row.name} $metric $value > $limit", value <= limit)
            }
            assertTrue("${row.name} roundabout loop area ${row.loopArea}", row.loopArea >= 0.6 * TRUTH_LOOP_AREA)
        }
    }

    private fun table(): String {
        val header =
            "| scenario | cross p95 / max (m) | corner mean / max (m) | heading jitter (deg) | distance err (%) | " +
                "loop area drawn / raw (%) |"
        val lines =
            rows.map { row ->
                val m = row.metrics
                "| ${row.name} | ${f(m["cross_p95_m"])} / ${f(m["cross_max_m"])} | ${f(m["corner_mean_m"])} / ${f(m["corner_max_m"])} | " +
                    "${f(m["heading_jitter_rms_deg"])} | ${f(m["distance_err_pct"], 2)} | " +
                    "${f(100 * row.loopArea / TRUTH_LOOP_AREA, 0)} / ${f(100 * row.rawLoopArea / TRUTH_LOOP_AREA, 0)} |"
            }
        return (listOf(header, "|" + "---|".repeat(6)) + lines).joinToString("\n")
    }

    private fun f(
        value: Any?,
        decimals: Int = 1,
    ) = (value as? Double)?.takeIf { !it.isNaN() }?.let { String.format(Locale.ROOT, "%.${decimals}f", it) } ?: "-"

    internal companion object {
        /** The roundabout of [SyntheticRoutes.urbanCar]: 40 m radius, one full turn. */
        val TRUTH_LOOP_AREA = PI * 40.0 * 40.0

        /** Truth times at which the route enters and leaves the roundabout. */
        fun roundaboutWindow(truth: Truth): LongRange {
            val pieces = SyntheticRoutes.urbanCar
            val start = pieces.take(5).sumOf { it.length }
            val end = start + pieces[5].length
            var travelled = 0.0
            var enter = truth.ts.first()
            var leave = truth.ts.last()
            for (k in 1 until truth.ts.size) {
                val before = travelled
                travelled += hypot(truth.east[k] - truth.east[k - 1], truth.north[k] - truth.north[k - 1])
                if (before < start && travelled >= start) enter = truth.ts[k]
                if (before < end && travelled >= end) leave = truth.ts[k]
            }
            return enter..leave
        }

        /** Signed shoelace area of the drawn line between [window]'s ends, closed by a chord. */
        fun loopArea(
            path: DrawnPath,
            window: LongRange,
        ): Double {
            val ring = (0 until path.size).filter { path.ts[it] in window }
            var twice = 0.0
            for (i in ring.indices) {
                val a = ring[i]
                val b = ring[(i + 1) % ring.size]
                twice += path.east[a] * path.north[b] - path.east[b] * path.north[a]
            }
            return twice / 2.0
        }
    }
}
