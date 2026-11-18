package com.personaltrack.stats.smoothing

import com.personaltrack.data.db.TrackPointEntity
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Departures whose first bearings are the fused provider's placeholder ([FakeBearing]): the owner's 2026-11-17 car-park
 * exit at 3 s (shapes only, no real coordinate), and the real headings the rule must leave alone.
 */
class PlaceholderDepartureTest {
    private fun fix(
        second: Int,
        east: Double,
        north: Double,
        accuracy: Float,
        speed: Float?,
        bearing: Float?,
    ) = TrackPointEntity(
        tripId = 1L,
        ts = BASE_TS + second * 1_000L,
        lat = TEST_PLANE.latFromNorth(north),
        lon = TEST_PLANE.lonFromEast(east),
        accuracyMeters = accuracy,
        speedMps = speed,
        speedAccuracyMps = speed?.let { 0.25f },
        bearingDeg = bearing,
    )

    /** Ten parked fixes 3 s apart at the origin, readings still and without bearing. */
    private val parked = (0 until 10).map { fix(3 * it, 0.0, 0.0, 3f, 0.05f, null) }

    /**
     * A car leaving its bay north at 6 m/s for 80 m, then east along a street: the first two moving fixes read 90.3 then
     * 95.3 (the placeholder and its drift), the second fix pulled 12 m east as the provider integrated that velocity
     * (22 m accuracy); the next readings point north, then east after the corner.
     */
    private fun carParkExit(
        opener: Float = 90.3f,
        next: Float = 95.3f,
    ): Pair<List<TrackPointEntity>, List<Pair<Double, Double>>> {
        val moving =
            listOf(
                fix(30, -2.0, 14.0, 10f, 6f, opener),
                fix(33, 12.0, 30.0, 22f, 5.5f, next),
                fix(36, -3.0, 58.0, 19f, 5f, 4f),
                fix(39, -2.0, 74.0, 12f, 5f, 2f),
                fix(42, 10.0, 81.0, 5f, 5f, 80f),
            ) + (0 until 10).map { fix(45 + 3 * it, 28.0 + 18.0 * it, 80.0 + (it % 2), 2.5f, 6f, 88f + (it % 3) * 2) }
        return (parked + moving) to listOf(0.0 to 0.0, 0.0 to 80.0, 220.0 to 80.0)
    }

    /** A straight departure along [headingDeg] at [speed] m/s from the origin, [count] fixes every [step] s, every reading
     *  along the heading but the first [openerReadings] ones, which read [opener] (the real heading when it is null). */
    private fun straightDeparture(
        headingDeg: Double,
        speed: Double,
        step: Int,
        count: Int,
        opener: Float? = null,
        openerReadings: Int = 1,
    ): Pair<List<TrackPointEntity>, List<Pair<Double, Double>>> {
        val radians = Math.toRadians(headingDeg)
        val moving =
            (1..count).map {
                val along = speed * step * it
                val wobble = if (it % 2 == 0) 1.0 else -1.0
                val bearing = if (it <= openerReadings && opener != null) opener else (headingDeg + wobble).toFloat()
                fix(27 + step * it, along * sin(radians) + wobble, along * cos(radians), 4f, speed.toFloat(), bearing)
            }
        val end = speed * step * (count + 1)
        return (parked + moving) to listOf(0.0 to 0.0, end * sin(radians) to end * cos(radians))
    }

    /** Largest distance from a drawn moving point to the [truth] polyline. */
    private fun worstOffset(
        points: List<TrackPointEntity>,
        truth: List<Pair<Double, Double>>,
    ): Double {
        val track = RobustTrackSmoother.smooth(points)
        return (parked.size until points.size).maxOf { i ->
            val e = TEST_PLANE.eastMeters(track.lon[i])
            val n = TEST_PLANE.northMeters(track.lat[i])
            truth.zipWithNext().minOf { (a, b) -> segmentDistance(e, n, a, b) }
        }
    }

    private fun segmentDistance(
        e: Double,
        n: Double,
        a: Pair<Double, Double>,
        b: Pair<Double, Double>,
    ): Double {
        val de = b.first - a.first
        val dn = b.second - a.second
        val t = max(0.0, min(1.0, ((e - a.first) * de + (n - a.second) * dn) / (de * de + dn * dn)))
        return hypot(e - a.first - t * de, n - a.second - t * dn)
    }

    @Test
    fun `a car-park exit whose first bearings are the placeholder is drawn along its path, not across the corner`() {
        // Before the placeholder chain rule: 15.1 m off, the corner cut across.
        val (points, truth) = carParkExit()
        assertTrue(FakeBearing.isFake(points, 10) && FakeBearing.isFake(points, 11))
        val offset = worstOffset(points, truth)
        assertTrue("drawn $offset m off the exit", offset < 6.0)
        val north = worstOffset(carParkExit(opener = 2f, next = 3f).first, truth)
        assertTrue("drawn $offset m off against $north m with real northward first bearings", offset < north + 1.0)
    }

    @Test
    fun `a diagonal departure keeps its bearings and its line`() {
        val (points, truth) = straightDeparture(45.0, 6.0, 3, 12)
        assertFalse((points.indices).any { FakeBearing.isFake(points, it) })
        val offset = worstOffset(points, truth)
        assertTrue("drawn $offset m off", offset < 2.0)
    }

    @Test
    fun `a straight eastward pull-away whose first readings sit on 90 loses only their direction`() {
        val (points, truth) = straightDeparture(90.0, 6.0, 3, 12, opener = 90.2f, openerReadings = 3)
        assertTrue(FakeBearing.isFake(points, 10))
        val offset = worstOffset(points, truth)
        assertTrue("drawn $offset m off", offset < 2.0)
    }

    @Test
    fun `a walk turning east at 1 Hz whose first eastward reading sits on 90 keeps its corner`() {
        val north = (1..20).map { fix(27 + it, 0.0, 1.3 * it, 4f, 1.3f, if (it % 2 == 0) 1f else 359f) }
        val turn = fix(48, 0.0, 26.0, 4f, 1.3f, null)
        val east = (1..20).map { fix(48 + it, 1.3 * it, 26.0, 4f, 1.3f, if (it == 1) 90.1f else 89f + (it % 3)) }
        val points = parked + north + turn + east
        assertTrue(FakeBearing.isFake(points, parked.size + 21))
        val offset = worstOffset(points, listOf(0.0 to 0.0, 0.0 to 26.0, 26.0 to 26.0))
        assertTrue("drawn $offset m off", offset < 3.0)
    }
}
