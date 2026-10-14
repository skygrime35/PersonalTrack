package com.personaltrack.recording

import com.personaltrack.data.db.TrackPointEntity
import com.personaltrack.stats.smoothing.FlpLikeScenarios
import com.personaltrack.stats.smoothing.SmoothedTotals
import com.personaltrack.stats.smoothing.generate
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * The live distance of a long indoor stop under a fused provider follows the stored one: replayed fix by
 * fix through the recorder, it never runs more than 2 % above the one-shot total of the same points, nor
 * above the final total, and ends within 2 % of it. Before resting long-still steps, the sparse pairs of
 * the stop's slow-cadence stretch counted the shift between two tail windows' collapse points as
 * distance: +5.3 % (55 min) and +3.9 % (5 h) during the stop, +2.7 % and +2.3 % at stop.
 */
class LiveTotalsIndoorStopTest {
    @Test
    fun `the live distance of an FLP indoor stop never inflates past the stored one`() {
        FlpLikeScenarios.scenarios().filter { "indoor stop" in it.name }.forEach { scenario ->
            val fixes = generate(scenario).fixes
            val processor = TrackPointProcessor()
            val stored = ArrayList<TrackPointEntity>()
            val live = ArrayList<Double>()
            var nextCheck = fixes.first().ts + CHECK_EVERY_MILLIS
            fixes.forEach { fix ->
                val point = processor.process(fix.toRawFix(), INTERVAL_MILLIS)?.point ?: return@forEach
                stored += point
                live += processor.currentDistanceMeters
                if (point.ts >= nextCheck) {
                    nextCheck += CHECK_EVERY_MILLIS
                    val oneShot = SmoothedTotals.of(stored).distanceMeters
                    val atTs = (point.ts - fixes.first().ts) / 1_000
                    assertTrue(
                        "${scenario.name} at $atTs s: live ${live.last()} vs one-shot $oneShot",
                        live.last() <= oneShot * (1.0 + TOLERANCE),
                    )
                }
            }
            val final = TripFinalizer.finalize(fixes.first().ts, stored).distanceMeters
            assertTrue("${scenario.name}: live ${live.last()} vs final $final", abs(live.last() - final) <= final * TOLERANCE)
            val peak = live.max()
            assertTrue("${scenario.name}: live peaked at $peak, final $final", peak <= final * (1.0 + TOLERANCE))
        }
    }

    private companion object {
        const val INTERVAL_MILLIS = 1_000L
        const val CHECK_EVERY_MILLIS = 120_000L
        const val TOLERANCE = 0.02
    }
}
