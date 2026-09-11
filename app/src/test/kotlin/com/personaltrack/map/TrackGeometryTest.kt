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
        assertNull(multiLineStringOf(emptyList()))
    }

    @Test
    fun `a run of two or more points becomes a plain line string`() {
        val points = listOf(point(1.0, 1.0), point(2.0, 2.0), point(3.0, 3.0))

        val geometry = multiLineStringOf(points)

        assertEquals(1, geometry?.lineStrings()?.size)
        assertEquals(3, geometry?.lineStrings()?.first()?.coordinates()?.size)
    }

    @Test
    fun `a lone point in a single-point segment still draws, as a degenerate two-point line`() {
        val geometry = multiLineStringOf(listOf(point(1.0, 1.0)))

        val coordinates = geometry?.lineStrings()?.single()?.coordinates()
        assertEquals(2, coordinates?.size)
        assertEquals(coordinates?.get(0), coordinates?.get(1))
    }

    @Test
    fun `a single-point segment between two multi-point segments still draws`() {
        val points =
            listOf(
                point(1.0, 1.0, segment = 0),
                point(1.0, 2.0, segment = 0),
                point(5.0, 5.0, segment = 1),
                point(9.0, 9.0, segment = 2),
                point(9.0, 10.0, segment = 2),
            )

        val geometry = multiLineStringOf(points)

        val runs = geometry?.lineStrings()
        assertEquals(3, runs?.size)
        // The isolated fix (segment 1) is the middle run: a degenerate two-point line over itself.
        val loneRunCoordinates = runs?.get(1)?.coordinates()
        assertEquals(2, loneRunCoordinates?.size)
        assertEquals(loneRunCoordinates?.get(0), loneRunCoordinates?.get(1))
        assertEquals(5.0, loneRunCoordinates?.get(0)?.latitude())
        assertEquals(5.0, loneRunCoordinates?.get(0)?.longitude())
    }
}
