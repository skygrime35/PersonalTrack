package com.personaltrack.ui.history

import org.junit.Assert.assertEquals
import org.junit.Test

class TripEditMathTest {
    @Test
    fun `indexForFraction maps the full 0-1 range across the point count`() {
        assertEquals(0, TripEditMath.indexForFraction(5, 0f))
        assertEquals(2, TripEditMath.indexForFraction(5, 0.5f))
        assertEquals(4, TripEditMath.indexForFraction(5, 1f))
    }

    @Test
    fun `indexForFraction clamps out-of-range fractions and empty lists`() {
        assertEquals(0, TripEditMath.indexForFraction(5, -1f))
        assertEquals(4, TripEditMath.indexForFraction(5, 2f))
        assertEquals(0, TripEditMath.indexForFraction(0, 0.5f))
    }

    @Test
    fun `fractionForIndex is the inverse of indexForFraction at exact indices`() {
        assertEquals(0f, TripEditMath.fractionForIndex(5, 0), 0.0001f)
        assertEquals(0.5f, TripEditMath.fractionForIndex(5, 2), 0.0001f)
        assertEquals(1f, TripEditMath.fractionForIndex(5, 4), 0.0001f)
        assertEquals(0f, TripEditMath.fractionForIndex(1, 0), 0.0001f)
    }

    @Test
    fun `clampSplitIndex never leaves either side empty`() {
        assertEquals(1, TripEditMath.clampSplitIndex(0, 4))
        assertEquals(3, TripEditMath.clampSplitIndex(10, 4))
        assertEquals(2, TripEditMath.clampSplitIndex(2, 4))
        assertEquals(0, TripEditMath.clampSplitIndex(5, 1))
    }

    @Test
    fun `clampCropStart keeps at least minGap points before the end handle`() {
        assertEquals(3, TripEditMath.clampCropStart(startIndex = 5, endIndex = 4))
        assertEquals(2, TripEditMath.clampCropStart(startIndex = 2, endIndex = 4))
        assertEquals(0, TripEditMath.clampCropStart(startIndex = -3, endIndex = 4))
    }

    @Test
    fun `clampCropEnd keeps at least minGap points after the start handle`() {
        assertEquals(3, TripEditMath.clampCropEnd(endIndex = 1, startIndex = 2, pointCount = 5))
        assertEquals(4, TripEditMath.clampCropEnd(endIndex = 4, startIndex = 2, pointCount = 5))
        assertEquals(4, TripEditMath.clampCropEnd(endIndex = 99, startIndex = 2, pointCount = 5))
    }
}
