package com.personaltrack.recording

import com.personaltrack.core.Geo
import com.personaltrack.data.db.TrackPointEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TrackPointProcessorTest {
    private val intervalMillis = 7_000L
    private val processor = TrackPointProcessor()

    @Test
    fun `first fix is accepted with segment zero and no distance`() {
        val processed = processor.process(fix(45.0, 5.0, 0L), intervalMillis)
        requireNotNull(processed)
        assertEquals(0, processed.segment)
        assertEquals(0.0, processed.cumulativeDistanceMeters, 0.0)
        assertEquals(0L, processed.cumulativeMovingTimeMillis)
    }

    @Test
    fun `fix with accuracy over the threshold is rejected`() {
        processor.process(fix(45.0, 5.0, 0L), intervalMillis)
        val rejected = processor.process(fix(45.0, 5.001, 7_000L, accuracy = 51f), intervalMillis)
        assertNull(rejected)
    }

    @Test
    fun `fix within the accuracy threshold is accepted`() {
        val processed = processor.process(fix(45.0, 5.0, 0L, accuracy = 50f), intervalMillis)
        requireNotNull(processed)
    }

    @Test
    fun `consecutive fixes within interval accumulate distance and moving time in the same segment`() {
        processor.process(fix(45.0, 5.0, 0L), intervalMillis)
        val second = processor.process(fix(45.0, 5.0001, 7_000L), intervalMillis)
        requireNotNull(second)
        val expectedDistance = Geo.haversineMeters(45.0, 5.0, 45.0, 5.0001)
        assertEquals(0, second.segment)
        assertEquals(expectedDistance, second.cumulativeDistanceMeters, 0.001)
        assertEquals(7_000L, second.cumulativeMovingTimeMillis)
    }

    @Test
    fun `a gap over 3x the interval increments the segment and does not count as moving time`() {
        processor.process(fix(45.0, 5.0, 0L), intervalMillis)
        // 25s gap > 3 * 7s: new segment, no moving-time credit for the gap itself.
        val afterGap = processor.process(fix(45.0, 5.0001, 25_000L), intervalMillis)
        requireNotNull(afterGap)
        assertEquals(1, afterGap.segment)
        assertEquals(0L, afterGap.cumulativeMovingTimeMillis)
        // Distance still accumulates across the gap.
        assertEquals(Geo.haversineMeters(45.0, 5.0, 45.0, 5.0001), afterGap.cumulativeDistanceMeters, 0.001)
    }

    @Test
    fun `seed restores segment, distance and moving time from persisted points`() {
        val points =
            listOf(
                TrackPointEntity(tripId = 1L, ts = 0L, lat = 45.0, lon = 5.0, segment = 0),
                TrackPointEntity(tripId = 1L, ts = 7_000L, lat = 45.0, lon = 5.0001, segment = 0),
                TrackPointEntity(tripId = 1L, ts = 40_000L, lat = 45.0, lon = 5.0002, segment = 1),
            )
        processor.seed(points)
        val next = processor.process(fix(45.0, 5.0003, 47_000L), intervalMillis)
        requireNotNull(next)
        assertEquals(1, next.segment)
        val seededDistance = Geo.pathLengthMeters(points.map { it.lat to it.lon })
        assertEquals(seededDistance + Geo.haversineMeters(45.0, 5.0002, 45.0, 5.0003), next.cumulativeDistanceMeters, 0.001)
        // Seeded moving time (7s, same-segment pair) + the 7s delta to the new fix (still segment 1).
        assertEquals(14_000L, next.cumulativeMovingTimeMillis)
    }

    private fun fix(
        lat: Double,
        lon: Double,
        ts: Long,
        accuracy: Float? = null,
    ) = TrackPointProcessor.RawFix(lat = lat, lon = lon, ts = ts, accuracyMeters = accuracy)
}
