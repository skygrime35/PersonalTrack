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
    fun `a 90 reached from another bearing is kept`() {
        val points =
            points(
                Triple(13f, 89f, 0),
                Triple(13f, 90f, 0),
                Triple(13f, 90f, 0),
                Triple(null, 90f, 0),
                Triple(1.1f, 100f, 0),
                Triple(1.2f, 90f, 0),
            )
        assertEquals(listOf(false, false, false, true, false, false), fakes(points))
    }

    @Test
    fun `a bearing within half a degree of 90 after a fix without bearing opens a chain fake while within 10 deg`() {
        val points =
            points(
                Triple(0.05f, null, 0),
                Triple(6f, 90.3f, 0),
                Triple(5.5f, 95.3f, 0),
                Triple(4.3f, 4.1f, 0),
                Triple(4.2f, 89f, 0),
            )
        assertEquals(listOf(false, true, true, false, false), fakes(points))
    }

    @Test
    fun `an opener past half a degree of 90 is a real heading`() {
        val points = points(Triple(0.05f, null, 0), Triple(6f, 90.6f, 0), Triple(5.5f, 95f, 0))
        assertEquals(listOf(false, false, false), fakes(points))
    }

    @Test
    fun `a chain near 90 lasting over 30 s is a real heading from then on`() {
        val points = points(Triple(null, null, 0), *Array(14) { Triple(8f, 90f + (it % 3), 0) })
        val expected = listOf(false) + List(14) { it < 11 }
        assertEquals(expected, fakes(points))
    }

    @Test
    fun `a fake bearing loads as a speed-only reading`() {
        val points = points(Triple(1.3f, 0f, 0), Triple(null, 90f, 0), Triple(1.3f, 90f, 0), Triple(1.3f, 0f, 0), Triple(1.3f, 90f, 0))
        val inputs = RunInputs(points.size).apply { load(points, 0, points.size, TEST_PLANE) }
        assertEquals(RunInputs.VELOCITY_SPEED_ONLY, inputs.velocityKind[2])
        assertEquals(RunInputs.VELOCITY_DOPPLER, inputs.velocityKind[4])
    }
}
