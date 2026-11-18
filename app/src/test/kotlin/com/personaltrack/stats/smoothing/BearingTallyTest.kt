package com.personaltrack.stats.smoothing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

class BearingTallyTest {
    /** A sound 1 s drive whose last 70 s of bearings are turned 90 degrees: a streak a 60 s window
     *  calls broken, the whole trip not. */
    private val points =
        generate(Scenario("car with a late bearing streak @1s", SyntheticRoutes.car, 420, 1, 0.5, 31L, outlierProbability = 0.0))
            .fixes.let { fixes ->
                fixes.mapIndexed { index, fix ->
                    if (index < fixes.size - STREAK_FIXES || fix.bearingDeg == null) {
                        fix
                    } else {
                        fix.copy(
                            bearingDeg = (fix.bearingDeg!! + 90f) % 360f,
                        )
                    }
                }
            }

    @Test
    fun `the tally counts the history once and keeps the trip's verdict`() {
        val tally = BearingTally()
        val windowStart = RobustTrackSmoother.tailWindowStart(points, points.size - 5)
        tally.advance(points, windowStart)
        val counts = tally.counts()
        tally.advance(points, windowStart)

        assertTrue("tested ${counts[0]}", counts[0] >= SmoothingModel.MIN_TESTED)
        assertTrue("history alone is sound: ${counts.toList()}", !BearingConsistency.isBroken(counts))
        assertEquals(counts.toList(), tally.counts().toList())
    }

    @Test
    fun `a live tail judged with the tally draws what the full smoothing draws`() {
        val from = points.size - 5
        val full = RobustTrackSmoother.smooth(points)
        val alone = RobustTrackSmoother.smoothTail(points, from)
        val carried = RobustTrackSmoother.smoothTail(points, from, BearingTally())

        fun offset(track: SmoothedTrack) =
            (0 until track.size).maxOf {
                hypot(
                    TEST_PLANE.eastMeters(track.lon[it]) - TEST_PLANE.eastMeters(full.lon[from + it]),
                    TEST_PLANE.northMeters(track.lat[it]) - TEST_PLANE.northMeters(full.lat[from + it]),
                )
            }
        assertTrue("carried ${offset(carried)} m, alone ${offset(alone)} m", offset(carried) < offset(alone))
    }

    private companion object {
        const val STREAK_FIXES = 70
    }
}
