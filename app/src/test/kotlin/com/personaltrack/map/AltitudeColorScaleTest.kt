package com.personaltrack.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Exercises the pure altitude-to-color ramp behind the ALTITUDE heatmap mode. */
class AltitudeColorScaleTest {
    @Test
    fun `an empty list yields null`() {
        assertNull(AltitudeColorScale.bounds(emptyList()))
    }

    @Test
    fun `a single value is widened around itself to the minimum span`() {
        val bounds = AltitudeColorScale.bounds(listOf(100.0))

        assertNotNull(bounds)
        assertEquals(90.0, bounds!!.minM, 0.0001)
        assertEquals(110.0, bounds.maxM, 0.0001)
    }

    @Test
    fun `a flat span under the minimum is widened symmetrically around the median`() {
        val bounds = AltitudeColorScale.bounds(listOf(100.0, 100.0, 100.0, 105.0))

        assertNotNull(bounds)
        assertEquals(90.0, bounds!!.minM, 0.0001)
        assertEquals(110.0, bounds.maxM, 0.0001)
    }

    @Test
    fun `a span exactly at the minimum is not widened`() {
        val bounds = AltitudeColorScale.bounds(listOf(100.0, 110.0))

        assertNotNull(bounds)
        assertEquals(100.0, bounds!!.minM, 0.0001)
        assertEquals(110.0, bounds.maxM, 0.0001)
    }

    @Test
    fun `an isolated low and high spike are excluded by the p5-p95 clamp`() {
        val normal = (1..25).map { it * 20.0 } // 20 .. 500
        val altitudes = listOf(-10_000.0) + normal + listOf(10_000.0)

        val bounds = AltitudeColorScale.bounds(altitudes)

        // p5-p95 clamp keeps [20, 500] (span 480 m), which lands in the 50 m step band.
        assertNotNull(bounds)
        assertEquals(0.0, bounds!!.minM, 0.0001)
        assertEquals(500.0, bounds.maxM, 0.0001)
    }

    @Test
    fun `a span of about 80 m rounds outward on a 10 m step`() {
        val bounds = AltitudeColorScale.bounds(listOf(102.0, 178.0))

        assertNotNull(bounds)
        assertEquals(100.0, bounds!!.minM, 0.0001)
        assertEquals(180.0, bounds.maxM, 0.0001)
    }

    @Test
    fun `a span just over 100 m rounds outward on a 50 m step`() {
        val bounds = AltitudeColorScale.bounds(listOf(102.0, 220.0))

        assertNotNull(bounds)
        assertEquals(100.0, bounds!!.minM, 0.0001)
        assertEquals(250.0, bounds.maxM, 0.0001)
    }

    @Test
    fun `a span of about 1500 m rounds outward on a 100 m step`() {
        val bounds = AltitudeColorScale.bounds(listOf(102.0, 1_550.0))

        assertNotNull(bounds)
        assertEquals(100.0, bounds!!.minM, 0.0001)
        assertEquals(1_600.0, bounds.maxM, 0.0001)
    }

    @Test
    fun `a span beyond 2000 m rounds outward on a 500 m step`() {
        val bounds = AltitudeColorScale.bounds(listOf(102.0, 2_600.0))

        assertNotNull(bounds)
        assertEquals(0.0, bounds!!.minM, 0.0001)
        assertEquals(3_000.0, bounds.maxM, 0.0001)
    }

    @Test
    fun `negative altitudes below sea level round outward correctly`() {
        val bounds = AltitudeColorScale.bounds(listOf(-92.0, -12.0))

        assertNotNull(bounds)
        assertEquals(-100.0, bounds!!.minM, 0.0001)
        assertEquals(-10.0, bounds.maxM, 0.0001)
    }

    @Test
    fun `stops span the full 0-1 fraction range in increasing order, from blue to red`() {
        val stops = AltitudeColorScale.STOPS

        assertEquals(0.0, stops.first().fraction, 0.0)
        assertEquals(1.0, stops.last().fraction, 0.0)
        for (i in 1 until stops.size) {
            assertTrue("stops must be strictly increasing", stops[i].fraction > stops[i - 1].fraction)
        }
        assertEquals("#3B82F6", stops.first().colorHex)
        assertEquals("#DC2626", stops.last().colorHex)
    }

    @Test
    fun `every stop color is a valid 6-digit hex string`() {
        val hexPattern = Regex("^#[0-9A-Fa-f]{6}$")

        AltitudeColorScale.STOPS.forEach { stop ->
            assertTrue("'${stop.colorHex}' is not a valid hex color", hexPattern.matches(stop.colorHex))
        }
    }
}
