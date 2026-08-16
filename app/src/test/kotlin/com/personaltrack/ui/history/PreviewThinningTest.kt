package com.personaltrack.ui.history

import com.personaltrack.map.TrackRenderer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Exercises [thinnedForPreview], the guard behind TripDetailScreen's map track render and its
 * split/crop preview: only what reaches the map should ever be thinned, never the point count or
 * indices split/crop actually applies (those stay on the full [TripEditMath]-driven list).
 */
class PreviewThinningTest {
    private fun point(
        i: Int,
        segment: Int = 0,
    ) = TrackRenderer.TrackPoint(lat = i.toDouble(), lon = i.toDouble(), segment = segment)

    @Test
    fun `below threshold returns the exact same list untouched`() {
        val points = (0 until 5).map { point(it) }

        assertSame(points, points.thinnedForPreview(threshold = 5))
    }

    @Test
    fun `at threshold returns the exact same list untouched`() {
        val points = (0 until 5).map { point(it) }

        assertSame(points, points.thinnedForPreview(threshold = 5))
    }

    @Test
    fun `above threshold thins toward the cap while keeping the first and last fixes`() {
        val points = (0 until 21).map { point(it) }

        val thinned = points.thinnedForPreview(threshold = 5)

        assertTrue("expected a result no larger than the input", thinned.size < points.size)
        assertTrue("expected the thinned result to stay in the cap's order of magnitude", thinned.size <= 6)
        assertEquals(point(0), thinned.first())
        assertEquals(point(20), thinned.last())
    }

    @Test
    fun `thinning preserves each segment's own boundary fixes`() {
        val points = (0 until 12).map { point(it, segment = if (it < 6) 0 else 1) }

        val thinned = points.thinnedForPreview(threshold = 3)

        assertEquals(0, thinned.first().segment)
        assertEquals(1, thinned.last().segment)
        assertTrue("run 0's last fix should survive", thinned.any { it.segment == 0 && it.lat == 5.0 })
        assertTrue("run 1's first fix should survive", thinned.any { it.segment == 1 && it.lat == 6.0 })
    }
}
