package com.personaltrack.stats.smoothing

import com.personaltrack.data.db.TrackPointEntity
import org.junit.Assert.assertEquals
import org.junit.Test

class FakeBearingTest {
    /** One fix per entry: (speed, bearing, segment), 3 s apart, walking north. */
    private fun points(vararg fixes: Triple<Float?, Float?, Int>): List<TrackPointEntity> =
        fixes.mapIndexed { i, (speed, bearing, segment) ->
            TrackPointEntity(
                tripId = 1L,
                ts = BASE_TS + 3_000L * i,
                lat = TEST_PLANE.latFromNorth(4.0 * i),
                lon = TEST_PLANE.lonFromEast(0.0),
                accuracyMeters = 6f,
                speedMps = speed,
                speedAccuracyMps = speed?.let { 0.3f },
                bearingDeg = bearing,
                segment = segment,
            )
        }

    private fun fakes(points: List<TrackPointEntity>) = points.indices.map { FakeBearing.isFake(points, it) }

    @Test
    fun `a chain of 90 opened by a fix without speed is fake until another bearing`() {
        val points =
            points(
                Triple(1.3f, 2f, 0),
                Triple(null, 90f, 0),
                Triple(1.2f, 90f, 0),
                Triple(0.7f, 90f, 0),
                Triple(1.3f, 4f, 0),
                Triple(1.3f, 90f, 0),
            )
        assertEquals(listOf(false, true, true, true, false, false), fakes(points))
    }

    @Test
    fun `a chain of 90 opening a segment after another is fake, the trip's first fix is not judged`() {
        val points =
            points(
                Triple(1.3f, 90f, 0),
                Triple(1.3f, 90f, 0),
                Triple(1.6f, 90f, 1),
                Triple(1.2f, 90f, 1),
                Triple(1.4f, 340f, 1),
            )
        assertEquals(listOf(false, false, true, true, false), fakes(points))
    }

    @Test
    fun `a 90 reached from another bearing or after a fix without bearing is kept`() {
        val points =
            points(
                Triple(13f, 89f, 0),
                Triple(13f, 90f, 0),
                Triple(13f, 90f, 0),
                Triple(null, 90f, 0),
                Triple(1.1f, null, 0),
                Triple(1.2f, 90f, 0),
            )
        assertEquals(listOf(false, false, false, true, false, false), fakes(points))
    }

    @Test
    fun `a fake bearing loads as a speed-only reading`() {
        val points = points(Triple(1.3f, 0f, 0), Triple(null, 90f, 0), Triple(1.3f, 90f, 0), Triple(1.3f, 0f, 0), Triple(1.3f, 90f, 0))
        val inputs = RunInputs(points.size).apply { load(points, 0, points.size, TEST_PLANE) }
        assertEquals(RunInputs.VELOCITY_SPEED_ONLY, inputs.velocityKind[2])
        assertEquals(RunInputs.VELOCITY_DOPPLER, inputs.velocityKind[4])
    }
}
