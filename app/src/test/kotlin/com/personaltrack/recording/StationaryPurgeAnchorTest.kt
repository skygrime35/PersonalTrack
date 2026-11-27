package com.personaltrack.recording

import com.personaltrack.data.db.TrackPointEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

class StationaryPurgeAnchorTest {
    private val metersPerLonDegree = 78_710.0

    private fun point(
        eastMeters: Double,
        second: Int,
        speed: Float?,
        segment: Int = 0,
        random: Random? = null,
    ) = TrackPointEntity(
        tripId = 1L,
        ts = second * 1_000L,
        lat = 45.0 + (random?.nextGaussian() ?: 0.0) * 3.0 / 111_195.0,
        lon = 5.0 + (eastMeters + (random?.nextGaussian() ?: 0.0) * 3.0) / metersPerLonDegree,
        accuracyMeters = 5f,
        speedMps = speed,
        speedAccuracyMps = speed?.let { 0.3f },
        segment = segment,
    )

    @Test
    fun `an anchor before the current segment keeps the whole segment`() {
        val points = listOf(point(0.0, 0, 0.1f), point(50.0, 100, 1.0f, segment = 1), point(51.0, 101, 0.1f, segment = 1))
        assertEquals(101_000L, StationaryPurgeAnchor.computeSafeAfterTs(points, 10_000L))
    }

    @Test
    fun `with nothing moving after the anchor, the anchor is the boundary`() {
        val random = Random(1L)
        val points = (0..150).map { point(0.0, it, 0.05f, random = random) }
        assertEquals(20_000L, StationaryPurgeAnchor.computeSafeAfterTs(points, 20_000L))
    }

    @Test
    fun `the walk between the anchor and the stop is kept, only the stationary run after it goes`() {
        val random = Random(2L)
        // Anchor at 10 s; the walker keeps walking until 30 s, then stands still until 160 s.
        val walk = (0..30).map { point(1.3 * it, it, 1.3f, random = random) }
        val still = (31..160).map { point(1.3 * 30, it, 0.05f, random = random) }
        val boundary = StationaryPurgeAnchor.computeSafeAfterTs(walk + still, 10_000L)
        assertEquals(30_000.0, boundary.toDouble(), 3_000.0)
    }

    @Test
    fun `a movement burst without Doppler is kept`() {
        val random = Random(3L)
        val still = (0..60).map { point(0.0, it, 0.05f, random = random) }
        val burst = (61..90).map { point(1.3 * (it - 60), it, null, random = random) }
        val stillAgain = (91..200).map { point(1.3 * 30, it, null, random = random) }
        // Without Doppler there is no zero-velocity update to pin the stop after it, so more of that
        // jitter may be kept: what matters is that none of the burst is deleted.
        val boundary = StationaryPurgeAnchor.computeSafeAfterTs(still + burst + stillAgain, 0L)
        assertTrue("boundary $boundary", boundary >= 90_000L)
    }

    /** A fix [east]/[north] metres from the origin at [second], with its own accuracy and Doppler. */
    private fun fix(
        second: Int,
        east: Double,
        north: Double,
        accuracy: Float,
        speed: Float?,
        speedAccuracy: Float?,
    ) = TrackPointEntity(
        tripId = 1L,
        ts = second * 1_000L,
        lat = 45.0 + north / 111_195.0,
        lon = 5.0 + east / metersPerLonDegree,
        accuracyMeters = accuracy,
        speedMps = speed,
        speedAccuracyMps = speedAccuracy,
    )

    /** The field trip's indoor start (2026-10-21), at 3 s: a first fix without speed, then positions jumping
     *  15-20 m under exact-zero Doppler readings with a 0.1-rounded speed accuracy. */
    private fun indoorStart(): List<TrackPointEntity> {
        val offsets =
            listOf(13.0 to -10.0, 3.0 to -2.0, 9.0 to 5.0, 8.0 to 6.0, -5.0 to 17.0, -7.0 to 19.0, -9.0 to 21.0, -9.0 to 21.0, 4.0 to 13.0)
        return listOf(fix(0, 0.0, 0.0, 23f, null, null)) +
            offsets.mapIndexed { i, (east, north) -> fix(3 * (i + 1), east, north, 3.1f, 0f, 2.4f) } +
            (10..40).map { fix(3 * it, 3.0, 11.0, 3f, 0.07f, 0.5f) }
    }

    @Test
    fun `a segment that never left its first point is purged back to it`() {
        assertEquals(0L, StationaryPurgeAnchor.computeSafeAfterTs(indoorStart(), 0L))
    }

    @Test
    fun `an uncertain reading over the resume speed does not save the jitter`() {
        val points = indoorStart().toMutableList()
        points[5] = points[5].copy(speedMps = 1.5f, speedAccuracyMps = 2.5f)
        assertEquals(0L, StationaryPurgeAnchor.computeSafeAfterTs(points, 0L))
    }

    @Test
    fun `a confident reading over the resume speed falls back to the smoothed motion`() {
        // A walker setting off from the segment's first point, 22 m north at 1.2 m/s within the band, then standing.
        val walk = (0..6).map { fix(3 * it, 0.0, 3.6 * it, 4f, if (it == 0) 0.05f else 1.2f, 0.3f) }
        val still = (7..50).map { fix(3 * it, 0.0, 22.0, 4f, 0.05f, 0.3f) }
        val boundary = StationaryPurgeAnchor.computeSafeAfterTs(walk + still, 0L)
        assertTrue("boundary $boundary", boundary >= 15_000L)
    }

    @Test
    fun `a point past the drift band falls back to the smoothed motion`() {
        // The fixes settle 40 m north, past the band, the first three there reading a slow 0.6 m/s (under the resume speed).
        val points =
            indoorStart().mapIndexed { i, point ->
                if (i < 6) point else fix(3 * i, 0.0, 40.0, 3.1f, if (i < 9) 0.6f else 0f, if (i < 9) 0.3f else 2.4f)
            }
        assertTrue(StationaryPurgeAnchor.computeSafeAfterTs(points, 0L) > 0L)
    }

    @Test
    fun `the jitter test applies only when the anchor is the segment's first point`() {
        // Same jitter, anchored on its second point: the smoothed-motion rule keeps what the line follows.
        val points = listOf(fix(0, -30.0, 0.0, 4f, 1.3f, 0.3f)) + indoorStart().drop(1)
        assertTrue(StationaryPurgeAnchor.computeSafeAfterTs(points, 3_000L) > 3_000L)
    }
}
