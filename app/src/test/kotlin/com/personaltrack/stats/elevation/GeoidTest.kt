package com.personaltrack.stats.elevation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Checked against published EGM96 undulations computed by independent implementations, so a
 * regression in the grid generator, the header layout or the interpolation shows up as a real
 * geodetic error rather than a changed internal number.
 *
 * Published references used below:
 * - GeographicLib's `GeoidEval(1)` manual page example: `echo 16:46:33N 3:00:34W | GeoidEval`
 *   returns `28.7068` for the default EGM96 model.
 * - MathWorks' `egm96geoid` documentation example: `egm96geoid(27.988056, 86.925278)` returns
 *   `-28.7444` (Everest summit).
 * - NGA/NOAA publish the EGM96 global range as roughly -105 m to +85 m, and continental France in
 *   the +44 to +51 m band.
 */
class GeoidTest {
    private val geoid = GeoidTestGrid.instance

    /** Tolerance covering interpolation differences between implementations of the same model. */
    private val toleranceMeters = 1.5

    @Test
    fun `matches GeographicLib GeoidEval at its documented Timbuktu example`() {
        val lat = 16.0 + 46.0 / 60.0 + 33.0 / 3600.0
        val lon = -(3.0 + 34.0 / 3600.0)

        assertEquals(28.7068, geoid.undulationMeters(lat, lon), 0.5)
    }

    @Test
    fun `matches the MathWorks egm96geoid example at the Everest summit`() {
        assertEquals(-28.7444, geoid.undulationMeters(27.988056, 86.925278), toleranceMeters)
    }

    @Test
    fun `Paris and Grenoble sit in the published French undulation band`() {
        assertEquals(44.5, geoid.undulationMeters(48.8566, 2.3522), toleranceMeters)
        assertEquals(51.0, geoid.undulationMeters(45.1885, 5.7245), toleranceMeters)
    }

    @Test
    fun `mslFromEllipsoid subtracts the local undulation`() {
        val lat = 45.1885
        val lon = 5.7245
        val ellipsoidMeters = 265.0

        val msl = geoid.mslFromEllipsoid(ellipsoidMeters, lat, lon)

        assertEquals(ellipsoidMeters - geoid.undulationMeters(lat, lon), msl, 1e-9)
        // The whole point of the correction: an Alpine GPS reading is ~50 m too high raw.
        assertEquals(214.0, msl, 2.0)
    }

    @Test
    fun `the grid is continuous across the antimeridian and wraps out-of-range longitudes`() {
        assertEquals(geoid.undulationMeters(0.0, 180.0), geoid.undulationMeters(0.0, -180.0), 1e-9)
        assertEquals(geoid.undulationMeters(0.0, 179.99), geoid.undulationMeters(0.0, -180.0), 0.1)
        assertEquals(geoid.undulationMeters(45.0, -170.0), geoid.undulationMeters(45.0, 190.0), 1e-9)
    }

    @Test
    fun `latitudes past the poles clamp instead of throwing`() {
        assertEquals(geoid.undulationMeters(90.0, 0.0), geoid.undulationMeters(95.0, 0.0), 1e-9)
        assertEquals(geoid.undulationMeters(-90.0, 0.0), geoid.undulationMeters(-95.0, 0.0), 1e-9)
        // Published EGM96 polar undulations: about +13.6 m north, -30 m south.
        assertEquals(13.6, geoid.undulationMeters(90.0, 0.0), toleranceMeters)
        assertEquals(-29.5, geoid.undulationMeters(-90.0, 0.0), toleranceMeters)
    }

    @Test
    fun `every sampled undulation stays inside the published global range`() {
        for (lat in -90..90 step 5) {
            for (lon in -180..180 step 5) {
                val undulation = geoid.undulationMeters(lat.toDouble(), lon.toDouble())
                assertTrue("out of range at $lat, $lon: $undulation", undulation in -110.0..90.0)
            }
        }
    }

    @Test
    fun `a grid with the wrong magic is rejected`() {
        val bytes = ByteArray(64) { 0 }

        assertThrows(IllegalArgumentException::class.java) { Geoid.fromBytes(bytes) }
    }

    @Test
    fun `a grid whose payload does not match its header is rejected`() {
        val truncated =
            ByteBuffer.allocate(200).order(ByteOrder.LITTLE_ENDIAN).apply {
                put("EGMG".toByteArray(Charsets.US_ASCII))
                putInt(721)
                putInt(1441)
                repeat(5) { putDouble(0.25) }
            }

        assertThrows(IllegalArgumentException::class.java) { Geoid.fromBytes(truncated.array()) }
    }
}
