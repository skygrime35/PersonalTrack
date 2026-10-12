package com.personaltrack.ui.map

import com.personaltrack.data.db.TrackPointEntity
import com.personaltrack.stats.smoothing.RobustTrackSmoother
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TripSmoothingCacheTest {
    private val calls = mutableListOf<Long>()

    private fun cache(maxPoints: Int = TripSmoothingCache.DEFAULT_MAX_POINTS) =
        TripSmoothingCache(maxPoints) { points: List<TrackPointEntity> ->
            calls += points.first().tripId
            RobustTrackSmoother.smooth(points)
        }

    private fun trip(
        id: Long,
        count: Int,
        startTs: Long = 0L,
    ): List<TrackPointEntity> =
        List(count) { i ->
            TrackPointEntity(
                tripId = id,
                ts = startTs + i * 1_000L,
                lat = 45.0 + i * 0.00009 + (if (i % 2 == 0) 0.00002 else -0.00002),
                lon = 5.0,
                accuracyMeters = 5f,
                speedMps = 10f,
            )
        }

    @Test
    fun `an unchanged trip is not smoothed again on the next reload`() {
        val cache = cache()
        val a = trip(1, 40)
        val b = trip(2, 40)

        val first = cache.tripwise(a + b)
        first.smoothedPoints()
        first.totals(1)
        assertEquals(listOf(1L, 2L), calls)

        val second = cache.tripwise(a + b)
        assertEquals(first.smoothedPoints(), second.smoothedPoints())
        assertEquals(first.totals(2), second.totals(2))
        assertEquals(listOf(1L, 2L), calls)
    }

    @Test
    fun `a cropped or extended trip is smoothed again and the others are not`() {
        val cache = cache()
        val a = trip(1, 40)
        val b = trip(2, 40)
        cache.tripwise(a + b)

        cache.tripwise(a.drop(5) + b)
        assertEquals(listOf(1L, 2L, 1L), calls)

        cache.tripwise(a.drop(5) + trip(2, 41))
        assertEquals(listOf(1L, 2L, 1L, 2L), calls)
    }

    @Test
    fun `cached smoothing serves both toggle states and matches a direct smoothing`() {
        val cache = cache()
        val a = trip(1, 40)
        val smoothed = cache.tripwise(a).smoothedPoints()
        val again = cache.tripwise(a).smoothedPoints()

        assertEquals(1, calls.size)
        assertEquals(RobustTrackSmoother.smooth(a).applyTo(a), smoothed)
        assertEquals(smoothed, again)
        assertTrue(smoothed != a)
    }

    @Test
    fun `memory is bounded and the least recently used trip is evicted`() {
        val cache = cache(maxPoints = 100)
        val a = trip(1, 40)
        val b = trip(2, 40)
        val c = trip(3, 40)
        cache.tripwise(a)
        cache.tripwise(b)
        cache.tripwise(a)
        cache.tripwise(c)
        assertTrue(cache.cachedPointCount() <= 100)

        calls.clear()
        cache.tripwise(a)
        assertTrue("most recent trip a must still be cached", calls.isEmpty())
        cache.tripwise(b)
        assertEquals(listOf(2L), calls)
    }

    @Test
    fun `a trip larger than the budget is never cached`() {
        val cache = cache(maxPoints = 30)
        val a = trip(1, 40)
        cache.tripwise(a)
        cache.tripwise(a)
        assertEquals(listOf(1L, 1L), calls)
        assertEquals(0, cache.cachedPointCount())
    }

    @Test
    fun `an empty list yields empty results`() {
        val view = cache().tripwise(emptyList())
        assertTrue(view.smoothedPoints().isEmpty())
        assertEquals(0.0, view.totals(9).distanceMeters, 0.0)
    }
}
