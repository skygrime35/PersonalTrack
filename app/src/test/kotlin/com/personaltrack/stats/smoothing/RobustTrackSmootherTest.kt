package com.personaltrack.stats.smoothing

import com.personaltrack.core.Geo
import com.personaltrack.core.LocalPlane
import com.personaltrack.data.db.TrackPointEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

class RobustTrackSmootherTest {
    private fun fix(
        east: Double,
        north: Double,
        second: Int,
        accuracy: Float? = 5f,
        speed: Float? = null,
        bearing: Float? = null,
        segment: Int = 0,
    ) = TrackPointEntity(
        tripId = 1L,
        ts = BASE_TS + second * 1_000L,
        lat = TEST_PLANE.latFromNorth(north),
        lon = TEST_PLANE.lonFromEast(east),
        accuracyMeters = accuracy,
        speedMps = speed,
        speedAccuracyMps = speed?.let { 0.3f },
        bearingDeg = bearing,
        segment = segment,
    )

    private fun eastOf(
        track: SmoothedTrack,
        i: Int,
    ) = TEST_PLANE.eastMeters(track.lon[i])

    private fun northOf(
        track: SmoothedTrack,
        i: Int,
    ) = TEST_PLANE.northMeters(track.lat[i])

    /** Eastbound walk at 1.3 m/s with Doppler, 4 m white noise. */
    private fun noisyWalk(
        seconds: Int,
        seed: Long,
    ): List<TrackPointEntity> {
        val random = Random(seed)
        return (0 until seconds).map {
            val east = 1.3 * it + 4.0 * random.nextGaussian()
            val north = 4.0 * random.nextGaussian()
            fix(east, north, it, 6f, (1.3 + 0.3 * random.nextGaussian()).toFloat(), 90f)
        }
    }

    // --- Contract -----------------------------------------------------------------------------

    @Test
    fun `size, order and every other field survive, only lat, lon and the bearing are replaced`() {
        val raw = noisyWalk(40, 1L).mapIndexed { i, p -> p.copy(id = i + 1L, altitude = 100.0 + i, provider = "fused") }

        val track = RobustTrackSmoother.smooth(raw)
        val applied = track.applyTo(raw)

        assertEquals(raw.size, track.size)
        assertEquals(0, track.fromIndex)
        raw.indices.forEach { i ->
            assertEquals(raw[i].copy(lat = track.lat[i], lon = track.lon[i], bearingDeg = track.headingDeg(i)), applied[i])
            assertTrue(track.speedMps[i].isFinite() && track.positionWeight[i] > 0.0)
        }
    }

    @Test
    fun `the smoothed heading follows the direction of travel and is absent at a standstill`() {
        val noise = Random(3)
        val drive = (0 until 60).map { fix(10.0 * it + 3.0 * noise.nextGaussian(), 3.0 * noise.nextGaussian(), it, 5f, 10f, 90f) }
        val smoothed = RobustTrackSmoother.smooth(drive)
        (0 until 60).forEach { i ->
            val heading = requireNotNull(smoothed.headingDeg(i)) { "no heading at $i" }
            assertTrue("heading $heading at $i", abs(heading - 90f) < 5f)
        }
        val random = Random(4)
        val still =
            RobustTrackSmoother.smooth(
                (0 until 60).map { fix(3.0 * random.nextGaussian(), 3.0 * random.nextGaussian(), it, speed = 0.1f) },
            )
        (0 until 60).forEach { assertEquals(null, still.headingDeg(it)) }
    }

    @Test
    fun `empty, single-point and two-point inputs come back raw`() {
        assertEquals(0, RobustTrackSmoother.smooth(emptyList()).size)
        val two = listOf(fix(0.0, 0.0, 0, speed = 2f), fix(10.0, 0.0, 1))
        val track = RobustTrackSmoother.smooth(two)
        assertEquals(two[0].lat, track.lat[0], 0.0)
        assertEquals(two[1].lon, track.lon[1], 0.0)
        assertEquals(2.0, track.speedMps[0], 1e-6)
        assertEquals(0.0, track.speedMps[1], 0.0)
        assertTrue(track.applyTo(two)[1] === two[1])
    }

    @Test
    fun `a segment change or a gap over 15 s splits the track, so neither side is dragged`() {
        val random = Random(11)
        val before = (0..9).map { fix(random.nextGaussian() * 4.0, random.nextGaussian() * 4.0, it) }
        val sameTimeNewSegment = (10..19).map { fix(5_000.0 + random.nextGaussian() * 4.0, 0.0, it, segment = 1) }
        val afterGap = (60..69).map { fix(-5_000.0 + random.nextGaussian() * 4.0, 0.0, it, segment = 1) }

        val track = RobustTrackSmoother.smooth(before + sameTimeNewSegment + afterGap)

        (0..9).forEach { assertTrue("east ${eastOf(track, it)}", abs(eastOf(track, it)) < 20.0) }
        (10..19).forEach { assertTrue("east ${eastOf(track, it)}", abs(eastOf(track, it) - 5_000.0) < 20.0) }
        (20..29).forEach { assertTrue("east ${eastOf(track, it)}", abs(eastOf(track, it) + 5_000.0) < 20.0) }
    }

    @Test
    fun `duplicate and missing fields never produce a NaN`() {
        val raw =
            listOf(
                fix(0.0, 0.0, 1, accuracy = null),
                fix(5.0, 0.0, 1, accuracy = 0f, speed = 0f),
                fix(10.0, 0.0, 1, speed = Float.NaN, bearing = 90f),
                fix(15.0, 0.0, 2, speed = 5f, bearing = Float.NaN),
                fix(20.0, 0.0, 3, speed = 5f, bearing = 90f),
            )
        val track = RobustTrackSmoother.smooth(raw)
        (0 until track.size).forEach {
            assertTrue(track.lat[it].isFinite() && track.lon[it].isFinite() && track.speedMps[it].isFinite())
        }
    }

    // --- Robustness ---------------------------------------------------------------------------

    @Test
    fun `a multipath excursion is down-weighted instead of pulling the track toward it`() {
        val raw = noisyWalk(120, 2L).toMutableList()
        // Three consecutive fixes 60 m north, with an accuracy that is only mildly pessimistic.
        (60..62).forEach { raw[it] = raw[it].copy(lat = TEST_PLANE.latFromNorth(60.0), accuracyMeters = 12f) }

        val track = RobustTrackSmoother.smooth(raw)

        (60..62).forEach {
            assertTrue("weight ${track.positionWeight[it]}", track.positionWeight[it] < 0.2)
            assertTrue("pulled ${northOf(track, it)} m north", abs(northOf(track, it)) < 3.0)
        }
        val inlierWeight = (0 until 120).filter { it !in 60..62 }.map { track.positionWeight[it] }.average()
        assertTrue("inlier weight $inlierWeight", inlierWeight > 0.6)
    }

    @Test
    fun `a stationary receiver does not integrate its noise into drift`() {
        val random = Random(3)
        val raw =
            (0 until 180).map {
                val speed = hypot(0.3 * random.nextGaussian(), 0.3 * random.nextGaussian()).toFloat()
                fix(4.0 * random.nextGaussian(), 4.0 * random.nextGaussian(), it, 6f, speed, if (speed >= 0.5f) 45f else null)
            }

        val track = RobustTrackSmoother.smooth(raw)

        var drift = 0.0
        for (i in 1 until track.size) drift += hypot(eastOf(track, i) - eastOf(track, i - 1), northOf(track, i) - northOf(track, i - 1))
        // Summing the raw fixes gives ~900 m here; what is left is the fixes' own mean wander.
        assertTrue("drift $drift m over 3 min", drift < 10.0)
        (0 until track.size).forEach { assertTrue(hypot(eastOf(track, it), northOf(track, it)) < 3.0) }
    }

    @Test
    fun `a glitched Doppler reading is down-weighted instead of bending the track`() {
        val clean = noisyWalk(120, 9L)
        // Heading reversed at full walking pace: the kind of glitch a fused provider emits on a U-turn.
        val glitched = clean.mapIndexed { i, p -> if (i == 60) p.copy(bearingDeg = 270f) else p }

        val reference = RobustTrackSmoother.smooth(clean)
        val track = RobustTrackSmoother.smooth(glitched)

        (50..70).forEach { i ->
            val gap = hypot(eastOf(track, i) - eastOf(reference, i), northOf(track, i) - northOf(reference, i))
            assertTrue("point $i moved $gap m", gap < 0.5)
        }
    }

    @Test
    fun `a long diagonal drive keeps Doppler and positions consistent far from the run origin`() {
        // 90 min north-east at 30 m/s, one run: ends a degree of latitude from where the plane is anchored.
        val random = Random(10)
        var lat = 45.0
        var lon = 5.0
        val truth = ArrayList<Pair<Double, Double>>()
        val raw =
            (0 until 5_400).map { second ->
                truth += lat to lon
                val point =
                    TrackPointEntity(
                        tripId = 1L,
                        ts = BASE_TS + second * 1_000L,
                        lat = lat + 4.0 * random.nextGaussian() / LocalPlane.METERS_PER_LAT_DEGREE,
                        lon = lon + 4.0 * random.nextGaussian() / (LocalPlane.METERS_PER_LAT_DEGREE * cos(Math.toRadians(lat))),
                        accuracyMeters = 6f,
                        speedMps = (30.0 + 0.3 * random.nextGaussian()).toFloat(),
                        speedAccuracyMps = 0.3f,
                        bearingDeg = 45f,
                    )
                lat += 30.0 * cos(PI / 4) / LocalPlane.METERS_PER_LAT_DEGREE
                lon += 30.0 * sin(PI / 4) / (LocalPlane.METERS_PER_LAT_DEGREE * cos(Math.toRadians(lat)))
                point
            }

        val track = RobustTrackSmoother.smooth(raw)

        val errors = raw.indices.map { Geo.haversineMeters(track.lat[it], track.lon[it], truth[it].first, truth[it].second) }
        val end = rms(errors.takeLast(600))
        assertTrue("RMS 160 km down the road $end m", end < 2.5)
        // In plane units the speed would read ~30.3 m/s there: the east scale has drifted ~1.9 %.
        val endSpeed = track.speedMps.takeLast(600).average()
        assertEquals(30.0, endSpeed, 0.1)
    }

    // --- Turns --------------------------------------------------------------------------------

    /** Largest distance to the true path of the smoothed points (first) and of the raw fixes (second). */
    private fun maxDistancesToPath(scenario: Scenario): Pair<Double, Double> {
        val synthetic = generate(scenario)
        val track = RobustTrackSmoother.smooth(synthetic.fixes)
        val smoothed = (0 until track.size).maxOf { distanceToTruthPath(synthetic, eastOf(track, it), northOf(track, it)) }
        val raw =
            synthetic.fixes.maxOf { distanceToTruthPath(synthetic, TEST_PLANE.eastMeters(it.lon), TEST_PLANE.northMeters(it.lat)) }
        return smoothed to raw
    }

    private val cornerRoute = listOf(Straight(120.0, 5.0), Arc(5.0, 90.0, 4.0), Straight(200.0, 5.0))
    private val roundaboutRoute = listOf(Straight(200.0, 10.0), Arc(30.0, -270.0, 10.0), Straight(300.0, 10.0))

    /** White 4 m noise, no outliers: whatever deviation is left at the turn is the smoother's own. */
    private fun turnScenario(
        route: List<Piece>,
        interval: Int,
        seed: Long,
    ) = Scenario("turn", route, 60, interval, 0.3, seed, outlierProbability = 0.0, sigmaRange = 4.0..4.0, correlatedShare = 0.0)

    @Test
    fun `a right-angle corner is not cut by more than the local noise`() {
        val worst = (1L..4L).maxOf { maxDistancesToPath(turnScenario(cornerRoute, 1, it)).first }
        assertTrue("worst deviation from the true corner $worst m (sigma 4)", worst <= 4.0)
    }

    @Test
    fun `a 30 m roundabout at 10 m per second is not cut by more than the local noise`() {
        val worst = (1L..4L).maxOf { maxDistancesToPath(turnScenario(roundaboutRoute, 1, it)).first }
        assertTrue("worst deviation from the true roundabout $worst m (sigma 4)", worst <= 4.0)
    }

    @Test
    fun `at a 7 s cadence a turn is never drawn further off than the fixes themselves`() {
        listOf(cornerRoute, roundaboutRoute).forEach { route ->
            val runs = (1L..6L).map { maxDistancesToPath(turnScenario(route, 7, it)) }
            val smoothed = runs.maxOf { it.first }
            val raw = runs.maxOf { it.second }
            assertTrue("smoothed $smoothed m vs raw $raw m", smoothed <= raw)
        }
    }

    // --- Tail and distance --------------------------------------------------------------------

    @Test
    fun `smoothTail returns only the tail and stays within decimetres of the full smooth`() {
        val raw = generate(SmootherEvaluationTest.scenarios().first()).fixes
        val full = RobustTrackSmoother.smooth(raw)

        for (from in 100 until raw.size step 100) {
            val tail = RobustTrackSmoother.smoothTail(raw, from)
            assertEquals(from, tail.fromIndex)
            assertEquals(raw.size - from, tail.size)
            (0 until tail.size).forEach { i ->
                val gap = hypot(eastOf(tail, i) - eastOf(full, from + i), northOf(tail, i) - northOf(full, from + i))
                assertTrue("tail from $from, point $i differs by $gap m", gap < 0.6)
            }
        }
        assertEquals(30, RobustTrackSmoother.smoothTail(raw, raw.size - 30).applyTo(raw).size)
        assertEquals(0, RobustTrackSmoother.smoothTail(raw, raw.size).size)
    }

    @Test
    fun `smoothed distance is close to the truth where summing raw fixes is not`() {
        val raw = noisyWalk(600, 4L)
        val truth = 1.3 * 599

        val smoothed = SmoothedTotals.of(raw).distanceMeters
        // A new segment after a hole longer than a minute: the jump across it is not travelled distance.
        val split = raw.mapIndexed { i, p -> if (i >= 300) p.copy(segment = 1, ts = p.ts + 120_000L) else p }

        assertTrue("smoothed $smoothed vs truth $truth", abs(smoothed - truth) / truth < 0.03)
        val withoutJoin = SmoothedTotals.of(split).distanceMeters
        assertTrue("segment join counted: $withoutJoin vs $smoothed", withoutJoin < smoothed)
    }

    @Test
    fun `fixes without any Doppler still come out closer to the truth than raw`() {
        val random = Random(5)
        val raw = (0 until 300).map { fix(3.0 * it + 5.0 * random.nextGaussian(), 5.0 * random.nextGaussian(), it) }
        val track = RobustTrackSmoother.smooth(raw)
        val rawRms = rms(raw.indices.map { hypot(TEST_PLANE.eastMeters(raw[it].lon) - 3.0 * it, TEST_PLANE.northMeters(raw[it].lat)) })
        val smoothedRms = rms(raw.indices.map { hypot(eastOf(track, it) - 3.0 * it, northOf(track, it)) })
        assertTrue("raw $rawRms, smoothed $smoothedRms", smoothedRms < rawRms / 2.0)
    }

    @Test
    fun `ten thousand points are smoothed in linear time`() {
        val raw = noisyWalk(10_000, 6L)
        repeat(3) { RobustTrackSmoother.smooth(raw) }
        val timings =
            (0 until 5).map {
                val start = System.nanoTime()
                RobustTrackSmoother.smooth(raw)
                (System.nanoTime() - start) / 1e6
            }.sorted()
        println("RobustTrackSmoother 10k points: median ${timings[2]} ms, min ${timings[0]} ms")
        assertTrue("median ${timings[2]} ms", timings[2] < 1_000.0)
    }

    private fun rms(errors: List<Double>) = sqrt(errors.sumOf { it * it } / errors.size)
}
