package com.personaltrack.recording

import com.personaltrack.core.Geo
import com.personaltrack.data.db.TrackPointEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TripFinalizerTest {
    @Test
    fun `no points falls back to startTs and zero distance`() {
        val result = TripFinalizer.finalize(startTs = 1_000L, points = emptyList())
        assertEquals(1_000L, result.endTs)
        assertEquals(0.0, result.distanceMeters, 0.0)
        assertEquals(0L, result.movingTimeMillis)
    }

    @Test
    fun `endTs is the timestamp of the last stored point`() {
        val points =
            listOf(
                TrackPointEntity(tripId = 1L, ts = 1_000L, lat = 45.0, lon = 5.0, segment = 0),
                TrackPointEntity(tripId = 1L, ts = 8_000L, lat = 45.0001, lon = 5.0001, segment = 0),
            )
        val result = TripFinalizer.finalize(startTs = 1_000L, points = points)
        assertEquals(8_000L, result.endTs)
    }

    @Test
    fun `distance sums every consecutive pair within the same segment`() {
        val points =
            listOf(
                TrackPointEntity(tripId = 1L, ts = 0L, lat = 45.0, lon = 5.0, segment = 0),
                TrackPointEntity(tripId = 1L, ts = 7_000L, lat = 45.0001, lon = 5.0001, segment = 0),
                TrackPointEntity(tripId = 1L, ts = 14_000L, lat = 45.0002, lon = 5.0002, segment = 0),
            )
        val result = TripFinalizer.finalize(startTs = 0L, points = points)
        val expected = Geo.pathLengthMeters(points.map { it.lat to it.lon })
        assertEquals(expected, result.distanceMeters, 0.001)
    }

    @Test
    fun `two segments do not count the gap distance`() {
        val points =
            listOf(
                TrackPointEntity(tripId = 1L, ts = 0L, lat = 45.0, lon = 5.0, segment = 0),
                TrackPointEntity(tripId = 1L, ts = 7_000L, lat = 45.0001, lon = 5.0001, segment = 0),
                // Large jump into a new segment — e.g. a resumed trip's old-session-to-new-session gap:
                // this jump itself must never be counted as travelled distance.
                TrackPointEntity(tripId = 1L, ts = 400_000L, lat = 46.0, lon = 6.0, segment = 1),
                TrackPointEntity(tripId = 1L, ts = 407_000L, lat = 46.0001, lon = 6.0001, segment = 1),
            )
        val result = TripFinalizer.finalize(startTs = 0L, points = points)
        val expected =
            Geo.haversineMeters(45.0, 5.0, 45.0001, 5.0001) + Geo.haversineMeters(46.0, 6.0, 46.0001, 6.0001)
        assertEquals(expected, result.distanceMeters, 0.001)
    }

    @Test
    fun `a teleported intra-segment pair is excluded, healthy pairs around it still count`() {
        val points =
            listOf(
                TrackPointEntity(tripId = 1L, ts = 0L, lat = 45.0, lon = 5.0, segment = 0),
                // ~1000 km away in 10 s: implied speed is absurdly above the plausibility cap — e.g. a
                // corrupted fix. Must contribute zero distance, not the raw haversine.
                TrackPointEntity(tripId = 1L, ts = 10_000L, lat = 45.0, lon = 16.0, segment = 0),
                // Healthy pair right after the corrupted one: still counts normally.
                TrackPointEntity(tripId = 1L, ts = 20_000L, lat = 45.0001, lon = 16.0001, segment = 0),
            )
        val result = TripFinalizer.finalize(startTs = 0L, points = points)
        val expected = Geo.haversineMeters(45.0, 16.0, 45.0001, 16.0001)
        assertEquals(expected, result.distanceMeters, 0.001)
    }

    @Test
    fun `a decimated same-segment pair a few hundred metres apart is not zeroed by the speed cap`() {
        // Reproduces the real E2E data-loss bug: zone A (segment 0, 3 stored points out of 6 raw fixes,
        // decimated by the anchored minimum-displacement gate / provider throttling but each pair still
        // well under the speed cap) followed by zone B (segment 1) where exactly the same kind of
        // decimation left only 2 stored points ~220.9m apart but only 3s apart in ts (an intermediate
        // fix was dropped between them, stretching distance without stretching Δt) -- ~73.6 m/s, just
        // over the 70 m/s cap. Before the Geo.plausibleDistanceMeters fix, this pair contributed zero,
        // so the finalized total matched zone A alone; the fix must recover the missing zone-B distance.
        val zoneA =
            listOf(
                TrackPointEntity(tripId = 1L, ts = 0L, lat = 45.100, lon = 5.0, segment = 0),
                TrackPointEntity(tripId = 1L, ts = 6_000L, lat = 45.102, lon = 5.0, segment = 0),
                TrackPointEntity(tripId = 1L, ts = 12_000L, lat = 45.105, lon = 5.0, segment = 0),
            )
        val zoneB =
            listOf(
                TrackPointEntity(tripId = 1L, ts = 93_000L, lat = 45.112, lon = 5.0, segment = 1),
                TrackPointEntity(tripId = 1L, ts = 96_000L, lat = 45.1139846, lon = 5.0, segment = 1),
            )
        val points = zoneA + zoneB
        val zoneAIntra = Geo.pathLengthMeters(zoneA.map { it.lat to it.lon })
        val zoneBIntra = Geo.haversineMeters(zoneB[0].lat, zoneB[0].lon, zoneB[1].lat, zoneB[1].lon)
        // Sanity: this pair really is over the raw speed cap, so the fixture actually exercises the
        // fix -- a regression that makes it pass the cap outright would prove nothing.
        assertTrue(
            "fixture speed should exceed the cap",
            zoneBIntra / ((zoneB[1].ts - zoneB[0].ts) / 1000.0) > Geo.MAX_PLAUSIBLE_SPEED_MPS,
        )

        val result = TripFinalizer.finalize(startTs = 0L, points = points)

        assertEquals(zoneAIntra + zoneBIntra, result.distanceMeters, 0.001)
    }

    @Test
    fun `moving time excludes the delta across a segment boundary`() {
        val points =
            listOf(
                TrackPointEntity(tripId = 1L, ts = 0L, lat = 45.0, lon = 5.0, segment = 0),
                TrackPointEntity(tripId = 1L, ts = 7_000L, lat = 45.0001, lon = 5.0001, segment = 0),
                // Large gap -> new segment: the 393s gap must not be counted as moving time.
                TrackPointEntity(tripId = 1L, ts = 400_000L, lat = 45.0002, lon = 5.0002, segment = 1),
                TrackPointEntity(tripId = 1L, ts = 407_000L, lat = 45.0003, lon = 5.0003, segment = 1),
            )
        val result = TripFinalizer.finalize(startTs = 0L, points = points)
        assertEquals(14_000L, result.movingTimeMillis)
    }

    @Test
    fun `an intra-segment gap over 60s is excluded from moving time, same as TripMetrics`() {
        val points =
            listOf(
                TrackPointEntity(tripId = 1L, ts = 0L, lat = 45.0, lon = 5.0, segment = 0),
                // Same segment (no split), but a 70s gap: must not count as moving time — matches the
                // MAX_MOVING_GAP_MILLIS gate TripMetrics.recompute already applies, so a resumed trip's
                // finalize() and a later recompute() agree.
                TrackPointEntity(tripId = 1L, ts = 70_000L, lat = 45.0001, lon = 5.0001, segment = 0),
            )
        val result = TripFinalizer.finalize(startTs = 0L, points = points)
        assertEquals(0L, result.movingTimeMillis)
        // Distance itself is still counted — only moving time is gap-gated (same asymmetry as TripMetrics).
        assertEquals(Geo.haversineMeters(45.0, 5.0, 45.0001, 5.0001), result.distanceMeters, 0.001)
    }

    @Test
    fun `an intra-segment gap of exactly 60s still counts as moving time`() {
        val points =
            listOf(
                TrackPointEntity(tripId = 1L, ts = 0L, lat = 45.0, lon = 5.0, segment = 0),
                TrackPointEntity(tripId = 1L, ts = 60_000L, lat = 45.0001, lon = 5.0001, segment = 0),
            )
        val result = TripFinalizer.finalize(startTs = 0L, points = points)
        assertEquals(60_000L, result.movingTimeMillis)
    }
}
