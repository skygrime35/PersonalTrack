package com.personaltrack.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TrackGeometryTest {
    private fun point(
        lat: Double,
        lon: Double,
        segment: Int = 0,
    ) = TrackRenderer.TrackPoint(lat = lat, lon = lon, segment = segment)

    @Test
    fun `empty input yields no geometry`() {
        assertNull(continuousLineOf(emptyList()))
    }

    @Test
    fun `a run of two or more points becomes a plain line string`() {
        val points = listOf(point(1.0, 1.0), point(2.0, 2.0), point(3.0, 3.0))

        assertEquals(3, continuousLineOf(points)?.coordinates()?.size)
    }

    @Test
    fun `a lone point still draws, as a degenerate two-point line`() {
        val coordinates = continuousLineOf(listOf(point(1.0, 1.0)))?.coordinates()

        assertEquals(2, coordinates?.size)
        assertEquals(coordinates?.get(0), coordinates?.get(1))
    }

    @Test
    fun `segment breaks are joined into one line through every point, in order`() {
        val points =
            listOf(
                point(1.0, 1.0, segment = 0),
                point(1.0, 2.0, segment = 0),
                point(5.0, 5.0, segment = 1),
                point(9.0, 9.0, segment = 2),
                point(9.0, 10.0, segment = 2),
            )

        val coordinates = continuousLineOf(points)?.coordinates()

        assertEquals(points.map { it.lon to it.lat }, coordinates?.map { it.longitude() to it.latitude() })
    }
}
