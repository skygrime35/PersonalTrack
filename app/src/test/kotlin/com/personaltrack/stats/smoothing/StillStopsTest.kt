package com.personaltrack.stats.smoothing

import com.personaltrack.core.Geo
import com.personaltrack.data.db.TrackPointEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

class StillStopsTest {
    private fun point(
        second: Int,
        east: Double,
        north: Double,
        accuracy: Float,
        speed: Float?,
        speedAccuracy: Float?,
        bearing: Float? = null,
    ) = TrackPointEntity(
        tripId = 1L,
        ts = BASE_TS + second * 1_000L,
        lat = TEST_PLANE.latFromNorth(north),
        lon = TEST_PLANE.lonFromEast(east),
        accuracyMeters = accuracy,
        speedMps = speed,
        speedAccuracyMps = speedAccuracy,
        bearingDeg = bearing,
    )

    /** A phone lying on a table, 10 minutes at [step] s: readings of 0.2-0.3 m/s within their 0.4 m/s accuracy, the
     *  fixes looping 12 m round their mean at 7 m, as the fused provider integrates its own velocity (2026-11-06). */
    private fun tableStill(step: Int) =
        (0 until 600 / step).map { i ->
            val s = i * step
            point(s, 12.0 * sin(s / 40.0), 9.0 * cos(s / 55.0), 7f, (0.25 + 0.05 * sin(s / 7.0)).toFloat(), 0.4f, (s * 3 % 360).toFloat())
        }

    /** A night at [step] s: exact zeros under a 3.8-4.6 m/s accuracy, the fixes sweeping 40 m at 7 m, a GNSS excursion
     *  160 m away from 300 to 330 s, a fix without speed at 26 m every 22 s (2026-11-02). */
    private fun night(step: Int) =
        (0 until 1_200 / step).map { i ->
            val s = i * step
            when {
                (s + 11) % 22 < step -> point(s, 3.0, -2.0, 26f, null, null)
                s in 300..330 -> point(s, 150.0 + s % 5, 60.0, 8f, 0f, 4.1f)
                else -> point(s, 20.0 * sin(s / 90.0), 20.0 * cos(s / 70.0), 7f, 0f, (3.8 + 0.8 * sin(s / 13.0)).toFloat())
            }
        }

    /** Walks east at [speed] m/s for [seconds] s at [step] s with readings [reading] under [readingAccuracy]. */
    private fun walk(
        step: Int,
        seconds: Int,
        speed: Double,
        reading: Float,
        readingAccuracy: Float,
        accuracy: Float = 5f,
        startSecond: Int = 0,
        startEast: Double = 0.0,
    ) = (0..seconds / step).map { i ->
        val s = i * step
        point(startSecond + s, startEast + speed * s + 2.0 * sin(s * 0.9), 1.5 * cos(s * 1.1), accuracy, reading, readingAccuracy, 90f)
    }

    private fun drawnExtent(points: List<TrackPointEntity>): Double {
        val track = RobustTrackSmoother.smooth(points)
        var extent = 0.0
        for (i in 1 until track.size) {
            extent = maxOf(extent, Geo.haversineMeters(track.lat[0], track.lon[0], track.lat[i], track.lon[i]))
        }
        return extent
    }

    @Test
    fun `a phone lying still counts nothing and draws one point at any cadence`() {
        for (step in listOf(1, 3, 7, 12)) {
            val points = tableStill(step)
            val totals = SmoothedTotals.of(points)
            assertEquals("distance at $step s", 0.0, totals.distanceMeters, 0.5)
            assertEquals("moving time at $step s", 0L, totals.movingTimeMillis)
            assertEquals("drawn extent at $step s", 0.0, drawnExtent(points), 0.1)
        }
    }

    @Test
    fun `a night of exact zeros and its excursion collapse to the stop`() {
        for (step in listOf(1, 3, 7, 12)) {
            val points = night(step)
            val totals = SmoothedTotals.of(points)
            assertEquals("distance at $step s", 0.0, totals.distanceMeters, 0.5)
            assertEquals("moving time at $step s", 0L, totals.movingTimeMillis)
            assertTrue("drawn extent at $step s", drawnExtent(points) < 0.1)
        }
    }

    @Test
    fun `slow walks keep their distance whatever their readings`() {
        for (step in listOf(1, 3, 7, 12)) {
            for ((reading, readingAccuracy) in listOf(0.7f to 0.3f, 0.7f to 1.2f, 0.3f to 0.4f, 0.1f to 0.2f)) {
                val points = walk(step, 600, 0.7, reading, readingAccuracy)
                assertTrue(StillStops.mark(points, 0, points.size).none { it })
            }
        }
    }

    @Test
    fun `a short out-and-back walk with walking readings is no stop`() {
        val out = walk(3, 75, 1.3, 1.3f, 0.3f)
        val back = walk(3, 75, -1.3, 1.3f, 0.3f, startSecond = 78, startEast = 1.3 * 78)
        val points = out + back
        assertTrue(StillStops.mark(points, 0, points.size).none { it })
        val distance = SmoothedTotals.of(points).distanceMeters
        assertEquals(195.0, distance, 15.0)
    }

    @Test
    fun `a walking dip of exact zeros is no stop`() {
        val points = walk(1, 300, 1.3, 1.3f, 0.3f).map { if (it.ts - BASE_TS in 100_000L..112_000L) it.copy(speedMps = 0f) else it }
        assertTrue(StillStops.mark(points, 0, points.size).none { it })
    }

    @Test
    fun `a car waiting at a light keeps the drive around it`() {
        for (waitAccuracy in listOf(0.3f, 1.5f)) {
            val before = walk(3, 120, 12.0, 12f, 0.5f, accuracy = 4f)
            val wait = (1..30).map { i -> point(120 + 3 * i, 1_440.0 + sin(i * 1.0), 0.5, 4f, 0f, waitAccuracy) }
            val after = walk(3, 120, 12.0, 12f, 0.5f, accuracy = 4f, startSecond = 213, startEast = 1_440.0)
            val points = before + wait + after
            val marks = StillStops.mark(points, 0, points.size)
            // A confident zero is a receiver holding its stop (the long stillness pins it); an uncertain one asserts it.
            assertTrue(marks.slice(before.size + 1 until before.size + wait.size - 1).all { it == (waitAccuracy >= 1f) })
            assertTrue(marks.take(before.size - 1).none { it } && marks.takeLast(after.size - 1).none { it })
            val totals = SmoothedTotals.of(points)
            assertEquals(2_880.0, totals.distanceMeters, 60.0)
            assertEquals(240_000.0, totals.movingTimeMillis.toDouble(), 12_000.0)
        }
    }

    @Test
    fun `a walk out that still reads zeros is no part of the stop`() {
        // 3 minutes indoors under uncertain zeros, then a walk at 1.2 m/s whose first three fixes still read exactly 0.
        val stop = (0 until 60).map { i -> point(3 * i, 1.5 * sin(i * 0.8), 1.5 * cos(i * 1.3), 5f, 0f, 3.5f) }
        val out =
            (1..40).map { i ->
                val s = 180 + 3 * i
                point(s, 3.6 * i, 0.0, 3f, if (i <= 3) 0f else 1.2f, if (i <= 3) 3.5f else 0.25f, if (i <= 3) null else 90f)
            }
        val points = stop + out
        val marks = StillStops.mark(points, 0, points.size)
        assertTrue(marks.take(stop.size - 5).all { it })
        assertTrue(marks.drop(stop.size).none { it })
        val totals = SmoothedTotals.of(points)
        assertEquals(144.0, totals.distanceMeters, 8.0)
        assertEquals(120_000.0, totals.movingTimeMillis.toDouble(), 9_000.0)
    }

    @Test
    fun `a still phone in a moving vehicle is no stop`() {
        val points = walk(7, 600, 15.0, 15f, 0.4f, accuracy = 4f).map { it.copy(bearingDeg = null) }
        assertTrue(StillStops.mark(points, 0, points.size).none { it })
    }

    @Test
    fun `zeros that travel or carry no speed accuracy are no stop`() {
        val train = walk(3, 600, 8.0, 0f, 3.5f, accuracy = 6f)
        assertTrue(StillStops.mark(train, 0, train.size).none { it })
        val imported = (0 until 400).map { s -> point(3 * s, 60.0 * sin(s / 30.0), 60.0 * cos(s / 30.0), 5f, 0f, null) }
        assertTrue(StillStops.mark(imported, 0, imported.size).none { it })
    }
}
