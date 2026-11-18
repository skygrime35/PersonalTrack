package com.personaltrack.eval

import com.personaltrack.stats.smoothing.BreakPatternScenarios
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/**
 * The break patterns of a real backup ([BreakPatternScenarios]) through the production pipeline and the
 * bench's own metrics: no needle, a sparse stop drawn nearly still, a 1 s recording cut by dropouts
 * measured like an uncut one.
 */
class BreakPatternTraceTest {
    private val rows: Map<String, Map<String, Any?>> by lazy {
        BreakPatternScenarios.scenarios().associate { scenario ->
            scenario.name to BenchCase.run(BenchTraces.synthetic(scenario), scenario.intervalSeconds).metrics
        }
    }

    private fun metric(
        scenario: String,
        name: String,
    ): Double = (rows.entries.single { scenario in it.key }.value[name] as Number).toDouble()

    @Test
    fun `prints the break-pattern table`() {
        val columns = listOf("needles", "needle_max_m", "still_drawn_m", "cross_max_m", "distance_err_pct", "moving_time_err_pct")
        println("| scenario | " + columns.joinToString(" | ") + " |")
        rows.forEach { (name, metrics) ->
            val cells = columns.map { String.format(Locale.ROOT, "%.2f", (metrics[it] as Number).toDouble()) }
            println("| $name | " + cells.joinToString(" | ") + " |")
        }
    }

    @Test
    fun `an isolated far fix or a run-end jump draws no needle`() {
        for (scenario in listOf("far fix between outages", "burst with a run-end jump", "run-end jump at a stop")) {
            rows.filterKeys { scenario in it }.forEach { (name, metrics) -> assertEquals(name, 0, metrics["needles"]) }
        }
        assertTrue(metric("walk, far fix", "distance_err_pct") < 2.0)
    }

    @Test
    fun `a sparse pre-0_21 stop is drawn nearly still`() {
        for (scenario in listOf("walk, sparse", "car, sparse")) {
            assertTrue("$scenario ${metric(scenario, "still_drawn_m")}", metric(scenario, "still_drawn_m") < 10.0)
        }
    }

    @Test
    fun `a 1 s recording cut by dropouts measures like an uncut one`() {
        assertTrue(metric("walk, 1 s dropouts", "distance_err_pct") < 3.0)
        assertTrue(metric("walk, 1 s dropouts", "cross_max_m") < 15.0)
    }
}
