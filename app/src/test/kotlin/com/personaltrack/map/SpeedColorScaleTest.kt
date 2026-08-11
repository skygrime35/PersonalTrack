package com.personaltrack.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Exercises the adaptive legend/ramp bounds (must stay the single source of truth shared between
 * [SpeedTrackRenderer]'s MapLibre paint expression and the on-screen legend) and the color stops
 * used to build both.
 */
class SpeedColorScaleTest {
    @Test
    fun `bounds always start at zero`() {
        val bounds = SpeedColorScale.bounds(listOf(5.0, 10.0, 15.0))

        assertEquals(0.0, bounds.minMps, 0.0)
    }

    @Test
    fun `an empty speed list falls back to the minimum span`() {
        val bounds = SpeedColorScale.bounds(emptyList())

        assertEquals(SpeedColorScale.MIN_SPAN_KMH / 3.6, bounds.maxMps, 0.0001)
    }

    @Test
    fun `the upper bound tracks the 95th percentile, not the single fastest outlier`() {
        // 100 samples at ~18 km/h (5 m/s), one wild GPS spike at ~180 km/h (50 m/s): a max-based
        // scale would be dominated by the spike, flattening every real speed into one color.
        val normalSpeeds = List(99) { 5.0 }
        val speeds = normalSpeeds + 50.0

        val bounds = SpeedColorScale.bounds(speeds)

        // p95 of this distribution is still ~5 m/s (18 km/h) -> rounds up to a clean 20 km/h.
        assertEquals(20.0 / 3.6, bounds.maxMps, 0.0001)
    }

    @Test
    fun `the upper bound rounds up to a clean km-h multiple`() {
        // 37 km/h (~10.28 m/s) should never appear verbatim on the legend.
        val bounds = SpeedColorScale.bounds(List(20) { 10.28 })

        val maxKmh = bounds.maxMps * 3.6
        assertEquals(40.0, maxKmh, 0.01)
    }

    @Test
    fun `a low p95 still respects the minimum span floor`() {
        // p95 ~ 2 m/s (7.2 km/h): without a floor this would round to a 10 km/h span already, but
        // a lower value (e.g. 5 km/h step at very low speeds) must still be lifted to MIN_SPAN_KMH.
        val bounds = SpeedColorScale.bounds(List(20) { 1.0 })

        val maxKmh = bounds.maxMps * 3.6
        assertTrue("expected at least the minimum span, got $maxKmh km/h", maxKmh >= SpeedColorScale.MIN_SPAN_KMH)
    }

    @Test
    fun `a higher p95 rounds to a coarser clean multiple`() {
        // ~83 km/h p95 -> falls in the 20 km/h step band -> rounds up to 100.
        val bounds = SpeedColorScale.bounds(List(20) { 83.0 / 3.6 })

        val maxKmh = bounds.maxMps * 3.6
        assertEquals(100.0, maxKmh, 0.01)
    }

    @Test
    fun `stops span the full 0-1 fraction range in increasing order, from green to red`() {
        val stops = SpeedColorScale.STOPS

        assertEquals(0.0, stops.first().fraction, 0.0)
        assertEquals(1.0, stops.last().fraction, 0.0)
        for (i in 1 until stops.size) {
            assertTrue("stops must be strictly increasing", stops[i].fraction > stops[i - 1].fraction)
        }
        assertEquals("#22C55E", stops.first().colorHex)
        assertEquals("#DC2626", stops.last().colorHex)
    }

    @Test
    fun `every stop color is a valid 6-digit hex string`() {
        val hexPattern = Regex("^#[0-9A-Fa-f]{6}$")

        SpeedColorScale.STOPS.forEach { stop ->
            assertTrue("'${stop.colorHex}' is not a valid hex color", hexPattern.matches(stop.colorHex))
        }
    }
}
