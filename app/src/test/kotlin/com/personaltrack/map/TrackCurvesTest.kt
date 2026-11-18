package com.personaltrack.map

import com.personaltrack.core.LocalPlane
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

class TrackCurvesTest {
    private val plane = LocalPlane(45.0, 5.0)

    private fun point(
        east: Double,
        north: Double,
        bearing: Float?,
        second: Int,
        speed: Float? = 15f,
        segment: Int = 0,
    ) = TrackRenderer.TrackPoint(
        lat = plane.latFromNorth(north),
        lon = plane.lonFromEast(east),
        segment = segment,
        ts = second * 1_000L,
        speedMps = speed,
        altitude = 100.0 + second,
        bearingDeg = bearing,
    )

    /** A quarter of a 100 m circle centred on the origin, driven clockwise from north to east of it. */
    private fun quarterTurn(
        speed: Float? = 15f,
        segmentB: Int = 0,
        secondB: Int = 10,
    ) = listOf(point(0.0, 100.0, 90f, 0, speed), point(100.0, 0.0, 180f, secondB, speed, segmentB))

    @Test
    fun `points without a heading draw plain chords`() {
        val points = quarterTurn().map { it.copy(bearingDeg = null) }

        assertSame(points, TrackCurves.densify(points))
    }

    @Test
    fun `a constant-radius bend is drawn round, every vertex on the arc`() {
        val drawn = TrackCurves.densify(quarterTurn())

        assertEquals(TrackCurves.MAX_STEPS + 1, drawn.size)
        drawn.forEach {
            val radius = hypot(plane.eastMeters(it.lon), plane.northMeters(it.lat))
            assertEquals("radius at ${it.ts}", 100.0, radius, 0.5)
        }
    }

    @Test
    fun `inserted vertices interpolate time, speed and altitude strictly between the ends`() {
        val drawn = TrackCurves.densify(quarterTurn())

        val inner = drawn.subList(1, drawn.size - 1)
        assertTrue(inner.all { it.ts!! in 1L..9_999L && it.altitude!! > 100.0 && it.altitude!! < 110.0 && it.bearingDeg == null })
        assertEquals(inner.map { it.ts }.sortedBy { it }, inner.map { it.ts })
    }

    @Test
    fun `a straight stretch gets no extra vertex`() {
        val points = listOf(point(0.0, 0.0, 90f, 0), point(150.0, 0.0, 92f, 10), point(300.0, 0.0, 89f, 20))

        assertSame(points, TrackCurves.densify(points))
    }

    @Test
    fun `a segment break over 15 s stays a straight join, a shorter one is curved across`() {
        assertEquals(2, TrackCurves.densify(quarterTurn(segmentB = 1, secondB = 16)).size)
        assertEquals(TrackCurves.densify(quarterTurn()), TrackCurves.densify(quarterTurn(segmentB = 1)).map { it.copy(segment = 0) })
    }

    @Test
    fun `walking pace at both ends draws chords`() {
        assertEquals(2, TrackCurves.densify(quarterTurn(speed = 1.4f)).size)
    }

    @Test
    fun `headings on the same side of the chord would draw an S and are left straight`() {
        val points = listOf(point(0.0, 0.0, 70f, 0), point(100.0, 0.0, 70f, 10))

        assertEquals(2, TrackCurves.densify(points).size)
    }

    @Test
    fun `a heading far off the chord is a disagreement, not a loop to draw`() {
        val points = listOf(point(0.0, 0.0, 0f, 0), point(100.0, 0.0, 170f, 10))

        assertEquals(2, TrackCurves.densify(points).size)
    }

    @Test
    fun `curves are inserted between the right points of a longer line`() {
        val angle = Math.toRadians(45.0)
        val middle = point(100.0 * sin(angle), 100.0 * cos(angle), 135f, 5)
        val points = listOf(point(0.0, 100.0, 90f, 0), middle, point(100.0, 0.0, 180f, 10), point(100.0, -150.0, 180f, 20))

        val drawn = TrackCurves.densify(points)

        assertEquals(listOf(points[0], middle, points[2], points[3]), drawn.filter { it.bearingDeg != null })
        assertTrue(drawn.size > points.size)
        assertEquals(points.last(), drawn.last())
    }
}
