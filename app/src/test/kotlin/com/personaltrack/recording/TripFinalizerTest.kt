package com.personaltrack.recording

import com.personaltrack.core.Geo
import com.personaltrack.data.db.TrackPointEntity
import org.junit.Assert.assertEquals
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
}
