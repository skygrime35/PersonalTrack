package com.personaltrack.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GeoTest {
    // --- haversineMeters / pathLengthMeters (pre-existing behavior, sanity only) ---

    @Test
    fun `haversineMeters of identical points is zero`() {
        assertEquals(0.0, Geo.haversineMeters(48.85, 2.35, 48.85, 2.35), 1e-9)
    }

    // --- boundsAround ---

    @Test
    fun `boundsAround at the equator produces a roughly square bbox in meters`() {
        val radius = 1_000.0
        val bounds = Geo.boundsAround(lat = 0.0, lon = 0.0, radiusMeters = radius)

        // At the equator, cos(lat) = 1, so dLat and dLon degree-spans coincide.
        val latSpanDeg = bounds.maxLat - bounds.minLat
        val lonSpanDeg = bounds.maxLon - bounds.minLon
        assertEquals(latSpanDeg, lonSpanDeg, 1e-9)
    }

    @Test
    fun `boundsAround edge distance is approximately radiusMeters via haversine round-trip`() {
        val lat = 48.85
        val lon = 2.35
        val radius = 1_000.0
        val bounds = Geo.boundsAround(lat, lon, radius)

        // Midpoint of the north edge and of the east edge should each be ~radiusMeters away from
        // the center (round-trip through the haversine distance already tested/trusted above).
        // Tolerance is generous: boundsAround uses a flat-degree approximation (111_320 m/deg),
        // not exact spherical geometry, so a few meters of drift over 1 km is expected.
        val northDistance = Geo.haversineMeters(lat, lon, bounds.maxLat, lon)
        val eastDistance = Geo.haversineMeters(lat, lon, lat, bounds.maxLon)
        assertTrue("north distance was $northDistance", Math.abs(northDistance - radius) < 5.0)
        assertTrue("east distance was $eastDistance", Math.abs(eastDistance - radius) < 5.0)
    }

    @Test
    fun `boundsAround longitude span widens with latitude due to cos(lat)`() {
        val radius = 1_000.0
        val equatorBounds = Geo.boundsAround(lat = 0.0, lon = 0.0, radiusMeters = radius)
        val highLatBounds = Geo.boundsAround(lat = 70.0, lon = 0.0, radiusMeters = radius)

        val equatorLonSpan = equatorBounds.maxLon - equatorBounds.minLon
        val highLatLonSpan = highLatBounds.maxLon - highLatBounds.minLon

        // Same ground radius, but a degree of longitude covers less ground at high latitude, so
        // more degrees of longitude are needed to cover the same radiusMeters.
        assertTrue(highLatLonSpan > equatorLonSpan)

        // Latitude span (degrees) does not depend on cos(lat) at all -- constant across latitudes.
        val equatorLatSpan = equatorBounds.maxLat - equatorBounds.minLat
        val highLatLatSpan = highLatBounds.maxLat - highLatBounds.minLat
        assertEquals(equatorLatSpan, highLatLatSpan, 1e-9)
    }

    @Test
    fun `boundsAround is centered on the input point`() {
        val lat = -33.9
        val lon = 151.2
        val bounds = Geo.boundsAround(lat, lon, radiusMeters = 500.0)

        val centerLat = (bounds.minLat + bounds.maxLat) / 2.0
        val centerLon = (bounds.minLon + bounds.maxLon) / 2.0
        assertEquals(lat, centerLat, 1e-9)
        assertEquals(lon, centerLon, 1e-9)
    }

    @Test
    fun `boundsAround with zero radius collapses to the point`() {
        val bounds = Geo.boundsAround(lat = 10.0, lon = 20.0, radiusMeters = 0.0)
        assertEquals(10.0, bounds.minLat, 1e-9)
        assertEquals(10.0, bounds.maxLat, 1e-9)
        assertEquals(20.0, bounds.minLon, 1e-9)
        assertEquals(20.0, bounds.maxLon, 1e-9)
    }
}
