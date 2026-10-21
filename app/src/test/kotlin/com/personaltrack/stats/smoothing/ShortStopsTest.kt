package com.personaltrack.stats.smoothing

import com.personaltrack.data.db.TrackPointEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ShortStopsTest {
    /**
     * Eastbound at 1.3 m/s, one fix a second; from second 30 the Doppler reads exactly 0 for [stillSeconds] while the fixes
     * stay where they were, then the fixes resume [resumeEast] metres further on (the walker stopped: 1.3 m beyond; the
     * provider held its position while the walker went on: the whole way caught up at once).
     */
    private fun walk(
        stillSeconds: Int,
        resumeEast: Double,
        interval: Int = 1,
    ): List<TrackPointEntity> {
        var east = 0.0
        return (0..80 step interval).map { second ->
            val still = second in 30 until 30 + stillSeconds
            east =
                when {
                    second < 30 -> 1.3 * second
                    still -> east
                    second == 30 + stillSeconds -> east + resumeEast
                    else -> east + 1.3 * interval
                }
            TrackPointEntity(
                tripId = 1L,
                ts = BASE_TS + second * 1_000L,
                lat = TEST_PLANE.latFromNorth(0.0),
                lon = TEST_PLANE.lonFromEast(east),
                accuracyMeters = 4f,
                speedMps = if (still) 0f else 1.3f,
                speedAccuracyMps = 0.9f,
                bearingDeg = if (still) null else 90f,
            )
        }
    }

    @Test
    fun `a short stop the fixes confirm rests its pairs, at 1 Hz and at 3 s`() {
        val stopped = ShortStops.pairs(walk(stillSeconds = 9, resumeEast = 1.3), 0)
        assertEquals((31..38).toList(), stopped.indices.filter { stopped[it] })
        val sparse = walk(stillSeconds = 9, resumeEast = 3.9, interval = 3)
        val sparseStopped = ShortStops.pairs(sparse, 0)
        assertEquals(listOf(11, 12), sparseStopped.indices.filter { sparseStopped[it] })
    }

    @Test
    fun `a Doppler dip the fixes cross at walking speed is no stop`() {
        assertTrue(ShortStops.pairs(walk(stillSeconds = 9, resumeEast = 1.3 * 10), 0).none { it })
    }

    @Test
    fun `a stop longer than the live freeze horizon is left to the other rules`() {
        assertTrue(ShortStops.pairs(walk(stillSeconds = 46, resumeEast = 1.3), 0).none { it })
    }

    @Test
    fun `the result starts at the pair into the first point asked for`() {
        val points = walk(stillSeconds = 9, resumeEast = 1.3)
        val stopped = ShortStops.pairs(points, 35)
        assertEquals(points.size - 35, stopped.size)
        assertEquals((0..3).toList(), stopped.indices.filter { stopped[it] })
    }
}
