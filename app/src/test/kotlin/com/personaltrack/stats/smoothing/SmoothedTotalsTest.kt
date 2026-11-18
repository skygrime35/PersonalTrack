package com.personaltrack.stats.smoothing

import com.personaltrack.data.db.TrackPointEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.abs
import kotlin.math.hypot

class SmoothedTotalsTest {
    private fun point(
        east: Double,
        second: Int,
        north: Double = 0.0,
        segment: Int = 0,
        speed: Float? = null,
        tripId: Long = 1L,
    ) = TrackPointEntity(
        tripId = tripId,
        ts = BASE_TS + second * 1_000L,
        lat = TEST_PLANE.latFromNorth(north),
        lon = TEST_PLANE.lonFromEast(east),
        accuracyMeters = 5f,
        speedMps = speed,
        speedAccuracyMps = speed?.let { 0.3f },
        segment = segment,
    )

    @Test
    fun `a segment change within a minute counts its straight line, beyond a minute nothing`() {
        val short = listOf(point(0.0, 0), point(10.0, 7), point(50.0, 67, segment = 1), point(60.0, 74, segment = 1))
        val long = listOf(point(0.0, 0), point(10.0, 7), point(50.0, 68, segment = 1), point(60.0, 75, segment = 1))
        assertEquals(60.0, SmoothedTotals.of(short).distanceMeters, 0.1)
        assertEquals(20.0, SmoothedTotals.of(long).distanceMeters, 0.1)
        assertEquals(74_000L, SmoothedTotals.of(short).movingTimeMillis)
        assertEquals(14_000L, SmoothedTotals.of(long).movingTimeMillis)
    }

    @Test
    fun `moving time needs the smoothed geometry to move at walking pace, when Doppler is stored`() {
        val random = Random(8L)
        val walk = (0 until 100).map { point(1.2 * it + 3.0 * random.nextGaussian(), it, 3.0 * random.nextGaussian(), speed = 1.2f) }
        val stop = (100 until 200).map { point(1.2 * 99 + 3.0 * random.nextGaussian(), it, 3.0 * random.nextGaussian(), speed = 0.05f) }
        val moving = SmoothedTotals.of(walk + stop).movingTimeMillis
        assertTrue("moving $moving", abs(moving - 99_000L) <= 4_000L)
    }

    @Test
    fun `a stop the Doppler reports still for 15 s counts no distance, a 10 s dip of a walking Doppler does`() {
        fun trip(
            dipSeconds: Int,
            walking: Boolean,
        ): List<TrackPointEntity> =
            (0 until 60).map { second ->
                val dip = second in 20 until 20 + dipSeconds
                val east = if (walking || second < 20) 1.3 * second else 1.3 * (20 + maxOf(0, second - 20 - dipSeconds))
                point(east, second, speed = if (dip) 0.07f else 1.3f)
            }
        // The smoother itself slows the line through a dip: the walk keeps about 95 % of its length.
        assertEquals(1.3 * 59, SmoothedTotals.of(trip(10, walking = true)).distanceMeters, 5.0)
        // A 30 s stop whose fixes stand still: its jitter counts nothing.
        assertEquals(1.3 * 29, SmoothedTotals.of(trip(30, walking = false)).distanceMeters, 3.0)
        // A 30 s still Doppler while the fixes walk on straight at 1.3 m/s: a walk the positions show (PositionWalks), counted.
        assertEquals(1.3 * 59, SmoothedTotals.of(trip(30, walking = true)).distanceMeters, 5.0)
    }

    @Test
    fun `a resting pair is no moving time however far the smoothed line moved over it`() {
        val a = point(0.0, 0, speed = 0.07f)
        val b = point(0.0, 1, speed = 0.07f)
        assertEquals(1_000L, SmoothedTotals.pairMovingMillis(a, b, 1.0, resting = false, 1.0, 1.0, dopplerKnown = true))
        assertEquals(0L, SmoothedTotals.pairMovingMillis(a, b, 1.0, resting = true, 1.0, 1.0, dopplerKnown = true))
    }

    @Test
    fun `a moving pair at a stop edge counts half its time, from the driving speed only`() {
        val a = point(0.0, 0, speed = 0.1f)
        val b = point(0.0, 3, speed = 4.0f)
        assertEquals(1_500L, SmoothedTotals.pairMovingMillis(a, b, 6.0, resting = false, 0.1, 4.0, dopplerKnown = true))
        assertEquals(
            1_500L,
            SmoothedTotals.pairMovingMillis(b, a.copy(ts = b.ts + 3_000L), 6.0, resting = false, 4.0, 0.1, dopplerKnown = true),
        )
        // A walker setting off (1.3 m/s) and a pair moving throughout keep their full time.
        assertEquals(3_000L, SmoothedTotals.pairMovingMillis(a, b, 2.0, resting = false, 0.1, 1.3, dopplerKnown = true))
        assertEquals(3_000L, SmoothedTotals.pairMovingMillis(a, b, 12.0, resting = false, 3.0, 4.0, dopplerKnown = true))
    }

    @Test
    fun `resting pairs need dense pairs with a Doppler under the still bound at both ends`() {
        val dense = (0 until 40).map { point(0.0, it, speed = 0.07f) }
        assertTrue(SmoothedTotals.restingPairs(dense, 0).drop(1).all { it })
        val sparse = (0 until 40).map { point(0.0, it * 7, speed = 0.07f) }
        assertTrue(SmoothedTotals.restingPairs(sparse, 0).none { it })
        val unknown = (0 until 40).map { point(0.0, it) }
        assertTrue(SmoothedTotals.restingPairs(unknown, 0).none { it })
    }

    @Test
    fun `a fix without speed inside a dense still run does not break it`() {
        val points = (0 until 40).map { point(0.0, it, speed = if (it == 20) null else 0.07f) }
        assertTrue(SmoothedTotals.restingPairs(points, 0).drop(1).all { it })
    }

    @Test
    fun `a pair touching a fix without speed is judged on the geometry once the trip carries Doppler`() {
        val standing = (0 until 30).map { point(0.0, it * 3, speed = if (it % 5 == 2) null else 0.07f) }
        assertEquals(0L, SmoothedTotals.of(standing).movingTimeMillis)
    }

    @Test
    fun `without Doppler, every gap up to a minute is moving time`() {
        val points = (0 until 50).map { point(0.0, it * 2) }
        assertEquals(98_000L, SmoothedTotals.of(points).movingTimeMillis)
    }

    @Test
    fun `a precomputed smoothing gives the same totals`() {
        val random = Random(9L)
        val points = (0 until 300).map { point(1.3 * it + 4.0 * random.nextGaussian(), it, 4.0 * random.nextGaussian(), speed = 1.3f) }
        assertEquals(SmoothedTotals.of(points), SmoothedTotals.of(points, RobustTrackSmoother.smooth(points)))
    }

    @Test
    fun `tripwise smoothing keeps trips apart and input order, and each trip's totals are its own`() {
        val random = Random(10L)
        val one = (0 until 60).map { point(1.3 * it + 3.0 * random.nextGaussian(), it, speed = 1.3f, tripId = 1L) }
        val two = (0 until 60).map { point(500.0 + 1.3 * it + 3.0 * random.nextGaussian(), it, speed = 1.3f, tripId = 2L) }
        val mixed = one.zip(two).flatMap { (a, b) -> listOf(a, b) }
        val smoothing = TripwiseSmoothing(mixed)

        val drawn = smoothing.smoothedPoints()
        assertEquals(mixed.map { it.ts to it.tripId }, drawn.map { it.ts to it.tripId })
        assertEquals(RobustTrackSmoother.smooth(one).applyTo(one), drawn.filter { it.tripId == 1L })
        assertEquals(SmoothedTotals.of(two), smoothing.totals(2L))
        assertEquals(TripTotals.ZERO, smoothing.totals(3L))
    }

    @Test
    fun `an isolated corrupted fix does not drag the smoothed track`() {
        val random = Random(11L)
        val raw = (0 until 200).map { point(1.3 * it + 3.0 * random.nextGaussian(), it, 3.0 * random.nextGaussian(), speed = 1.3f) }
        val glitched = raw.toMutableList().also { it[100] = it[100].copy(lat = TEST_PLANE.latFromNorth(2_000.0)) }
        val track = RobustTrackSmoother.smooth(glitched)
        val worst = (95..105).maxOf { hypot(TEST_PLANE.eastMeters(track.lon[it]) - 1.3 * it, TEST_PLANE.northMeters(track.lat[it])) }
        assertTrue("worst error near the glitch $worst m", worst < 8.0)
        val distance = SmoothedTotals.of(glitched).distanceMeters
        assertTrue("distance $distance", abs(distance - 1.3 * 199) / (1.3 * 199) < 0.05)
    }

    @Test
    fun `a pair the map curves is measured along its curve, without headings along its chord`() {
        // A quarter of a 100 m circle centred on the origin, driven clockwise from north to east of it.
        val a = point(0.0, 0, north = 100.0, speed = 15f)
        val b = point(100.0, 10, north = 0.0, speed = 15f)
        val chord = SmoothedTotals.pairDistanceMeters(a, a.lat, a.lon, b, b.lat, b.lon)
        val curve = SmoothedTotals.pairDistanceMeters(a, a.lat, a.lon, 90f, b, b.lat, b.lon, 180f)

        assertEquals(100.0 * Math.sqrt(2.0), chord, 0.2)
        assertEquals(100.0 * Math.PI / 2.0, curve, 1.0)
        assertEquals(chord, SmoothedTotals.pairDistanceMeters(a, a.lat, a.lon, null, b, b.lat, b.lon, 180f), 1e-9)
    }
}
