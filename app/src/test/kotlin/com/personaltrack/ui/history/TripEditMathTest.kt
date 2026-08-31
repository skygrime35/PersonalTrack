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

    @Test
    fun `keptAndRemoved splits a middle window into the window itself and everything outside it`() {
        val items = listOf(10, 11, 12, 13, 14)

        val (kept, removed) = TripEditMath.keptAndRemoved(items, startIndex = 1, endIndex = 3)

        assertEquals(listOf(11, 12, 13), kept)
        assertEquals(listOf(10, 14), removed)
    }

    @Test
    fun `keptAndRemoved keeps everything when the window spans the whole list`() {
        val items = listOf(1, 2, 3)

        val (kept, removed) = TripEditMath.keptAndRemoved(items, startIndex = 0, endIndex = 2)

        assertEquals(items, kept)
        assertEquals(emptyList<Int>(), removed)
    }

    @Test
    fun `keptAndRemoved clamps an end index past the list bounds`() {
        val items = listOf(1, 2, 3)

        val (kept, removed) = TripEditMath.keptAndRemoved(items, startIndex = 1, endIndex = 99)

        assertEquals(listOf(2, 3), kept)
        assertEquals(listOf(1), removed)
    }

    @Test
    fun `keptAndRemoved on an empty list returns two empty lists`() {
        val (kept, removed) = TripEditMath.keptAndRemoved(emptyList<Int>(), startIndex = 0, endIndex = 0)

        assertEquals(emptyList<Int>(), kept)
        assertEquals(emptyList<Int>(), removed)
    }
}
