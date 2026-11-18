package com.personaltrack.stats.smoothing

import com.personaltrack.data.db.TrackPointEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The hole chord: a hole crossed while moving counts its straight line and its span; a stop with a gap in it does not. */
class HoleChordsTest {
    private fun point(
        east: Double,
        second: Int,
        segment: Int = 0,
        speed: Float? = null,
        speedAccuracy: Float? = speed?.let { 0.5f },
        accuracy: Float = 5f,
    ) = TrackPointEntity(
        tripId = 1L,
        ts = BASE_TS + second * 1_000L,
        lat = TEST_PLANE.latFromNorth(0.0),
        lon = TEST_PLANE.lonFromEast(east),
        accuracyMeters = accuracy,
        speedMps = speed,
        speedAccuracyMps = speedAccuracy,
        bearingDeg = speed?.takeIf { it > 0.5f }?.let { 90f },
        segment = segment,
    )

    /** A drive east at [speed] every 7 s from [fromSecond] to [toSecond] inclusive, on [segment]. */
    private fun drive(
        fromSecond: Int,
        toSecond: Int,
        speed: Float,
        segment: Int,
    ) = (fromSecond..toSecond step 7).map { point(speed * it.toDouble(), it, segment, speed) }

    /** Still fixes at [east] every 12 s over [fromSecond]..[toSecond], reading [speed]. */
    private fun still(
        east: Double,
        fromSecond: Int,
        toSecond: Int,
        segment: Int,
        speed: Float = 0f,
        speedAccuracy: Float = 0.8f,
    ) = (fromSecond..toSecond step 12).map { point(east, it, segment, speed, speedAccuracy) }

    private fun totals(points: List<TrackPointEntity>): TripTotals = SmoothedTotals.of(points)

    private fun live(points: List<TrackPointEntity>): TripTotals {
        val live = LiveSmoothedTotals()
        points.forEach(live::append)
        return TripTotals(live.distanceMeters, live.movingTimeMillis)
    }

    @Test
    fun `a two minute hole in the middle of a drive counts its chord and its duration`() {
        // 15 m/s from 0 to 301 s, nothing from 301 to 427 s (126 s), then on to 700 s.
        val points = drive(0, 301, 15f, 0) + drive(427, 700, 15f, 1)
        val result = totals(points)
        assertEquals(15.0 * 700, result.distanceMeters, 15.0 * 700 * 0.02)
        assertTrue("moving ${result.movingTimeMillis}", result.movingTimeMillis >= 690_000L)
        val credit = HoleChords.credit(points, points.indexOfFirst { it.segment == 1 }, HoleChords.contexts(points)::get, 1_890.0)
        assertEquals(126_000L, credit!!.movingTimeMillis)
        assertEquals(1_890.0, credit.distanceMeters, 0.0)
    }

    @Test
    fun `a stop inside the hole is no moving time`() {
        // A drive at 12 m/s into a car park: the last 270 m and a parked wait inside a 5 minute hole, parked after it.
        val points = drive(0, 301, 12f, 0) + still(12.0 * 301 + 270.0, 616, 736, 1, speedAccuracy = 0.8f)
        val credit = HoleChords.credit(points, points.indexOfFirst { it.segment == 1 }, HoleChords.contexts(points)::get, 270.0)!!
        assertEquals(270.0, credit.distanceMeters, 0.0)
        assertEquals(45_000L, credit.movingTimeMillis)
        // Braking before the hole (a last reading of 2 m/s): the approach speed, not the last reading, bounds the travel.
        val braking = drive(0, 294, 12f, 0) + point(12.0 * 294 + 20.0, 301, 0, 2f) + still(12.0 * 301 + 270.0, 616, 736, 1)
        val bounded = HoleChords.credit(braking, braking.indexOfFirst { it.segment == 1 }, HoleChords.contexts(braking)::get, 270.0)!!
        assertEquals(45_000L, bounded.movingTimeMillis)
    }

    @Test
    fun `the same hole across a resume or a restart is an interruption and counts nothing`() {
        val hole = drive(0, 301, 15f, 0) + drive(427, 700, 15f, 1)
        val interrupted = drive(0, 301, 15f, 0) + drive(427, 700, 15f, 2)
        assertEquals(totals(hole).distanceMeters - 1_890.0, totals(interrupted).distanceMeters, 30.0)
        assertEquals((totals(hole).movingTimeMillis - 126_000L).toDouble(), totals(interrupted).movingTimeMillis.toDouble(), 1_000.0)
    }

    @Test
    fun `a stop with a gap in it, still on both sides, is not credited however far the next fix lies`() {
        // Parked, still readings; 10 minutes later the next fixes are 1 km away, parked again: walking pace on the chord.
        val points = still(0.0, 0, 120, 0) + still(1_000.0, 720, 840, 1)
        assertEquals(0.0, totals(points).distanceMeters, 5.0)
        assertEquals(0L, totals(points).movingTimeMillis)
    }

    @Test
    fun `an auto-pause join is a few metres over minutes, under the walking chord speed, and counts nothing`() {
        // Arrival, a 5 minute pause, then the departure stored from the stop (8 m off) and driving away.
        val arrival = drive(0, 98, 10f, 0) + still(980.0, 105, 165, 0)
        val departure = listOf(point(988.0, 465, 1, 0f, 0.8f)) + (472..600 step 7).map { point(988.0 + 10.0 * (it - 465), it, 1, 10f) }
        val points = arrival + departure
        val credit = HoleChords.credit(points, arrival.size, HoleChords.contexts(points)::get, 8.0)
        assertEquals(null, credit)
        assertEquals(980.0 + 10.0 * (points.last().ts - departure.first().ts) / 1_000.0, totals(points).distanceMeters, 40.0)
    }

    @Test
    fun `a chord implying more than 70 m per second or less than walking pace is not credited`() {
        val tooFast = drive(0, 301, 15f, 0) + drive(427, 700, 15f, 1).map { it.copy(lon = TEST_PLANE.lonFromEast(it.lonEast() + 12_000.0)) }
        val credited = totals(drive(0, 301, 15f, 0) + drive(427, 700, 15f, 1)).distanceMeters
        assertTrue(totals(tooFast).distanceMeters < credited - 1_500.0)
        // 50 m in 126 s (0.40 m/s) after a drive: a stop, whatever the readings.
        val slow = drive(0, 301, 15f, 0) + listOf(point(15.0 * 301 + 50.0, 427, 1, 15f))
        val contexts = HoleChords.contexts(slow)
        assertEquals(null, HoleChords.credit(slow, slow.size - 1, contexts::get, 50.0))
    }

    @Test
    fun `a frozen stretch inside the hole is part of it, not a stop`() {
        // Trip 24's shape at 12 s: a fix at 20.5 m/s, four minutes of fixes frozen on it under exact zeros, a hole of 80 s,
        // then the arrival 2.2 km on, parked.
        val before = drive(0, 301, 20f, 0)
        val opener = point(20.0 * 301 + 280.0, 315, 0, 20.5f, 3.4f, accuracy = 10f)
        val frozen = still(opener.lonEast(), 327, 555, 0, speedAccuracy = 0.8f)
        val arrival = still(opener.lonEast() + 2_200.0, 635, 755, 1, speedAccuracy = 1.4f)
        val points = before + opener + frozen + arrival
        val contexts = HoleChords.contexts(points)
        assertFalse(contexts[before.size].frozen)
        assertTrue(contexts.subList(before.size + 1, before.size + 1 + frozen.size).all { it.frozen })
        assertFalse(contexts[points.size - arrival.size].frozen)
        val credit = HoleChords.credit(points, points.size - arrival.size, contexts::get, 2_200.0)!!
        assertEquals((635 - 315) * 1_000L, credit.movingTimeMillis)
        val result = totals(points)
        assertEquals(20.0 * 301 + 280.0 + 2_200.0, result.distanceMeters, 60.0)
        assertTrue("moving ${result.movingTimeMillis}", result.movingTimeMillis >= 620_000L)
    }

    @Test
    fun `a car that really stops is no frozen run`() {
        // 20 m/s, braking over 60 m, then still: the still fix lies farther than any stop from the last reading allows.
        val points = drive(0, 301, 20f, 0) + point(20.0 * 301 + 25.0, 304, 0, 5f) + still(20.0 * 301 + 60.0, 316, 556, 0)
        assertTrue(HoleChords.contexts(points).none { it.frozen })
    }

    @Test
    fun `live and stored totals agree across a credited hole and a frozen stretch`() {
        val hole = drive(0, 301, 15f, 0) + drive(427, 700, 15f, 1)
        val opener = point(20.0 * 301 + 280.0, 315, 0, 20.5f, 3.4f, accuracy = 10f)
        val frozen =
            drive(0, 301, 20f, 0) + opener + still(opener.lonEast(), 327, 555, 0) +
                still(opener.lonEast() + 2_200.0, 635, 755, 1, speedAccuracy = 1.4f)
        listOf(hole, frozen).forEach { points ->
            val stored = totals(points)
            val live = live(points)
            assertEquals(stored.distanceMeters, live.distanceMeters, stored.distanceMeters * 0.005)
            assertEquals(stored.movingTimeMillis.toDouble(), live.movingTimeMillis.toDouble(), 3_000.0)
        }
    }

    private fun TrackPointEntity.lonEast(): Double = TEST_PLANE.eastMeters(lon)
}
