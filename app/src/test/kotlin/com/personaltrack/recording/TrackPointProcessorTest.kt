package com.personaltrack.recording

import com.personaltrack.core.Geo
import com.personaltrack.data.db.TrackPointEntity
import com.personaltrack.stats.SpeedEngine
import com.personaltrack.stats.smoothing.SmoothedTotals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.abs

class TrackPointProcessorTest {
    private val intervalMillis = 7_000L
    private val processor = TrackPointProcessor()

    // Rough metres per degree at lat 45 (same approximation as the other recording tests).
    private val metersPerLonDegree = 78_710.0
    private val metersPerLatDegree = 111_195.0

    private fun east(meters: Double) = 5.0 + meters / metersPerLonDegree

    private fun north(meters: Double) = 45.0 + meters / metersPerLatDegree

    // --- What is stored ---------------------------------------------------------------------------------

    @Test
    fun `the first fix is stored whatever its accuracy under the ceiling, with segment zero and no distance`() {
        val processed = requireNotNull(processor.process(fix(45.0, 5.0, 0L, accuracy = 80f), intervalMillis))
        assertEquals(0, processed.segment)
        assertEquals(0.0, processed.cumulativeDistanceMeters, 0.0)
        assertEquals(0L, processed.cumulativeMovingTimeMillis)
    }

    @Test
    fun `only a fix past the 100 m sanity ceiling is refused`() {
        assertNull(processor.process(fix(45.0, 5.0, 0L, accuracy = 100.5f), intervalMillis))
        assertNotNull(processor.process(fix(45.0, 5.0, 1_000L, accuracy = 100f), intervalMillis))
        assertNull(processor.process(fix(45.0, 5.0, 2_000L, accuracy = 250f), intervalMillis))
    }

    @Test
    fun `a poor but plausible fix mid-trip is stored, where 0_18 capped accuracy at 35 then 25 m`() {
        processor.process(fix(45.0, 5.0, 0L, accuracy = 5f, speed = 1.3f), intervalMillis)
        assertNotNull(processor.process(fix(45.0, east(9.0), 7_000L, accuracy = 60f, speed = 1.3f), intervalMillis))
    }

    @Test
    fun `a fix that barely moved is stored too, with no minimum displacement`() {
        processor.process(fix(45.0, 5.0, 0L, accuracy = 5f), intervalMillis)
        val same = requireNotNull(processor.process(fix(45.0, east(0.5), 7_000L, accuracy = 5f), intervalMillis))
        assertEquals(0, same.segment)
    }

    @Test
    fun `a duplicate or out-of-order fix is refused`() {
        processor.process(fix(45.0, 5.0, 7_000L), intervalMillis)
        assertNull(processor.process(fix(45.0, east(3.0), 7_000L), intervalMillis))
        assertNull(processor.process(fix(45.0, east(3.0), 6_000L), intervalMillis))
    }

    @Test
    fun `ordinary multipath is stored and left to the smoother, even when it reads faster than 70 m per s`() {
        processor.process(fix(45.0, 5.0, 0L, accuracy = 5f), intervalMillis)
        // 80 m off in 1 s: 80 m/s, but under the 300 m teleport distance.
        assertNotNull(processor.process(fix(45.0, east(80.0), 1_000L, accuracy = 12f), 1_000L))
    }

    @Test
    fun `a lone teleport is refused and the fix after it, back on track, is stored`() {
        processor.process(fix(45.0, 5.0, 0L), 1_000L)
        assertNull(processor.process(fix(45.0, east(2_000.0), 1_000L), 1_000L))
        val back = requireNotNull(processor.process(fix(45.0, east(1.5), 2_000L), 1_000L))
        assertEquals(0, back.segment)
        assertTrue(back.cumulativeDistanceMeters < 10.0)
    }

    @Test
    fun `two consistent teleports mean the stored reference was stale, so the second is stored`() {
        processor.process(fix(45.0, 5.0, 0L), 1_000L)
        assertNull(processor.process(fix(45.0, east(2_000.0), 1_000L), 1_000L))
        assertNotNull(processor.process(fix(45.0, east(2_001.0), 2_000L), 1_000L))
        // Tracking resumes from the relocated position.
        assertNotNull(processor.process(fix(45.0, east(2_002.0), 3_000L), 1_000L))
    }

    @Test
    fun `two inconsistent teleports do not chain into a recovery`() {
        processor.process(fix(45.0, 5.0, 0L), 1_000L)
        assertNull(processor.process(fix(45.0, east(2_000.0), 1_000L), 1_000L))
        assertNull(processor.process(fix(45.0, east(-2_000.0), 2_000L), 1_000L))
    }

    @Test
    fun `a long hop at car speed after a hole is not a teleport`() {
        processor.process(fix(45.0, 5.0, 0L), intervalMillis)
        // 1.8 km in 60 s = 30 m/s.
        assertNotNull(processor.process(fix(45.0, east(1_800.0), 60_000L), intervalMillis))
    }

    // --- Segments ---------------------------------------------------------------------------------------

    @Test
    fun `a gap over 3x the interval starts a new segment, yet its straight line still counts up to 60 s`() {
        processor.process(fix(45.0, 5.0, 0L, speed = 1.3f), intervalMillis)
        val afterGap = requireNotNull(processor.process(fix(45.0, east(30.0), 22_000L, speed = 1.3f), intervalMillis))
        assertEquals(1, afterGap.segment)
        assertEquals(Geo.haversineMeters(45.0, 5.0, 45.0, east(30.0)), afterGap.cumulativeDistanceMeters, 1e-6)
        assertEquals(22_000L, afterGap.cumulativeMovingTimeMillis)
    }

    @Test
    fun `a hole over 60 s counts neither distance nor moving time`() {
        processor.process(fix(45.0, 5.0, 0L, speed = 1.3f), intervalMillis)
        val afterGap = requireNotNull(processor.process(fix(45.0, east(30.0), 61_000L, speed = 1.3f), intervalMillis))
        assertEquals(1, afterGap.segment)
        assertEquals(0.0, afterGap.cumulativeDistanceMeters, 0.0)
        assertEquals(0L, afterGap.cumulativeMovingTimeMillis)
    }

    @Test
    fun `a gap of exactly 3x the interval stays in the segment`() {
        processor.process(fix(45.0, 5.0, 0L), intervalMillis)
        assertEquals(0, requireNotNull(processor.process(fix(45.0, east(10.0), 21_000L), intervalMillis)).segment)
    }

    @Test
    fun `at 1 Hz a drop of 7 s stays in the segment and one over 15 s is a hole`() {
        processor.process(fix(45.0, 5.0, 0L), 1_000L)
        assertEquals(0, requireNotNull(processor.process(fix(45.0, east(1.0), 7_000L), 1_000L)).segment)
        assertEquals(0, requireNotNull(processor.process(fix(45.0, east(2.0), 22_000L), 1_000L)).segment)
        assertEquals(1, requireNotNull(processor.process(fix(45.0, east(3.0), 38_000L), 1_000L)).segment)
    }

    @Test
    fun `a short hole at a stop with still fixes on both sides within their accuracy is no break`() {
        // A car-park arrival: the last fix reads 1.05 m/s under a 6.9 m/s accuracy, then 18 s without a fix, then a
        // network-grade fix 6 m away reading 0.33 m/s at 13 m.
        processor.process(fix(45.0, 5.0, 0L, accuracy = 5.7f, speed = 1.05f, speedAccuracy = 6.9f), 3_000L)
        assertEquals(
            0,
            requireNotNull(
                processor.process(fix(45.0, east(6.0), 18_000L, accuracy = 13f, speed = 0.33f, speedAccuracy = 1.5f), 3_000L),
            ).segment,
        )
    }

    @Test
    fun `a short hole at a stop between fixes without a speed reading, within their accuracy, is no break`() {
        // Network fixes at a destination (owner's 2026-11-09 trip, auto-pause off): no speed on either side, 44 s apart at
        // 12 s (two fixes refused at the ceiling in between), 93 m apart at 100 / 98 m.
        processor.process(fix(45.0, 5.0, 0L, accuracy = 100f), 12_000L)
        assertEquals(0, requireNotNull(processor.process(fix(45.0, east(93.0), 44_000L, accuracy = 98f), 12_000L)).segment)
        // One side without speed, the other reading still under its own accuracy.
        assertEquals(
            0,
            requireNotNull(
                processor.process(fix(45.0, east(90.0), 87_000L, accuracy = 4f, speed = 0f, speedAccuracy = 1.4f), 12_000L),
            ).segment,
        )
    }

    @Test
    fun `a hole next to a fix without speed still breaks when the other side reads driving, or past the accuracy or 60 s`() {
        // Driving: a 100 m network fix, 49 s, then a GNSS fix reading 5.6 m/s (owner's 2026-11-09 drive, 474 m on).
        val driving = TrackPointProcessor()
        driving.process(fix(45.0, 5.0, 0L, accuracy = 100f), 12_000L)
        assertEquals(
            1,
            requireNotNull(
                driving.process(fix(45.0, east(80.0), 49_000L, accuracy = 7.5f, speed = 5.6f, speedAccuracy = 3.9f), 12_000L),
            ).segment,
        )
        val far = TrackPointProcessor()
        far.process(fix(45.0, 5.0, 0L, accuracy = 17f), 12_000L)
        assertEquals(1, requireNotNull(far.process(fix(45.0, east(35.0), 40_000L, accuracy = 4f), 12_000L)).segment)
        val long = TrackPointProcessor()
        long.process(fix(45.0, 5.0, 0L, accuracy = 100f), 12_000L)
        assertEquals(1, requireNotNull(long.process(fix(45.0, east(1.0), 72_000L, accuracy = 82f), 12_000L)).segment)
    }

    @Test
    fun `a short hole breaks when either side reads movement, the join exceeds the accuracy or it lasts over 60 s`() {
        val moving = TrackPointProcessor()
        moving.process(fix(45.0, 5.0, 0L, accuracy = 5f, speed = 0.1f), 3_000L)
        assertEquals(
            1,
            requireNotNull(
                moving.process(fix(45.0, east(6.0), 18_000L, accuracy = 13f, speed = 1.4f, speedAccuracy = 0.3f), 3_000L),
            ).segment,
        )
        val far = TrackPointProcessor()
        far.process(fix(45.0, 5.0, 0L, accuracy = 5f, speed = 0.1f), 3_000L)
        assertEquals(1, requireNotNull(far.process(fix(45.0, east(20.0), 18_000L, accuracy = 13f, speed = 0.1f), 3_000L)).segment)
        val long = TrackPointProcessor()
        long.process(fix(45.0, 5.0, 0L, accuracy = 5f, speed = 0.1f), 3_000L)
        assertEquals(1, requireNotNull(long.process(fix(45.0, east(2.0), 61_000L, accuracy = 13f, speed = 0.1f), 3_000L)).segment)
    }

    @Test
    fun `refused fixes do not fabricate a break when the delivered cadence never stopped`() {
        processor.process(fix(45.0, 5.0, 0L), 1_000L)
        processor.process(fix(45.0, east(1.3), 1_000L), 1_000L)
        // Two fixes past the ceiling: a 3 s stored-to-stored gap, not over 3 x 1 s.
        processor.process(fix(45.0, east(2.6), 2_000L, accuracy = 300f), 1_000L)
        processor.process(fix(45.0, east(3.9), 3_000L, accuracy = 300f), 1_000L)
        assertEquals(0, requireNotNull(processor.process(fix(45.0, east(5.2), 4_000L), 1_000L)).segment)
    }

    @Test
    fun `a forced break applies to the next stored fix and survives a refused replay first`() {
        processor.seed(listOf(TrackPointEntity(tripId = 1L, ts = 10_000L, lat = 45.0, lon = 5.0)), forceSegmentBreakOnNextFix = true)
        // The provider replays the old session's last fix: refused as a duplicate, flag kept.
        assertNull(processor.process(fix(45.0, 5.0, 10_000L), intervalMillis))
        val first = requireNotNull(processor.process(fix(45.0, east(3.0), 14_000L), intervalMillis))
        // A resume is an interruption: the segment steps by two, never read as a hole crossed while moving.
        assertEquals(2, first.segment)
        assertEquals(2, requireNotNull(processor.process(fix(45.0, east(6.0), 21_000L), intervalMillis)).segment)
    }

    @Test
    fun `after a restart the first break is an interruption, a continuation clears it`() {
        val last = TrackPointEntity(tripId = 1L, ts = 10_000L, lat = 45.0, lon = 5.0, segment = 3)
        processor.seed(listOf(last), interrupted = true)
        assertEquals(5, requireNotNull(processor.process(fix(45.0, east(300.0), 200_000L), intervalMillis)).segment)
        assertEquals(6, requireNotNull(processor.process(fix(45.0, east(900.0), 400_000L), intervalMillis)).segment)
        processor.seed(listOf(last), interrupted = true)
        assertEquals(3, requireNotNull(processor.process(fix(45.0, east(3.0), 14_000L), intervalMillis)).segment)
        assertEquals(4, requireNotNull(processor.process(fix(45.0, east(900.0), 400_000L), intervalMillis)).segment)
    }

    // --- Distance and moving time ----------------------------------------------------------------------

    @Test
    fun `distance and moving time follow the smoothed geometry, not the noise of the fixes`() {
        val random = Random(3L)
        var rawSum = 0.0
        var previous: TrackPointProcessor.RawFix? = null
        repeat(600) { second ->
            val fix = walkFix(second, random)
            previous?.let { rawSum += Geo.haversineMeters(it.lat, it.lon, fix.lat, fix.lon) }
            previous = fix
            processor.process(fix, 1_000L)
        }
        val truth = 1.3 * 599
        assertTrue("raw sum $rawSum should be inflated by the noise", rawSum > 2.0 * truth)
        assertTrue("distance ${processor.currentDistanceMeters} vs $truth", abs(processor.currentDistanceMeters - truth) / truth < 0.03)
        assertEquals(599_000L, processor.currentMovingTimeMillis)
    }

    @Test
    fun `a stop reported still by Doppler adds neither distance nor moving time`() {
        val random = Random(4L)
        repeat(60) { processor.process(walkFix(it, random), 1_000L) }
        val distanceBefore = processor.currentDistanceMeters
        val movingBefore = processor.currentMovingTimeMillis
        repeat(90) { k ->
            val second = 60 + k
            val still = fix(north(4.0 * random.nextGaussian()), east(1.3 * 59 + 4.0 * random.nextGaussian()), second * 1_000L, 6f, 0.1f)
            processor.process(still.copy(speedAccuracyMps = 0.3f), 1_000L)
        }
        assertTrue(
            "stop added ${processor.currentDistanceMeters - distanceBefore} m",
            processor.currentDistanceMeters - distanceBefore < 5.0,
        )
        assertTrue(
            "stop added ${processor.currentMovingTimeMillis - movingBefore} ms",
            processor.currentMovingTimeMillis - movingBefore < 5_000L,
        )
    }

    @Test
    fun `the live totals are the ones the finalizer computes from the same stored points`() {
        val random = Random(5L)
        val stored = ArrayList<TrackPointEntity>()
        repeat(900) { second -> processor.process(walkFix(second, random), 1_000L)?.let { stored += it.point } }
        val final = TripFinalizer.finalize(0L, stored)
        assertEquals(final.distanceMeters, processor.currentDistanceMeters, final.distanceMeters * 0.005)
        assertEquals(final.movingTimeMillis.toDouble(), processor.currentMovingTimeMillis.toDouble(), 2_000.0)
    }

    @Test
    fun `seed restores the smoothed totals of the persisted points and the segment`() {
        val random = Random(6L)
        val points = (0 until 300).map { walkFix(it, random).toPoint(if (it < 150) 0 else 1) }
        processor.seed(points)
        val expected = SmoothedTotals.of(points)
        assertEquals(expected.distanceMeters, processor.currentDistanceMeters, 1e-9)
        assertEquals(expected.movingTimeMillis, processor.currentMovingTimeMillis)
        assertEquals(1, processor.activeSegment)
        assertEquals(0, processor.storedSinceSeed)
        processor.process(walkFix(300, random), 1_000L)
        assertEquals(1, processor.storedSinceSeed)
    }

    @Test
    fun `a stored fix carries the Doppler fields the smoother reads`() {
        val raw = fix(45.0, 5.0, 0L, 5f, 1.2f).copy(speedAccuracyMps = 0.3f, bearingDeg = 90f)
        val processed = requireNotNull(processor.process(raw, intervalMillis))
        assertEquals(0.3f, processed.point.speedAccuracyMps)
        assertEquals(90f, processed.point.bearingDeg)
        assertEquals(1.2f, processed.point.speedMps)
    }

    // --- Top speed ------------------------------------------------------------------------------------------

    @Test
    fun `currentTopSpeedMps is the robust peak of the stored fixes, never of a refused one`() {
        (0..2).forEach { i -> processor.process(fix(45.0, east(10.0 * i), 7_000L * i, speed = 10f), intervalMillis) }
        processor.process(fix(45.0, east(30.0), 21_000L, accuracy = 150f, speed = 40f), intervalMillis)
        processor.process(fix(45.0, east(30.0), 28_000L, accuracy = 150f, speed = 40f), intervalMillis)
        processor.process(fix(45.0, east(40.0), 35_000L, speed = 10f), intervalMillis)
        assertEquals(10.0, processor.currentTopSpeedMps, 1e-6)
    }

    @Test
    fun `a single 60 m per s Doppler glitch in a 10 m per s drive does not become the live top speed`() {
        feedDrive { i -> if (i == 15) 60f else 10f }
        assertEquals(10.0, processor.currentTopSpeedMps, 1e-6)
    }

    @Test
    fun `a real sustained peak of two fixes is kept as the live top speed`() {
        feedDrive { i -> if (i in 14..15) 25f else 10f }
        assertEquals(25.0, processor.currentTopSpeedMps, 1e-6)
    }

    @Test
    fun `the live top speed equals SpeedEngine's stored value for the same points`() {
        val stored = feedDrive(::mixedSpeed)
        assertEquals(SpeedEngine.topSpeedMps(stored), processor.currentTopSpeedMps, 1e-6)
        assertEquals(25.0, processor.currentTopSpeedMps, 1e-6)
    }

    @Test
    fun `seed rebuilds the same top speed as feeding the points live`() {
        val stored = feedDrive(::mixedSpeed)
        val seeded = TrackPointProcessor().apply { seed(stored) }
        assertEquals(processor.currentTopSpeedMps, seeded.currentTopSpeedMps, 1e-6)
    }

    @Test
    fun `seed initializes currentTopSpeedMps from the persisted points`() {
        processor.seed(
            listOf(
                TrackPointEntity(tripId = 1L, ts = 0L, lat = 45.0, lon = 5.0, speedMps = 2f),
                TrackPointEntity(tripId = 1L, ts = 7_000L, lat = 45.0, lon = 5.0001, speedMps = null),
                TrackPointEntity(tripId = 1L, ts = 14_000L, lat = 45.0, lon = 5.0002, speedMps = 6f),
                TrackPointEntity(tripId = 1L, ts = 21_000L, lat = 45.0, lon = 5.0003, speedMps = 6f),
            ),
        )
        assertEquals(6.0, processor.currentTopSpeedMps, 1e-6)
        processor.seed(listOf(TrackPointEntity(tripId = 1L, ts = 0L, lat = 45.0, lon = 5.0)))
        assertEquals(0.0, processor.currentTopSpeedMps, 0.0)
    }

    /** A glitch at 15 s, a sustained 25 m/s peak at 20-21 s, an absent device speed every 5 s, 10 m/s otherwise. */
    private fun mixedSpeed(i: Int): Float? =
        when {
            i == 15 -> 60f
            i in 20..21 -> 25f
            i % 5 == 0 -> null
            else -> 10f
        }

    /** Eastbound drive at 10 m/s, one fix per second, device speed from [speedAt] (null = absent). Returns the stored points. */
    private fun feedDrive(speedAt: (Int) -> Float?): List<TrackPointEntity> =
        (0 until 30).mapNotNull { i ->
            processor.process(fix(45.0, east(10.0 * i), 1_000L * i, speed = speedAt(i)), intervalMillis)?.point?.copy(tripId = 1L)
        }

    /** Eastbound walk at 1.3 m/s, 4 m noise, Doppler speed and bearing, one fix per second. */
    private fun walkFix(
        second: Int,
        random: Random,
    ) = fix(
        north(4.0 * random.nextGaussian()),
        east(1.3 * second + 4.0 * random.nextGaussian()),
        second * 1_000L,
        6f,
        (1.3 + 0.3 * random.nextGaussian()).toFloat(),
    ).copy(speedAccuracyMps = 0.3f, bearingDeg = 90f)

    private fun fix(
        lat: Double,
        lon: Double,
        ts: Long,
        accuracy: Float? = null,
        speed: Float? = null,
        speedAccuracy: Float? = null,
    ) = TrackPointProcessor.RawFix(
        lat = lat,
        lon = lon,
        ts = ts,
        accuracyMeters = accuracy,
        speedMps = speed,
        speedAccuracyMps = speedAccuracy,
    )
}
