package com.personaltrack.stats.smoothing

import com.personaltrack.data.db.TrackPointEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BearingConsistencyTest {
    /** [BearingConsistency.count] over every run of [points], as [RobustTrackSmoother] does. */
    private fun counts(points: List<TrackPointEntity>): IntArray {
        val counts = IntArray(2)
        var from = 0
        while (from < points.size) {
            var to = from + 1
            while (to < points.size && !RobustTrackSmoother.startsNewRun(points[to - 1], points[to])) to++
            if (to - from >= SmoothingModel.MIN_RUN_POINTS) {
                val inputs = RunInputs(to - from)
                inputs.loadMeasurements(points, from, to - from, TEST_PLANE)
                BearingConsistency.count(inputs, counts)
            }
            from = to
        }
        return counts
    }

    private fun fix(
        second: Int,
        east: Double,
        north: Double,
        speed: Double,
        bearing: Double,
    ) = TrackPointEntity(
        tripId = 1L,
        ts = BASE_TS + second * 1_000L,
        lat = TEST_PLANE.latFromNorth(north),
        lon = TEST_PLANE.lonFromEast(east),
        accuracyMeters = 4f,
        speedMps = speed.toFloat(),
        speedAccuracyMps = 0.3f,
        bearingDeg = bearing.toFloat(),
    )

    @Test
    fun `a sound bearing stream is never called broken, a zeroed, frozen or random one always`() {
        BadBearingScenarios.scenarios().forEach { scenario ->
            val counts = counts(generate(scenario).fixes)
            val broken = BearingConsistency.isBroken(counts)
            assertEquals("${scenario.name}: ${counts.toList()}", scenario.bearingFault != BearingFault.NONE, broken)
        }
    }

    @Test
    fun `the real-world scenarios with a sound bearing are not called broken`() {
        com.personaltrack.recording.PipelineEvaluationTest.scenarios().forEach { scenario ->
            val counts = counts(generate(scenario).fixes)
            assertFalse("${scenario.name}: ${counts.toList()}", BearingConsistency.isBroken(counts))
        }
    }

    @Test
    fun `positions frozen and then jumping do not judge a sound bearing`() {
        // Eastbound walk at 1.5 m/s with a sound bearing; the fixes freeze for 2 minutes, then jump
        // to where the walker really is, 180 m further and 60 m to the north (a stale chipset fix).
        val points =
            (0..300).map { second ->
                val frozen = second in 60..180
                val east = if (frozen) 90.0 else 1.5 * second
                val north = if (second > 180) 60.0 else 0.0
                fix(second, east, north, 1.5, 90.0)
            }

        val counts = counts(points)

        assertTrue("tested ${counts[0]}", counts[0] >= SmoothingModel.MIN_TESTED)
        assertEquals(0, counts[1])
    }

    @Test
    fun `a broken stream keeps its speed, the smoothed track still moves at the Doppler speed`() {
        // Eastbound at 10 m/s, 7 s apart, bearing 0: the positions and the speed say east at 10 m/s.
        val points = (0..30).map { fix(it * 7, 70.0 * it, 0.0, 10.0, 0.0) }
        assertTrue(BearingConsistency.isBroken(counts(points)))

        val smoothed = RobustTrackSmoother.smooth(points)

        for (i in 2 until points.size - 2) {
            assertEquals("east speed at $i", 10.0, smoothed.eastVelocityMps[i], 0.3)
            assertEquals("north speed at $i", 0.0, smoothed.northVelocityMps[i], 0.3)
        }
    }
}
