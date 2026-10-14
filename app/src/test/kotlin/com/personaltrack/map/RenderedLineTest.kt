package com.personaltrack.map

import com.personaltrack.core.LocalPlane
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

class RenderedLineTest {
    private val plane = LocalPlane(45.0, 5.0)

    private fun point(
        east: Double,
        north: Double,
        second: Int,
        bearing: Float? = null,
        segment: Int = 0,
        speed: Float? = 10f,
    ) = TrackRenderer.TrackPoint(
        lat = plane.latFromNorth(north),
        lon = plane.lonFromEast(east),
        segment = segment,
        ts = second * 1_000L,
        speedMps = speed,
        bearingDeg = bearing,
    )

    /** A 30 m roundabout driven clockwise at 10 m/s with a fix every [stepSeconds], headings exact. */
    private fun circle(
        stepSeconds: Int,
        laps: Int = 1,
    ): List<TrackRenderer.TrackPoint> {
        val radius = 30.0
        val seconds = (laps * 2 * Math.PI * radius / 10.0).toInt()
        return (0..seconds step stepSeconds).map { s ->
            val angle = s * 10.0 / radius
            point(radius * sin(angle), radius * cos(angle), s, Math.toDegrees(angle + Math.PI / 2).toFloat() % 360f)
        }
    }

    @Test
    fun `the drawn line stays within the tolerance of the full curved line, curves kept`() {
        val points = circle(stepSeconds = 4, laps = 3)
        val full = TrackCurves.densify(points)
        assertTrue("the circle must carry curves", full.size > points.size)

        val rendered = RenderedLine.of(points)

        assertTrue(RenderedLineCheck.maxDeviation(full, rendered) <= RenderedLine.DETAIL_TOLERANCE_METERS + 1e-6)
        assertTrue("curve vertices survive in a bend", rendered.size > points.size)
        assertEquals(points.first().ts, rendered.first().ts)
        assertEquals(points.last().ts, rendered.last().ts)
    }

    @Test
    fun `rendered points carry no heading, so the renderer's own curves leave them alone`() {
        val rendered = RenderedLine.of(circle(stepSeconds = 4))

        assertTrue(rendered.all { it.bearingDeg == null })
        assertSame(rendered, TrackCurves.densify(rendered))
    }

    @Test
    fun `both ends of every segment break are kept, so dashed joins are judged on the same pairs`() {
        val straight = (0..100).map { point(it * 10.0, 0.0, it) }
        val afterShortBreak = (0..100).map { point(1_010.0 + it * 10.0, 0.0, 105 + it, segment = 1) }
        val afterLongBreak = (0..100).map { point(3_000.0 + it * 10.0, 0.0, 400 + it, segment = 2) }
        val points = straight + afterShortBreak + afterLongBreak

        val rendered = RenderedLine.of(points)

        val breaks = (1 until rendered.size).filter { rendered[it].segment != rendered[it - 1].segment }
        val originalBreaks = (1 until points.size).filter { points[it].segment != points[it - 1].segment }
        assertEquals(
            originalBreaks.map { points[it - 1] to points[it] },
            breaks.map { rendered[it - 1] to rendered[it] },
        )
        assertEquals(
            originalBreaks.map { DashedJoins.isDashed(points[it - 1], points[it]) },
            breaks.map { DashedJoins.isDashed(rendered[it - 1], rendered[it]) },
        )
        assertEquals(6, rendered.size)
    }

    @Test
    fun `a curve across a short break never turns into a dashed join`() {
        // Chord just under the dashed threshold, 14 s apart (a short break), every heading pair the
        // curve accepts: the last curve vertex before the break is closer to the point after it.
        val chord = DashedJoins.MIN_CHORD_METERS - 1.0
        for (left in -70..70 step 10) {
            for (right in -70..70 step 10) {
                val a = point(0.0, 0.0, 0, bearing = ((90 - left + 360) % 360).toFloat(), speed = 21f)
                val b = point(chord, 0.0, 14, bearing = ((90 + right + 360) % 360).toFloat(), segment = 1, speed = 21f)
                assertFalse(DashedJoins.isDashed(a, b))
                val rendered = RenderedLine.of(listOf(a, b), toleranceMeters = 0.0)
                val k = (1 until rendered.size).single { rendered[it].segment != rendered[it - 1].segment }
                assertFalse("headings $left/$right", DashedJoins.isDashed(rendered[k - 1], rendered[k]))
            }
        }
    }

    @Test
    fun `past the vertex cap the tolerance rises until the line fits`() {
        val points = circle(stepSeconds = 1, laps = 20)

        val rendered = RenderedLine.of(points, toleranceMeters = 0.01, maxVertices = 200)

        assertTrue("${rendered.size} vertices", rendered.size <= 200)
        assertEquals(points.first().ts, rendered.first().ts)
        assertEquals(points.last().ts, rendered.last().ts)
    }

    @Test
    fun `several trips share one cap, each keeps its own ends`() {
        val trips = mapOf(1L to circle(stepSeconds = 1, laps = 5), 2L to circle(stepSeconds = 1, laps = 5))

        val rendered = RenderedLine.ofTrips(trips, toleranceMeters = 0.01, maxVertices = 300)

        assertTrue(rendered.values.sumOf { it.size } <= 300)
        trips.forEach { (id, points) ->
            assertEquals(points.first().ts, rendered.getValue(id).first().ts)
            assertEquals(points.last().ts, rendered.getValue(id).last().ts)
        }
    }

    @Test
    fun `empty and single-point trips come back drawable`() {
        assertTrue(RenderedLine.of(emptyList()).isEmpty())
        assertEquals(1, RenderedLine.of(listOf(point(0.0, 0.0, 0, bearing = 90f))).size)
    }
}
