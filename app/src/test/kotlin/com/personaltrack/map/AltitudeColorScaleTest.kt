package com.personaltrack.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** Exercises the pure altitude-to-color ramp behind the terrain3d altitude coloring. */
class AltitudeColorScaleTest {
    @Test
    fun `an empty list yields null`() {
        assertNull(AltitudeColorScale.bounds(emptyList()))
    }

    @Test
    fun `a single value yields null`() {
        assertNull(AltitudeColorScale.bounds(listOf(100.0)))
    }

    @Test
    fun `a span under the minimum yields null`() {
        assertNull(AltitudeColorScale.bounds(listOf(100.0, 105.0)))
    }

    @Test
    fun `a span exactly at the minimum is non-null`() {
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

        assertNotNull(bounds)
        assertEquals(20.0, bounds!!.minM, 0.0001)
        assertEquals(500.0, bounds.maxM, 0.0001)
    }

    @Test
    fun `bounds are rounded outward, floor for the min and ceil for the max`() {
        val bounds = AltitudeColorScale.bounds(listOf(102.0, 493.0))

        assertNotNull(bounds)
        assertEquals(100.0, bounds!!.minM, 0.0001)
        assertEquals(500.0, bounds.maxM, 0.0001)
    }
}
