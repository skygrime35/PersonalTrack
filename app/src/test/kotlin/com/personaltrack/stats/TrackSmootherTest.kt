package com.personaltrack.stats

import com.personaltrack.core.Geo
import com.personaltrack.data.db.TrackPointEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * Synthetic-track tests for the offline smoother. Noise is drawn from a fixed-seed
 * [java.util.Random]: what is asserted here is statistical (error reduction, corner fidelity, path
 * length), so a reproducible draw beats a hand-picked spike that would prove nothing about either.
 */
class TrackSmootherTest {
    private val baseLat = 45.0
    private val baseLon = 5.0
    private val metersPerLatDegree = 6_371_000.0 * PI / 180.0
    private val metersPerLonDegree = metersPerLatDegree * cos(baseLat * PI / 180.0)

    private fun point(
        eastMeters: Double,
        northMeters: Double,
        ts: Long,
        accuracy: Float? = 5f,
        segment: Int = 0,
    ) = TrackPointEntity(
        tripId = 1L,
        ts = ts,
        lat = baseLat + northMeters / metersPerLatDegree,
        lon = baseLon + eastMeters / metersPerLonDegree,
        accuracyMeters = accuracy,
        segment = segment,
    )

    private fun eastOf(point: TrackPointEntity) = (point.lon - baseLon) * metersPerLonDegree

    private fun northOf(point: TrackPointEntity) = (point.lat - baseLat) * metersPerLatDegree

    private fun pathLengthMeters(points: List<TrackPointEntity>) = Geo.pathLengthMeters(points.map { it.lat to it.lon })

    // --- Noise suppression on a straight line -------------------------------------------------

    @Test
    fun `on a noisy straight line the smoothed track is several times closer to the truth than the raw one`() {
        val sigma = 6.0
        val speed = 4.0
        val random = Random(31337)
        val truth = (0..200).map { speed * it }
        val raw =
            truth.mapIndexed {
                    index,
                    east,
                ->
                point(east + random.nextGaussian() * sigma, random.nextGaussian() * sigma, index * 1_000L, sigma.toFloat())
            }

        val smoothed = TrackSmoother.smooth(raw)

        val rawRms = rmsError(raw, truth)
        val smoothedRms = rmsError(smoothed, truth)
        assertTrue("raw RMS $rawRms, smoothed RMS $smoothedRms", smoothedRms < rawRms / 2.0)
    }

    @Test
    fun `smoothing shrinks the noisy path length toward the true one without dropping below it`() {
        val sigma = 6.0
        val speed = 4.0
        val random = Random(31337)
        val truth = (0..200).map { speed * it }
        val raw =
            truth.mapIndexed {
                    index,
                    east,
                ->
                point(east + random.nextGaussian() * sigma, random.nextGaussian() * sigma, index * 1_000L, sigma.toFloat())
            }

        val smoothed = TrackSmoother.smooth(raw)

        val trueLength = speed * 200
        val rawLength = pathLengthMeters(raw)
        val smoothedLength = pathLengthMeters(smoothed)
        // The raw sum is the random walk the anti-jitter machinery exists to fight: it must shrink...
        assertTrue("raw $rawLength, smoothed $smoothedLength", smoothedLength <= rawLength)
        // ...but smoothing must not become a length-eating simplification either.
        assertTrue("smoothed $smoothedLength, true $trueLength", smoothedLength >= trueLength)
    }

    // --- Corner fidelity ----------------------------------------------------------------------

    @Test
    fun `a right-angle turn is not cut by more than the noise it was measured through`() {
        val sigma = 5.0
        val speed = 5.0
        val legSteps = 30
        val random = Random(4242)
        val cornerEast = speed * legSteps
        val truth =
            (0..(2 * legSteps)).map { step ->
                if (step <= legSteps) speed * step to 0.0 else cornerEast to speed * (step - legSteps)
            }
        val raw =
            truth.mapIndexed { index, (east, north) ->
                point(east + random.nextGaussian() * sigma, north + random.nextGaussian() * sigma, index * 1_000L, sigma.toFloat())
            }

        val smoothed = TrackSmoother.smooth(raw)

        val worst =
            smoothed.maxOf { smoothedPoint ->
                val east = eastOf(smoothedPoint)
                val north = northOf(smoothedPoint)
                minOf(
                    distanceToSegment(east, north, 0.0, 0.0, cornerEast, 0.0),
                    distanceToSegment(east, north, cornerEast, 0.0, cornerEast, speed * legSteps),
                )
            }
        assertTrue("worst deviation from the true corner $worst (sigma $sigma)", worst <= sigma)
    }

    // --- Runs: segments and gaps --------------------------------------------------------------

    @Test
    fun `a gap over the horizon splits the track, so neither side is dragged toward the other`() {
        val random = Random(11)
        val before = (0..9).map { point(random.nextGaussian() * 4.0, random.nextGaussian() * 4.0, it * 1_000L) }
        // 60 s later and 5 km away: a tunnel exit, not motion the constant-velocity model may bridge.
        val after = (0..9).map { point(5_000.0 + random.nextGaussian() * 4.0, random.nextGaussian() * 4.0, 70_000L + it * 1_000L) }

        val smoothed = TrackSmoother.smooth(before + after)

        smoothed.take(10).forEach { assertTrue("east ${eastOf(it)}", abs(eastOf(it)) < 20.0) }
        smoothed.drop(10).forEach { assertTrue("east ${eastOf(it)}", abs(eastOf(it) - 5_000.0) < 20.0) }
    }

    @Test
    fun `smoothByTrip keeps two interleaved trips apart and preserves input order`() {
        val random = Random(13)
        // Two trips 1 km apart whose fixes interleave in time, the way TripDao.getAllPoints returns them.
        val tripOne = (0..9).map { point(it * 5.0 + random.nextGaussian() * 4.0, random.nextGaussian() * 4.0, it * 1_000L) }
        val tripTwo =
            (0..9).map {
                point(it * 5.0 + random.nextGaussian() * 4.0, 1_000.0 + random.nextGaussian() * 4.0, it * 1_000L + 500L).copy(tripId = 2L)
            }
        val mixed = tripOne.zip(tripTwo).flatMap { (a, b) -> listOf(a, b) }

        val smoothed = TrackSmoother.smoothByTrip(mixed)

        val expected = TrackSmoother.smooth(tripOne).zip(TrackSmoother.smooth(tripTwo)).flatMap { (a, b) -> listOf(a, b) }
        assertEquals(expected, smoothed)
        assertEquals(TrackSmoother.smooth(tripOne), TrackSmoother.smoothByTrip(tripOne))
    }

    @Test
    fun `a segment change splits the track even with no time gap at all`() {
        val random = Random(12)
        val before = (0..9).map { point(random.nextGaussian() * 4.0, random.nextGaussian() * 4.0, it * 1_000L, segment = 0) }
        val after =
            (0..9).map {
                point(
                    5_000.0 + random.nextGaussian() * 4.0,
                    random.nextGaussian() * 4.0,
                    10_000L + it * 1_000L,
                    segment = 1,
                )
            }

        val smoothed = TrackSmoother.smooth(before + after)

        smoothed.take(10).forEach { assertTrue("east ${eastOf(it)}", abs(eastOf(it)) < 20.0) }
        smoothed.drop(10).forEach { assertTrue("east ${eastOf(it)}", abs(eastOf(it) - 5_000.0) < 20.0) }
    }

    @Test
    fun `a run of fewer than three points is returned untouched, instance for instance`() {
        val run = (0..4).map { point(it * 10.0, 0.0, it * 1_000L) }
        // Two points alone after a gap: no interior to smooth, so they must come back as they went in.
        val tail = listOf(point(9_000.0, 0.0, 100_000L), point(9_010.0, 0.0, 101_000L))

        val smoothed = TrackSmoother.smooth(run + tail)

        assertSame(tail[0], smoothed[5])
        assertSame(tail[1], smoothed[6])
    }

    @Test
    fun `an input shorter than three points is returned as the very same list`() {
        val one = listOf(point(0.0, 0.0, 0L))
        val two = listOf(point(0.0, 0.0, 0L), point(10.0, 0.0, 1_000L))
        assertSame(one, TrackSmoother.smooth(one))
        assertSame(two, TrackSmoother.smooth(two))
    }

    // --- Everything else is left alone --------------------------------------------------------

    @Test
    fun `size, order and every non-positional field survive smoothing untouched`() {
        val random = Random(5)
        val raw =
            (0..30).map {
                point(it * 4.0 + random.nextGaussian() * 5.0, random.nextGaussian() * 5.0, it * 1_000L).copy(
                    id = it.toLong() + 1,
                    altitude = 100.0 + it,
                    speedMps = 4f,
                    verticalAccuracyMeters = 3f,
                    provider = "gps",
                )
            }

        val smoothed = TrackSmoother.smooth(raw)

        assertEquals(raw.size, smoothed.size)
        raw.indices.forEach { index ->
            assertEquals(raw[index].id, smoothed[index].id)
            assertEquals(raw[index].ts, smoothed[index].ts)
            assertEquals(raw[index].altitude, smoothed[index].altitude)
            assertEquals(raw[index].accuracyMeters, smoothed[index].accuracyMeters)
            assertEquals(raw[index].speedMps, smoothed[index].speedMps)
            assertEquals(raw[index].segment, smoothed[index].segment)
            assertEquals(raw[index].verticalAccuracyMeters, smoothed[index].verticalAccuracyMeters)
            assertEquals(raw[index].provider, smoothed[index].provider)
        }
    }

    @Test
    fun `a point with no stored accuracy is smoothed on the fallback rather than skipped`() {
        val random = Random(6)
        val raw = (0..30).map { point(it * 4.0 + random.nextGaussian() * 8.0, random.nextGaussian() * 8.0, it * 1_000L, accuracy = null) }

        val smoothed = TrackSmoother.smooth(raw)

        val truth = (0..30).map { it * 4.0 }
        assertTrue(rmsError(smoothed, truth) < rmsError(raw, truth))
    }

    @Test
    fun `duplicate timestamps do not produce a NaN position`() {
        val raw =
            listOf(
                point(0.0, 0.0, 1_000L),
                point(5.0, 0.0, 1_000L),
                point(10.0, 0.0, 1_000L),
                point(15.0, 0.0, 2_000L),
            )
        TrackSmoother.smooth(raw).forEach {
            assertTrue("lat ${it.lat}", it.lat.isFinite())
            assertTrue("lon ${it.lon}", it.lon.isFinite())
        }
    }

    @Test
    fun `a long track is smoothed in one pass without losing a single point`() {
        val random = Random(77)
        val raw = (0 until 20_000).map { point(it * 3.0 + random.nextGaussian() * 6.0, random.nextGaussian() * 6.0, it * 1_000L) }
        val smoothed = TrackSmoother.smooth(raw)
        assertEquals(raw.size, smoothed.size)
        assertTrue(smoothed.all { it.lat.isFinite() && it.lon.isFinite() })
    }

    private fun rmsError(
        points: List<TrackPointEntity>,
        trueEast: List<Double>,
    ): Double {
        var sum = 0.0
        points.forEachIndexed { index, point ->
            val error = hypot(eastOf(point) - trueEast[index], northOf(point))
            sum += error * error
        }
        return sqrt(sum / points.size)
    }

    private fun distanceToSegment(
        pointEast: Double,
        pointNorth: Double,
        fromEast: Double,
        fromNorth: Double,
        toEast: Double,
        toNorth: Double,
    ): Double {
        val dEast = toEast - fromEast
        val dNorth = toNorth - fromNorth
        val lengthSquared = dEast * dEast + dNorth * dNorth
        if (lengthSquared == 0.0) return hypot(pointEast - fromEast, pointNorth - fromNorth)
        val t = (((pointEast - fromEast) * dEast + (pointNorth - fromNorth) * dNorth) / lengthSquared).coerceIn(0.0, 1.0)
        return hypot(pointEast - (fromEast + t * dEast), pointNorth - (fromNorth + t * dNorth))
    }
}
