package com.personaltrack.ui.map

import com.personaltrack.data.db.TrackPointEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackDownsamplerTest {
    private fun pointsOf(
        tripId: Long,
        count: Int,
        segment: Int = 0,
    ): List<TrackPointEntity> =
        (0 until count).map { i ->
            TrackPointEntity(tripId = tripId, ts = i.toLong(), lat = i.toDouble(), lon = i.toDouble(), segment = segment)
        }

    @Test
    fun `below threshold returns points untouched`() {
        val points = pointsOf(tripId = 1, count = 50)
        assertEquals(points, TrackDownsampler.downsample(points, threshold = 100))
    }

    @Test
    fun `above threshold thins the result well below the raw count`() {
        val points = pointsOf(tripId = 1, count = 10_000)
        val result = TrackDownsampler.downsample(points, threshold = 1_000)
        assertTrue(result.size in 900..1_200)
    }

    @Test
    fun `keeps first and last fix of every segment`() {
        val segmentA = pointsOf(tripId = 1, count = 500, segment = 0)
        val segmentB = pointsOf(tripId = 1, count = 500, segment = 1).map { it.copy(ts = it.ts + 1_000) }
        val points = segmentA + segmentB
        val result = TrackDownsampler.downsample(points, threshold = 100)

        assertEquals(segmentA.first(), result.first { it.segment == 0 && it.ts == segmentA.first().ts })
        assertEquals(segmentA.last().ts, result.last { it.segment == 0 }.ts)
        assertEquals(segmentB.first().ts, result.first { it.segment == 1 }.ts)
        assertEquals(segmentB.last().ts, result.last { it.segment == 1 }.ts)
    }

    @Test
    fun `downsamples independently per trip`() {
        val trip1 = pointsOf(tripId = 1, count = 600)
        val trip2 = pointsOf(tripId = 2, count = 600)
        val result = TrackDownsampler.downsample(trip1 + trip2, threshold = 200)

        assertTrue(result.any { it.tripId == 1L })
        assertTrue(result.any { it.tripId == 2L })
    }

    @Test
    fun `a run of 2 or fewer points is never dropped`() {
        val points = (0 until 400).map { TrackPointEntity(tripId = 1, ts = it.toLong(), lat = 0.0, lon = 0.0, segment = it) }
        // every point is its own 1-point "segment" here; downsample must not eliminate any of them
        val result = TrackDownsampler.downsample(points, threshold = 100)
        assertEquals(points.size, result.size)
    }

    @Test
    fun `lines below the threshold are the trips' own points, grouped`() {
        val points = pointsOf(tripId = 1, count = 50) + pointsOf(tripId = 2, count = 30)

        val lines = TrackDownsampler.linesByTrip(points, threshold = 100)

        assertEquals(listOf(50, 30), lines.values.map { it.size })
    }

    @Test
    fun `lines above the threshold are simplified per trip within it, ends kept`() {
        // A zigzag 0.0001 deg wide: nothing collapses at the overview tolerance until it is raised.
        val zigzag =
            (0 until 2_000).map { i ->
                TrackPointEntity(tripId = 1, ts = i * 1_000L, lat = 45.0 + i * 0.0001, lon = 5.0 + (i % 2) * 0.0001, segment = 0)
            }
        val straight = (0 until 1_000).map { i -> TrackPointEntity(tripId = 2, ts = i * 1_000L, lat = 46.0 + i * 0.0001, lon = 5.0) }

        val lines = TrackDownsampler.linesByTrip(zigzag + straight, threshold = 1_000)

        assertTrue(lines.values.sumOf { it.size } <= 1_000)
        assertEquals(2, lines.getValue(2L).size)
        assertEquals(zigzag.last().ts, lines.getValue(1L).last().ts)
    }
}
