package com.personaltrack.stats.smoothing

import com.personaltrack.core.Geo
import com.personaltrack.data.db.TrackPointEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.abs
import kotlin.math.hypot

/**
 * [RobustTrackSmoother] around breaks in the trace: isolated far fixes ([IsolatedFixes]), runs across
 * short segment breaks and stationary gaps (`RobustTrackSmoother.startsNewRun`), run-end jumps at a
 * standstill ([RunInputs]).
 */
class BreakPatternSmoothingTest {
    private val random = Random(5)

    private fun fix(
        east: Double,
        north: Double,
        second: Int,
        speed: Float? = 1.3f,
        accuracy: Float = 6f,
        segment: Int = 0,
    ) = TrackPointEntity(
        tripId = 1L,
        ts = BASE_TS + second * 1_000L,
        lat = TEST_PLANE.latFromNorth(north),
        lon = TEST_PLANE.lonFromEast(east),
        accuracyMeters = accuracy,
        speedMps = speed,
        speedAccuracyMps = speed?.let { 0.3f },
        bearingDeg = speed?.takeIf { it >= 1f }?.let { 90f },
        segment = segment,
    )

    /** Eastbound walk at 1.3 m/s over [seconds], 3 m of noise, in [segment]. */
    private fun walk(
        seconds: IntRange,
        segment: Int,
    ) = seconds.map { fix(1.3 * it + 3.0 * random.nextGaussian(), 3.0 * random.nextGaussian(), it, segment = segment) }

    private fun eastOf(
        track: SmoothedTrack,
        i: Int,
    ) = TEST_PLANE.eastMeters(track.lon[i])

    private fun northOf(
        track: SmoothedTrack,
        i: Int,
    ) = TEST_PLANE.northMeters(track.lat[i])

    /** A walk, a 21 s hole, one fix 900 m north (its own segment), a 25 s hole, the walk again. */
    private fun farFixBetweenHoles(): List<TrackPointEntity> =
        walk(0..99, 0) + fix(1.3 * 120, 900.0, 120, accuracy = 12f, segment = 1) + walk(145..244, 2)

    @Test
    fun `a far fix alone between two holes is drawn on its neighbours' line, at its own time`() {
        val points = farFixBetweenHoles()
        val track = RobustTrackSmoother.smooth(points)

        val far = 100
        val expectedEast = eastOf(track, far - 1) + (eastOf(track, far + 1) - eastOf(track, far - 1)) * 21.0 / 46.0
        assertEquals(expectedEast, eastOf(track, far), 0.5)
        assertTrue("north ${northOf(track, far)}", abs(northOf(track, far)) < 5.0)
        assertEquals(SmoothingModel.MIN_WEIGHT, track.positionWeight[far], 0.0)
        assertEquals(null, track.headingDeg(far))
        // Storage is untouched, and the distance no longer counts an 1.8 km out-and-back.
        assertEquals(900.0, TEST_PLANE.northMeters(points[far].lat), 1e-6)
        val totals = SmoothedTotals.of(points, track)
        assertTrue("distance ${totals.distanceMeters}", abs(totals.distanceMeters - 1.3 * 244) < 30.0)
    }

    @Test
    fun `a far fix the next fix confirms is a detour, not an isolated fix`() {
        // Out 300 m east and on 300 m further: the joins are not longer than the bypass.
        val points = walk(0..99, 0) + fix(430.0, 0.0, 120, accuracy = 12f, segment = 1) + walk(560..659, 2)
        val track = RobustTrackSmoother.smooth(points)
        assertEquals(points[100].lon, track.lon[100], 0.0)
        assertEquals(points[100].lat, track.lat[100], 0.0)
    }

    @Test
    fun `a far fix within five times its reported accuracy is left as reported`() {
        // 140 m off with a 40 m accuracy: under 5 accuracies, so possibly sound.
        val points = walk(0..99, 0) + fix(1.3 * 120, 140.0, 120, accuracy = 40f, segment = 1) + walk(145..244, 2)
        val track = RobustTrackSmoother.smooth(points)
        assertEquals(points[100].lat, track.lat[100], 0.0)
    }

    /** A stop at the origin, a fix every 7 s (Doppler [speed]), then a lone fix 70 m north between two
     *  60 s holes, then the stop again. */
    private fun loneFixAtStop(speed: Float): List<TrackPointEntity> {
        val still = { seconds: IntProgression ->
            seconds.map { fix(2.0 * random.nextGaussian(), 2.0 * random.nextGaussian(), it, speed = speed) }
        }
        return still(0..140 step 7) + fix(0.0, 70.0, 200, speed = speed, accuracy = 12f) + still(260..400 step 7)
    }

    @Test
    fun `at a standstill a lone fix 70 m off is an isolated fix, while moving it is left as reported`() {
        val still = loneFixAtStop(0.1f)
        val stillTrack = RobustTrackSmoother.smooth(still)
        val lone = 21
        assertTrue("north ${northOf(stillTrack, lone)}", abs(northOf(stillTrack, lone)) < 5.0)
        // Inside a quiet stop ([StillStops]) the holes no longer cut it out of the run: the robust weight demotes it.
        assertTrue("weight ${stillTrack.positionWeight[lone]}", stillTrack.positionWeight[lone] < 0.1)

        // The same shape with a walking Doppler could be a real excursion: under 100 m, kept.
        val moving = loneFixAtStop(1.3f)
        assertEquals(moving[lone].lat, RobustTrackSmoother.smooth(moving).lat[lone], 0.0)
    }

    @Test
    fun `at a standstill three fixes out and back together are isolated too`() {
        val stop = { seconds: IntProgression ->
            seconds.map { fix(2.0 * random.nextGaussian(), 2.0 * random.nextGaussian(), it, speed = 0.1f) }
        }
        val excursion = (0..2).map { fix(3.0 * it, 80.0, 200 + 7 * it, speed = 0.1f, accuracy = 10f) }
        val points = stop(0..140 step 7) + excursion + stop(274..400 step 7)
        val track = RobustTrackSmoother.smooth(points)
        (21..23).forEach { assertTrue("north ${northOf(track, it)}", abs(northOf(track, it)) < 5.0) }
    }

    @Test
    fun `the live tail repositions the far fix once the next fix arrives, and not before`() {
        val points = farFixBetweenHoles()
        val pending = RobustTrackSmoother.smoothTail(points.subList(0, 101), 100)
        assertEquals(points[100].lat, pending.lat[0], 0.0)

        val full = RobustTrackSmoother.smooth(points)
        val tail = RobustTrackSmoother.smoothTail(points, 100)
        val gap = hypot(eastOf(tail, 0) - eastOf(full, 100), northOf(tail, 0) - northOf(full, 100))
        // The tail reads the neighbour before its window raw: off by that fix's own noise at most.
        assertTrue("tail is $gap m off the full smooth", gap < 5.0)
    }

    @Test
    fun `a segment break of a few seconds does not cut the run, so a fix alone between two breaks is smoothed`() {
        // Ultra precision: a 5 s and a 6 s delivery hole each start a segment (3 s rule); the lone fix
        // between them reads 25 m off.
        val points = walk(0..59, 0) + fix(1.3 * 65, 25.0, 65, segment = 1) + walk(72..130, 2)
        val track = RobustTrackSmoother.smooth(points)
        assertTrue("north ${northOf(track, 60)}", abs(northOf(track, 60)) < 6.0)
        assertTrue("weight ${track.positionWeight[60]}", track.positionWeight[60] < 0.2)
    }

    /** A receiver standing still for half an hour as the pre-0.21 recorder kept it: one fix every
     *  30-120 s, 6 m of noise, Doppler near 0 (or absent, or moving, per [speed]). */
    private fun sparseStop(speed: Float?): List<TrackPointEntity> {
        var second = 0
        return (0 until 25).map {
            second += 30 + random.nextInt(91)
            fix(6.0 * random.nextGaussian(), 6.0 * random.nextGaussian(), second, speed = speed, accuracy = 8f)
        }
    }

    private fun pathLength(
        points: List<TrackPointEntity>,
        lat: (Int) -> Double,
        lon: (Int) -> Double,
    ) = (1 until points.size).sumOf { Geo.haversineMeters(lat(it - 1), lon(it - 1), lat(it), lon(it)) }

    @Test
    fun `a sparse stop whose Doppler reads still collapses instead of drawing a cloud of jumps`() {
        val points = sparseStop(speed = 0.05f)
        val track = RobustTrackSmoother.smooth(points)
        val raw = pathLength(points, { points[it].lat }, { points[it].lon })
        val drawn = pathLength(points, { track.lat[it] }, { track.lon[it] })
        assertTrue("drawn $drawn m against raw $raw m", drawn < 0.15 * raw)
        (0 until track.size).forEach { assertTrue(hypot(eastOf(track, it), northOf(track, it)) < 6.0) }
    }

    @Test
    fun `a long gap stays a cut without a still Doppler at both ends`() {
        for (speed in listOf(null, 1.2f)) {
            val points = sparseStop(speed)
            val track = RobustTrackSmoother.smooth(points)
            (0 until track.size).forEach { assertEquals(points[it].lat, track.lat[it], 0.0) }
        }
    }

    @Test
    fun `a stationary gap across a chord past the bridge limit stays a cut`() {
        val near = (0..9).map { fix(3.0 * random.nextGaussian(), 3.0 * random.nextGaussian(), it, speed = 0f) }
        val far = (60..69).map { fix(40.0 + 3.0 * random.nextGaussian(), 3.0 * random.nextGaussian(), it, speed = 0f) }
        val track = RobustTrackSmoother.smooth(near + far)
        assertTrue("east ${eastOf(track, 9)}", eastOf(track, 9) < 8.0)
        assertTrue("east ${eastOf(track, 10)}", eastOf(track, 10) > 32.0)
    }

    @Test
    fun `the last two fixes of a run that jumped while the Doppler read still are demoted, not followed`() {
        // Standing still, then the last two fixes before a 40 s hole read 120 m north, at Doppler 0.
        val still = (0..2).map { fix(2.0 * random.nextGaussian(), 2.0 * random.nextGaussian(), it * 2, speed = 0f, accuracy = 8f) }
        val jumped = (3..4).map { fix(2.0 * random.nextGaussian(), 120.0, it * 2, speed = 0f, accuracy = 9f) }
        val after = (0..9).map { fix(80.0 + 1.3 * it, 0.0, 50 + it) }
        val track = RobustTrackSmoother.smooth(still + jumped + after)
        (3..4).forEach {
            assertTrue("weight ${track.positionWeight[it]}", track.positionWeight[it] < 0.05)
            assertTrue("north ${northOf(track, it)}", abs(northOf(track, it)) < 5.0)
        }
    }
}
