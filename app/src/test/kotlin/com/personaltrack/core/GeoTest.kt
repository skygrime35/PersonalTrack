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

    // --- plausibleDistanceMeters ---

    @Test
    fun `an ordinary pair well under the speed cap is trusted in full`() {
        // ~111.3m over 7s => ~15.9 m/s, comfortably under the 70 m/s cap.
        val distance = Geo.haversineMeters(45.0, 5.0, 45.001, 5.0)
        assertEquals(distance, Geo.plausibleDistanceMeters(45.0, 5.0, 0L, 45.001, 5.0, 7_000L), 0.001)
    }

    @Test
    fun `a decimated pair reading just over the speed cap is still trusted when under the teleport bound`() {
        // Real E2E case: two consecutive STORED points ~220.9m apart (an intermediate raw fix was
        // silently dropped -- provider throttling or the min-displacement gate -- so the stored pair
        // spans more real distance than one fix interval) but only 3s apart in ts, since a fix's
        // timestamp reflects when it was captured/delivered, not how many prior fixes were skipped.
        // ~220.9m / 3s =~ 73.6 m/s, just over the 70 m/s cap -- yet 220.9m is nowhere near
        // TELEPORT_DISTANCE_METERS_WITHOUT_DT (300m), so this must not be zeroed: a decimation artifact,
        // not corrupted data.
        val lat1 = 45.112
        val lat2 = 45.1139846
        val distance = Geo.haversineMeters(lat1, 5.0, lat2, 5.0)
        assertTrue("fixture speed should exceed the cap", distance / 3.0 > Geo.MAX_PLAUSIBLE_SPEED_MPS)
        assertEquals(distance, Geo.plausibleDistanceMeters(lat1, 5.0, 0L, lat2, 5.0, 3_000L), 0.001)
    }

    @Test
    fun `a genuinely corrupted pair beyond the teleport bound is still zeroed even with a short dt`() {
        // ~1400km bug fixture: absurd distance, short dt -- must stay zero, the teleport backstop
        // (300m) is nowhere near covering this, so the fix above must not weaken this protection.
        assertEquals(0.0, Geo.plausibleDistanceMeters(45.0, 5.0, 0L, 45.0, 16.0, 10_000L), 0.001)
    }

    @Test
    fun `a too-fast pair right at the teleport bound is zeroed, just under it is trusted`() {
        // Both pairs are "too fast" for the same tiny cap (1 m/s over 1s); only the absolute distance
        // against TELEPORT_DISTANCE_METERS_WITHOUT_DT (300m) then decides which one survives.
        val overBound = Geo.plausibleDistanceMeters(45.0, 5.0, 0L, 45.002704, 5.0, 1_000L, maxSpeedMps = 1.0)
        assertEquals(0.0, overBound, 0.001)
        val underBound = Geo.plausibleDistanceMeters(45.0, 5.0, 0L, 45.002686, 5.0, 1_000L, maxSpeedMps = 1.0)
        assertTrue("expected the under-bound pair to be trusted", underBound > 0.0)
    }

    @Test
    fun `no usable dt still trusts ordinary jitter and drops a same-instant multi-hundred-metre jump`() {
        // Equal timestamps: speed is undefined, only the TELEPORT_DISTANCE_METERS_WITHOUT_DT bound
        // decides -- pre-existing behavior, unaffected by extending the bound to the positive-dt case.
        val jitter = Geo.plausibleDistanceMeters(45.0, 5.0, 5_000L, 45.00001, 5.0, 5_000L)
        assertTrue(jitter in 0.0..Geo.TELEPORT_DISTANCE_METERS_WITHOUT_DT)
        assertEquals(0.0, Geo.plausibleDistanceMeters(45.0, 5.0, 5_000L, 45.0, 16.0, 5_000L), 0.001)
    }
}
