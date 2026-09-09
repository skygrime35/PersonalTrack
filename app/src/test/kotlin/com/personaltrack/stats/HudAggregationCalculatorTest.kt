package com.personaltrack.stats

import com.personaltrack.core.HudMetric
import com.personaltrack.core.UnitSystem
import com.personaltrack.data.db.TrackPointEntity
import com.personaltrack.data.db.TripEntity
import com.personaltrack.data.trips.TripMetrics
import com.personaltrack.stats.elevation.ElevationSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class HudAggregationCalculatorTest {
    private fun point(
        tripId: Long,
        ts: Long,
        lat: Double,
        lon: Double,
        altitude: Double? = null,
        speedMps: Float? = null,
    ): TrackPointEntity = TrackPointEntity(tripId = tripId, ts = ts, lat = lat, lon = lon, altitude = altitude, speedMps = speedMps)

    /** Same recompute [HudAggregationCalculator.aggregate] itself uses internally, for building an
     *  "expected" summary from raw points without duplicating its logic. */
    private fun expectedSummary(points: List<TrackPointEntity>): TripSummary {
        val recomputed = TripMetrics.recompute(TripEntity(startTs = points.first().ts), points)
        val elapsed = recomputed.endTs!! - recomputed.startTs
        return TripSummaryCalculator.compute(points, recomputed.distanceMeters, elapsed, recomputed.movingTimeMillis)
    }

    @Test
    fun `aggregate returns null for no points`() {
        assertNull(HudAggregationCalculator.aggregate(emptyList()))
    }

    @Test
    fun `merge returns null for no summaries`() {
        assertNull(HudAggregationCalculator.merge(emptyList()))
    }

    @Test
    fun `aggregate of a single trip matches TripSummaryCalculator over the same points`() {
        val points =
            listOf(
                point(1, 0L, 45.000, 5.000, altitude = 100.0, speedMps = 3f),
                point(1, 10_000L, 45.001, 5.000, altitude = 110.0, speedMps = 4f),
                point(1, 20_000L, 45.002, 5.000, altitude = 105.0, speedMps = 2f),
            )
        val expected = expectedSummary(points)

        val actual = HudAggregationCalculator.aggregate(points)!!

        assertEquals(expected.distanceMeters, actual.distanceMeters, 0.001)
        assertEquals(expected.elapsedMillis, actual.elapsedMillis)
        assertEquals(expected.movingMillis, actual.movingMillis)
        assertEquals(expected.avgSpeedMps, actual.avgSpeedMps, 0.0001)
        assertEquals(expected.topSpeedMps, actual.topSpeedMps, 0.0001)
        assertEquals(expected.ascentMeters, actual.ascentMeters, 0.0001)
        assertEquals(expected.descentMeters, actual.descentMeters, 0.0001)
        assertEquals(expected.altMinMeters, actual.altMinMeters)
        assertEquals(expected.altMaxMeters, actual.altMaxMeters)
        assertEquals(expected.pointCount, actual.pointCount)
    }

    @Test
    fun `aggregate of two trips sums distance moving time ascent descent and points, and maxes top speed`() {
        val tripA =
            listOf(
                point(1, 0L, 45.000, 5.000, altitude = 100.0, speedMps = 3f),
                point(1, 10_000L, 45.002, 5.000, altitude = 110.0, speedMps = 4f),
            )
        val tripB =
            listOf(
                point(2, 100_000L, 46.000, 6.000, altitude = 200.0, speedMps = 9f),
                point(2, 110_000L, 46.002, 6.000, altitude = 190.0, speedMps = 8f),
            )
        val summaryA = expectedSummary(tripA)
        val summaryB = expectedSummary(tripB)

        val actual = HudAggregationCalculator.aggregate(tripA + tripB)!!

        assertEquals(summaryA.distanceMeters + summaryB.distanceMeters, actual.distanceMeters, 0.001)
        assertEquals(summaryA.movingMillis + summaryB.movingMillis, actual.movingMillis)
        assertEquals(summaryA.elapsedMillis + summaryB.elapsedMillis, actual.elapsedMillis)
        assertEquals(maxOf(summaryA.topSpeedMps, summaryB.topSpeedMps), actual.topSpeedMps, 0.0001)
        assertEquals(summaryA.ascentMeters + summaryB.ascentMeters, actual.ascentMeters, 0.0001)
        assertEquals(summaryA.descentMeters + summaryB.descentMeters, actual.descentMeters, 0.0001)
        assertEquals(minOf(summaryA.altMinMeters!!, summaryB.altMinMeters!!), actual.altMinMeters!!, 0.0001)
        assertEquals(maxOf(summaryA.altMaxMeters!!, summaryB.altMaxMeters!!), actual.altMaxMeters!!, 0.0001)
        assertEquals(summaryA.pointCount + summaryB.pointCount, actual.pointCount)
    }

    @Test
    fun `grouping by trip avoids a fake elevation jump at the trip boundary`() {
        // Trip A ends at 500 m, trip B starts (much later, elsewhere) at 10 m: concatenating the two
        // point lists without grouping by trip first would read this as a 490 m descent that never
        // happened — no ascent/descent should cross a trip boundary.
        val tripA = listOf(point(1, 0L, 45.0, 5.0, altitude = 500.0), point(1, 1_000L, 45.001, 5.0, altitude = 500.0))
        val tripB = listOf(point(2, 100_000L, 46.0, 6.0, altitude = 10.0), point(2, 101_000L, 46.001, 6.0, altitude = 10.0))

        val actual = HudAggregationCalculator.aggregate(tripA + tripB)!!

        assertEquals(0.0, actual.ascentMeters, 0.0001)
        assertEquals(0.0, actual.descentMeters, 0.0001)
        assertEquals(10.0, actual.altMinMeters!!, 0.0001)
        assertEquals(500.0, actual.altMaxMeters!!, 0.0001)
    }

    @Test
    fun `merge recomputes average speed from summed distance and moving time, never averages per-trip averages`() {
        val fast = summaryOf(distanceMeters = 1_000.0, movingMillis = 100_000L, topSpeedMps = 12.0)
        val slow = summaryOf(distanceMeters = 60.0, movingMillis = 60_000L, topSpeedMps = 2.0)
        val naiveAverageOfAverages = (fast.avgSpeedMps + slow.avgSpeedMps) / 2.0

        val merged = HudAggregationCalculator.merge(listOf(fast, slow))!!

        val correctGlobalAverage = (fast.distanceMeters + slow.distanceMeters) / ((fast.movingMillis + slow.movingMillis) / 1000.0)
        assertEquals(correctGlobalAverage, merged.avgSpeedMps, 0.0001)
        assertTrue(kotlin.math.abs(merged.avgSpeedMps - naiveAverageOfAverages) > 0.5)
    }

    @Test
    fun `the active trip's live summary merges into the completed-trips aggregate`() {
        val completed =
            listOf(
                point(1, 0L, 45.0, 5.0, altitude = 100.0),
                point(1, 10_000L, 45.002, 5.0, altitude = 110.0),
            )
        val historicalAggregate = HudAggregationCalculator.aggregate(completed)!!
        // Stands in for GlobalMapViewModel.liveSummary, built from RecordingSnapshot's own live
        // fields rather than recomputed from points — see HudAggregationCalculator's own doc.
        val liveSummary =
            TripSummary(
                distanceMeters = 250.0,
                elapsedMillis = 30_000L,
                movingMillis = 25_000L,
                avgSpeedMps = 10.0,
                topSpeedMps = 15.0,
                altMinMeters = 90.0,
                altMaxMeters = 95.0,
                ascentMeters = 5.0,
                descentMeters = 0.0,
                pointCount = 3,
            )

        val merged = HudAggregationCalculator.merge(listOfNotNull(historicalAggregate, liveSummary))!!

        assertEquals(historicalAggregate.distanceMeters + liveSummary.distanceMeters, merged.distanceMeters, 0.001)
        assertEquals(historicalAggregate.movingMillis + liveSummary.movingMillis, merged.movingMillis)
        assertEquals(historicalAggregate.pointCount + liveSummary.pointCount, merged.pointCount)
        assertEquals(maxOf(historicalAggregate.topSpeedMps, liveSummary.topSpeedMps), merged.topSpeedMps, 0.0001)
        // Live's lower altMin (90.0) wins over the historical trip's own altitudes (100.0/110.0).
        assertEquals(90.0, merged.altMinMeters!!, 0.0001)
        assertEquals(110.0, merged.altMaxMeters!!, 0.0001)
    }

    /**
     * Every [HudMetric] formats cleanly from a merged, multi-trip aggregate — unlike a generic HUD
     * that might carry instantaneous readings (current speed/altitude, heading, GPS accuracy, a
     * clock), every metric this app's [HudMetric] enum defines is itself already a *trip-level*
     * summary quantity ([TripSummary]'s own fields), so [merge]'s sum/max/min/recompute reduction
     * covers the full set — there is nothing left to mask on GlobalMapScreen's aggregated HUD.
     */
    @Test
    fun `every HudMetric formats from a merged aggregate without an instantaneous, unaggregable leftover`() {
        val trip = listOf(point(1, 0L, 45.0, 5.0, altitude = 100.0), point(1, 10_000L, 45.002, 5.0, altitude = 110.0))
        val merged = HudAggregationCalculator.aggregate(trip)!!
        val fmt = MeasureFormatter(Locale.US, UnitSystem.METRIC)

        for (metric in HudMetric.entries) {
            assertTrue("formatting $metric must not be blank", merged.format(metric, fmt).isNotBlank())
        }
    }

    private fun summaryOf(
        distanceMeters: Double,
        movingMillis: Long,
        topSpeedMps: Double,
    ): TripSummary =
        TripSummary(
            distanceMeters = distanceMeters,
            elapsedMillis = movingMillis,
            movingMillis = movingMillis,
            avgSpeedMps = if (movingMillis <= 0) 0.0 else distanceMeters / (movingMillis / 1000.0),
            topSpeedMps = topSpeedMps,
            altMinMeters = null,
            altMaxMeters = null,
            ascentMeters = 0.0,
            descentMeters = 0.0,
            pointCount = 2,
        )

    @Test
    fun `distance and moving time come from the raw fixes while altitudes come from the presented ones`() {
        val raw =
            listOf(
                point(1, 0L, 45.000, 5.000, altitude = 150.0),
                point(1, 10_000L, 45.002, 5.000, altitude = 154.0),
                point(1, 20_000L, 45.004, 5.000, altitude = 158.0),
            )
        // Presented: half the ground covered, altitudes geoid-corrected, and DEM-sourced — so a
        // smoothing toggle that reached the distance, or a source that got lost, would show here.
        val presented =
            PresentedTrack(
                raw.mapIndexed { index, p -> p.copy(lat = 45.0 + index * 0.001, altitude = p.altitude!! - 49.0) },
                List(raw.size) { ElevationSource.DEM },
            )
        val expected = expectedSummary(raw)

        val actual = HudAggregationCalculator.aggregate(raw, presented)!!

        assertEquals(expected.distanceMeters, actual.distanceMeters, 0.001)
        assertEquals(expected.movingMillis, actual.movingMillis)
        assertEquals(expected.topSpeedMps, actual.topSpeedMps, 0.0001)
        assertEquals(101.0, actual.altMinMeters!!, 0.0001)
        assertEquals(109.0, actual.altMaxMeters!!, 0.0001)
        // 4 m steps clear the DEM threshold (2 m) but not the GNSS one (8 m) the raw path would use.
        assertEquals(8.0, actual.ascentMeters, 0.0001)
        assertEquals(0.0, expected.ascentMeters, 0.0)
    }
}
