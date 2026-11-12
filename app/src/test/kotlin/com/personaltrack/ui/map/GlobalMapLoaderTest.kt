package com.personaltrack.ui.map

import com.personaltrack.data.db.TrackPointEntity
import com.personaltrack.data.db.TripSpan
import com.personaltrack.map.RenderedLine
import com.personaltrack.map.SegmentThinning
import com.personaltrack.map.toTrackPoint
import com.personaltrack.stats.HudAggregationCalculator
import com.personaltrack.stats.smoothing.TripwiseSmoothing
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/**
 * [GlobalMapLoader]: the streamed global map shows what the whole-history load did, and what it keeps grows with a small
 * constant per stored point, bounded by its cache, however many long 1 Hz trips there are. Sizes are asserted on the
 * structures (vertex and point counts, packed bytes), never on the JVM heap, so the test holds under any load.
 */
class GlobalMapLoaderTest {
    private val world = GeoBox(-90.0, -180.0, 90.0, 180.0)

    @Test
    fun `the streamed model equals the whole-history load on HUD, 2 m lines and HALO points`() =
        runBlocking {
            val trips = (1L..3L).map { syntheticTrip(it, 9_000) }
            val loader = GlobalMapLoader(pointsOf = { span -> syntheticTrip(span.tripId, 9_000) }, present = { it })
            val model = loader.load(spansOf(trips), smoothed = true)

            val all = trips.flatten()
            val smoothing = TripwiseSmoothing(all)
            val drawn = smoothing.smoothedPoints()
            val hud = HudAggregationCalculator.aggregate(all) { smoothing.totals(it.first().tripId) }
            assertEquals(hud, model.hudSummary)
            val byTrip = drawn.groupBy({ it.tripId }, { it.toTrackPoint() })
            val lines = RenderedLine.ofTrips(byTrip, RenderedLine.OVERVIEW_TOLERANCE_METERS, 200_000)
            assertEquals(lines, loader.show(model, MapViewport(LevelOfDetail.MID_MIN_ZOOM, world), previous = null).tracksByTrip)
            val stride = GlobalMapLoader.heatmapStride(all.size.toLong())
            assertTrue(stride > 1)
            for ((tripId, points) in drawn.groupBy { it.tripId }) {
                val expected = SegmentThinning.thin(points, stride) { it.segment }
                val actual = model.heatmapByTrip.getValue(tripId)
                assertEquals(expected.size, actual.size)
                expected.zip(actual).forEach { (e, a) ->
                    assertEquals(e.lat, a.lat, 1e-7)
                    assertEquals(e.lon, a.lon, 1e-7)
                    assertEquals(e.segment, a.segment)
                }
            }
        }

    @Test
    fun `twenty trips of 60k points stay within a small constant per point and the cache budget`() =
        runBlocking {
            val trips = 20
            val perTrip = 60_000
            val spans = (1L..trips).map { TripSpan(it, perTrip, it * TRIP_TS_STEP, it * TRIP_TS_STEP + perTrip * 1_000L) }
            val budget = 8L * 1024 * 1024
            val cache = TripLevelsCache(budget)
            val loader = GlobalMapLoader(pointsOf = { span -> syntheticTrip(span.tripId, perTrip) }, present = { it }, cache = cache)

            val model = loader.load(spans, smoothed = true)

            val points = trips.toLong() * perTrip
            assertEquals(trips, model.trips.size)
            assertTrue(cache.cachedBytes() <= budget)
            val overviewBytes = model.trips.sumOf { it.bytes }
            assertTrue("overviews: $overviewBytes bytes", overviewBytes < points * 2)
            val heatmapPoints = model.heatmapByTrip.values.sumOf { it.size }
            assertTrue("HALO points: $heatmapPoints", heatmapPoints <= HEATMAP_POINT_THRESHOLD + trips * 2 * SEGMENTS_PER_TRIP)
            val zoomedOut = loader.show(model, MapViewport(8.0, world), previous = null)
            val coarseVertices = zoomedOut.tracksByTrip.values.sumOf { it.size }
            assertTrue("coarse vertices: $coarseVertices", coarseVertices < points / 20)
            // Kept between reloads: overviews, HALO points, coarse lines as points (about 100 bytes a vertex), the cache.
            val retained = overviewBytes + heatmapPoints * 48L + coarseVertices * 100L + cache.cachedBytes()
            assertTrue("retained $retained bytes for $points points", retained < 20L * 1024 * 1024)

            val street = loader.show(model, MapViewport(16.0, world), previous = zoomedOut)
            val shown = street.tracksByTrip.values.sumOf { it.size }
            assertTrue("shown at zoom 16: $shown", shown <= LevelOfDetail.SHOWN_DETAIL_BUDGET + coarseVertices)
            assertTrue(cache.cachedBytes() <= budget)
        }

    @Test
    fun `a camera move that changes no level of detail returns the same lines`() =
        runBlocking {
            val loader = GlobalMapLoader(pointsOf = { span -> syntheticTrip(span.tripId, 2_000) }, present = { it })
            val model = loader.load(spansOf((1L..2L).map { syntheticTrip(it, 2_000) }), smoothed = true)
            val first = loader.show(model, MapViewport(9.0, world), previous = null)

            assertSame(first, loader.show(model, MapViewport(10.0, world), first))
            val street = loader.show(model, MapViewport(16.0, world), first)
            assertTrue(street !== first)
            assertTrue(street.plan.values.all { it == LevelOfDetail.Band.FINE })
            assertSame(street.tracksByTrip.getValue(1L), loader.show(model, MapViewport(17.0, world), street).tracksByTrip.getValue(1L))
        }

    @Test
    fun `a trip out of view keeps its coarse line at street zoom`() =
        runBlocking {
            val loader = GlobalMapLoader(pointsOf = { span -> syntheticTrip(span.tripId, 2_000) }, present = { it })
            val model = loader.load(spansOf(listOf(1L, 20L).map { syntheticTrip(it, 2_000) }), smoothed = true)
            val nearTripOne = model.trips.first { it.span.tripId == 1L }.bounds!!

            val shown = loader.show(model, MapViewport(16.0, nearTripOne), previous = null)

            assertEquals(LevelOfDetail.Band.FINE, shown.plan.getValue(1L))
            assertEquals(LevelOfDetail.Band.COARSE, shown.plan.getValue(20L))
            assertSame(model.trips.first { it.span.tripId == 20L }.coarsePoints, shown.tracksByTrip.getValue(20L))
        }

    private fun spansOf(trips: List<List<TrackPointEntity>>): List<TripSpan> =
        trips.map { TripSpan(it.first().tripId, it.size, it.first().ts, it.last().ts) }

    private companion object {
        const val TRIP_TS_STEP = 100_000_000_000L
        const val SEGMENTS_PER_TRIP = 3
        const val METERS_PER_DEG = 111_320.0

        /**
         * A 1 Hz drive of [count] fixes, 10 m apart, with 3 m of noise and [SEGMENTS_PER_TRIP] segments: straight, then
         * winding (a fifth of the time, bends of every radius), deterministic per [tripId], each trip 0.05 deg further north.
         */
        fun syntheticTrip(
            tripId: Long,
            count: Int,
        ): List<TrackPointEntity> {
            val random = Random(tripId)
            var lat = 45.0 + tripId * 0.05
            var lon = 5.0
            var heading = 0.0
            return List(count) { i ->
                if ((i / 600) % 5 == 0) heading += sin(i / 60.0) * 0.04
                lat += cos(heading) * 10.0 / METERS_PER_DEG
                lon += sin(heading) * 10.0 / (METERS_PER_DEG * cos(lat * PI / 180))
                TrackPointEntity(
                    tripId = tripId,
                    ts = tripId * TRIP_TS_STEP + i * 1_000L,
                    lat = lat + random.nextDouble(-3.0, 3.0) / METERS_PER_DEG,
                    lon = lon + random.nextDouble(-3.0, 3.0) / METERS_PER_DEG,
                    altitude = 500.0 + 50 * sin(i / 900.0),
                    accuracyMeters = 4f,
                    speedMps = 10f,
                    segment = i * SEGMENTS_PER_TRIP / count,
                )
            }
        }
    }
}
