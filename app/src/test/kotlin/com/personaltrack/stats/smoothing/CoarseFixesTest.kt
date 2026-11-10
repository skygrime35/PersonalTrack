package com.personaltrack.stats.smoothing

import com.personaltrack.data.db.TrackPointEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class CoarseFixesTest {
    /** Eastbound at 12 m/s, one fix every 12 s; every fourth fix a 100 m network fix without speed, 180 m north. */
    private fun drive(withSpeed: Boolean): List<TrackPointEntity> =
        (0 until 30).map {
            val coarse = it % 4 == 2
            TrackPointEntity(
                tripId = 1L,
                ts = BASE_TS + it * 12_000L,
                lat = TEST_PLANE.latFromNorth(if (coarse) 180.0 else 0.0),
                lon = TEST_PLANE.lonFromEast(12.0 * 12.0 * it),
                accuracyMeters = if (coarse) 100f else 6f,
                speedMps = if (coarse || !withSpeed) null else 12f,
                speedAccuracyMps = if (coarse || !withSpeed) null else 3f,
            )
        }

    private fun drawnNorth(points: List<TrackPointEntity>): List<Double> {
        val track = RobustTrackSmoother.smooth(points)
        return (0 until track.size).map { TEST_PLANE.northMeters(track.lat[it]) }
    }

    @Test
    fun `a coarse fix without speed amid a GNSS drive is drawn on its neighbours' line`() {
        val points = drive(withSpeed = true)
        val north = drawnNorth(points)
        val coarse = points.indices.filter { points[it].accuracyMeters == 100f && it in 1 until points.size - 1 }
        assertTrue(coarse.isNotEmpty())
        coarse.forEach { assertTrue("fix $it drawn ${north[it]} m off", abs(north[it]) < 10.0) }
    }

    @Test
    fun `a coarse fix beside a run cut, or alone between two, is drawn off its raw position too`() {
        // 12 s deliveries arrive 13-18 s apart: a gap over 15 s cuts the smoother's run right after a coarse fix (owner's
        // 2026-11-09 drive), or on both sides of it, a run of one or two fixes otherwise drawn raw.
        val times = listOf(0L, 13L, 26L, 44L, 57L, 70L, 88L, 106L, 124L, 142L, 155L, 171L, 189L, 202L)
        val coarse = setOf(3, 7, 10)
        val points =
            times.mapIndexed { i, t ->
                TrackPointEntity(
                    tripId = 1L,
                    ts = BASE_TS + t * 1_000L,
                    lat = TEST_PLANE.latFromNorth(if (i in coarse) 180.0 else 0.0),
                    lon = TEST_PLANE.lonFromEast(12.0 * t),
                    accuracyMeters = if (i in coarse) 100f else 6f,
                    speedMps = if (i in coarse) null else 12f,
                    speedAccuracyMps = if (i in coarse) null else 3f,
                )
            }
        val north = drawnNorth(points)
        coarse.forEach { assertTrue("fix $it drawn ${north[it]} m off", abs(north[it]) < 30.0) }
    }

    @Test
    fun `without a moving GNSS fix on both sides the rule never applies`() {
        val points = drive(withSpeed = false)
        val inputs = RunInputs(points.size).apply { load(points, 0, points.size, TEST_PLANE) }
        val nominal = 100.0 * 100.0
        points.indices.filter { points[it].accuracyMeters == 100f }.forEach { assertEquals(nominal, inputs.positionVariance[it], 1e-6) }
    }
}
