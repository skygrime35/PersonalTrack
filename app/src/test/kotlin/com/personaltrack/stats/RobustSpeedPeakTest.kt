package com.personaltrack.stats

import org.junit.Assert.assertEquals
import org.junit.Test

class RobustSpeedPeakTest {
    private fun peakOf(vararg samples: Double): Double = RobustSpeedPeak().apply { samples.forEach(::accept) }.value

    @Test
    fun `no sample gives zero`() {
        assertEquals(0.0, peakOf(), 0.0)
    }

    @Test
    fun `fewer than three samples give their raw maximum`() {
        assertEquals(60.0, peakOf(5.0, 60.0), 0.0)
        assertEquals(7.0, peakOf(7.0), 0.0)
    }

    @Test
    fun `a lone spike between two steady samples is discarded by the median`() {
        assertEquals(10.0, peakOf(10.0, 60.0, 10.0), 0.0)
    }

    @Test
    fun `the peak of the sliding medians keeps a sustained peak of two samples`() {
        assertEquals(20.0, peakOf(5.0, 10.0, 20.0, 20.0, 10.0), 0.0)
    }
}
