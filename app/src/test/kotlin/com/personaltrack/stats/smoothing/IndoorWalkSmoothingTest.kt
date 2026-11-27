package com.personaltrack.stats.smoothing

import com.personaltrack.core.Geo
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot

/** [RobustTrackSmoother] and [SmoothedTotals] on [IndoorWalkScenarios]: a walk the positions show under a still Doppler. */
class IndoorWalkSmoothingTest {
    private class Measure(
        /** Largest distance from a drawn point to its truth over the indoor walk in. */
        val walkMax: Double,
        /** Median distance from a drawn point to its truth while the truth stands in the stop point. */
        val stopMedian: Double,
        /** Drawn length while the truth stands still. */
        val stillDrawn: Double,
        val distance: Double,
        val truthLength: Double,
    )

    private fun measure(scenario: Scenario): Measure {
        val track = generate(scenario)
        val fixes = track.fixes
        val smoothed = RobustTrackSmoother.smooth(fixes)

        fun error(i: Int) =
            hypot(
                TEST_PLANE.eastMeters(smoothed.lon[i]) - track.truthEast[i],
                TEST_PLANE.northMeters(smoothed.lat[i]) - track.truthNorth[i],
            )
        val seconds = fixes.map { (it.ts - BASE_TS) / 1_000.0 }
        val walk = fixes.indices.filter { seconds[it] in WALK_IN_SECONDS }
        val stop = fixes.indices.filter { track.stationary[it] && seconds[it] > WALK_IN_SECONDS.endInclusive }
        val stillDrawn =
            (1 until fixes.size).filter { track.stationary[it] && track.stationary[it - 1] && seconds[it] > 60.0 }.sumOf {
                Geo.haversineMeters(smoothed.lat[it - 1], smoothed.lon[it - 1], smoothed.lat[it], smoothed.lon[it])
            }
        return Measure(
            walk.maxOf { error(it) },
            stop.map { error(it) }.sorted()[stop.size / 2],
            stillDrawn,
            SmoothedTotals.of(fixes, smoothed).distanceMeters,
            track.truthLength,
        )
    }

    @Test
    fun `a walk under a still Doppler is drawn and counted, at 1 s and 3 s`() {
        // Before PositionWalks: walk max 11.5 m (1 s) and 7.8 m (3 s), distance -19.5 % and -5.7 %; after: 5.7 and 4.8 m,
        // +2.9 % and -1.1 %.
        val cases = listOf(IndoorWalkScenarios.scenarios().first() to 8.0, IndoorWalkScenarios.scenarios3s().first() to 6.5)
        for ((scenario, walkBound) in cases) {
            val m = measure(scenario)
            assertTrue("${scenario.name}: walk max ${m.walkMax} m", m.walkMax < walkBound)
            val error = m.distance / m.truthLength - 1.0
            assertTrue("${scenario.name}: distance error $error", abs(error) < 0.05)
            assertTrue("${scenario.name}: stop median ${m.stopMedian} m", m.stopMedian < 10.0)
        }
    }

    @Test
    fun `a sweep of the positions under exact zeros is no walk and stays where it was`() {
        val scenario = IndoorWalkScenarios.scenarios().first { "exact zeros" in it.name }
        assertFalse(PositionWalks.of(generate(scenario).fixes).any { it })
        // Unchanged by PositionWalks: 31.7 m of the sweep's 80 m drawn (the long stillness's drift guard breaks it).
        assertTrue(measure(scenario).stillDrawn < 35.0)
    }

    private companion object {
        val WALK_IN_SECONDS = 118.0..163.0
    }
}
