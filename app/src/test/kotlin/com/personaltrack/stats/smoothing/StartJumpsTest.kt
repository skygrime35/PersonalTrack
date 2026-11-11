package com.personaltrack.stats.smoothing

import com.personaltrack.data.db.TrackPointEntity
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

class StartJumpsTest {
    private fun fix(
        second: Int,
        east: Double,
        north: Double,
        accuracy: Float,
        speed: Float,
        segment: Int = 1,
    ) = TrackPointEntity(
        tripId = 1L,
        ts = BASE_TS + second * 1_000L,
        lat = TEST_PLANE.latFromNorth(north),
        lon = TEST_PLANE.lonFromEast(east),
        accuracyMeters = accuracy,
        speedMps = speed,
        speedAccuracyMps = 0.25f,
        segment = segment,
    )

    /**
     * A car pulling out at 1 Hz (owner field log, 2026-11-09; shapes only): parked, then 14 fixes moving east at 1.1-2 m/s
     * whose accuracy grows from 4 to 17 m, a fix 43 m north 1 s later under a 2.2 m/s reading, and the drive going on from
     * there, north to a road and east along it at 3-5 m/s.
     */
    private fun pullOut(jumpAt: Int = 14): List<TrackPointEntity> {
        val parked = (0 until 20).map { fix(it, 0.0, 0.0, 3f, 0.05f, segment = 0) }
        val start = (0 until jumpAt).map { fix(140 + it, 0.75 * it, 0.2 * it, 4f + minOf(it, 13), 1.1f + 0.06f * minOf(it, 13)) }
        val jumped = (0 until 5).map { fix(140 + jumpAt + it, 2.0 + it, 46.0 + 10.0 * it, 16f, 2.2f + 0.3f * it) }
        val road = (0 until 60).map { fix(140 + jumpAt + 5 + it, 7.0 + 4.5 * it, 90.0, 5f, 4.5f) }
        return parked + start + jumped + road
    }

    private fun offsetMeters(
        points: List<TrackPointEntity>,
        index: Int,
    ): Double {
        val track = RobustTrackSmoother.smooth(points)
        return hypot(
            TEST_PLANE.eastMeters(track.lon[index]) - TEST_PLANE.eastMeters(points[index].lon),
            TEST_PLANE.northMeters(track.lat[index]) - TEST_PLANE.northMeters(points[index].lat),
        )
    }

    @Test
    fun `a pull-out start is drawn where its fixes are, not dragged to the road after the jump`() {
        val points = pullOut()
        assertTrue(StartJumps.cuts(points, 34))
        for (index in 20 until 34) assertTrue("fix $index drawn ${offsetMeters(points, index)} m off", offsetMeters(points, index) < 10.0)
    }

    @Test
    fun `the same jump past the segment's first seconds does not cut the run`() {
        assertFalse(StartJumps.cuts(pullOut(jumpAt = 40), 60))
    }

    @Test
    fun `the same jump at a trip's first fixes, or at a segment starting away from the last stop, does not cut`() {
        assertFalse(StartJumps.cuts(pullOut().drop(20), 14))
        val elsewhere = pullOut().mapIndexed { i, p -> if (i < 20) fix(i, -40.0, 0.0, 3f, 0.05f, segment = 0) else p }
        assertFalse(StartJumps.cuts(elsewhere, 34))
    }

    @Test
    fun `a start of network fixes without speed jumping back to GNSS fixes does not cut`() {
        val points = pullOut().mapIndexed { i, p -> if (i in 20..33) p.copy(speedMps = null, speedAccuracyMps = null) else p }
        assertFalse(StartJumps.cuts(points, 34))
    }

    @Test
    fun `a jump under a frozen still reading does not cut`() {
        assertFalse(StartJumps.cuts(pullOut().mapIndexed { i, p -> if (i == 34) p.copy(speedMps = 0f) else p }, 34))
    }

    @Test
    fun `a step the readings and accuracies explain does not cut`() {
        val points = pullOut().mapIndexed { i, p -> if (i == 34) p.copy(accuracyMeters = 40f) else p }
        assertFalse(StartJumps.cuts(points, 34))
    }

    @Test
    fun `an excursion out and back is left to the run`() {
        val points = pullOut().mapIndexed { i, p -> if (i in 35..36) fix(140 + i - 20, 13.0, 3.0, 5f, 1.9f) else p }
        assertFalse(StartJumps.cuts(points, 34))
    }
}
