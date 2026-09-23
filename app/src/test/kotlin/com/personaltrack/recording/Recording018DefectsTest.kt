package com.personaltrack.recording

import com.personaltrack.stats.smoothing.Scenario
import com.personaltrack.stats.smoothing.SyntheticRoutes
import com.personaltrack.stats.smoothing.SyntheticTrack
import com.personaltrack.stats.smoothing.TEST_PLANE
import com.personaltrack.stats.smoothing.generate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max

/**
 * The three 0.18.0 recording defects `TODO.md` section 8 listed (audit finding 12), each replayed
 * through 0.20.0's recorder ([replayBaseline020], to show the defect is real in the replay) and
 * through the production 0.21 pipeline ([replayCurrent], to show it is gone). Ultra-precision (1 s),
 * where 0.18.0 was worst.
 */
class Recording018DefectsTest {
    private fun segments(result: ReplayResult) =
        1 + (1 until result.stored.size).count { result.stored[it].segment != result.stored[it - 1].segment }

    private fun distanceError(
        track: SyntheticTrack,
        result: ReplayResult,
    ) = (result.finalDistanceMeters - track.truthLength) / track.truthLength

    private fun movingError(
        track: SyntheticTrack,
        result: ReplayResult,
    ) = (result.finalMovingMillis - track.truthMovingMillis).toDouble() / track.truthMovingMillis

    @Test
    fun `a slow walk is no longer shredded into segments`() {
        val track = generate(Scenario("slow walk 0.8 m/s @1s", SyntheticRoutes.slow(SyntheticRoutes.walk), 1_200, 1, 0.25, 203L))
        val before = replayBaseline020(track.fixes, 1_000L, ultra = true)
        val after = replayCurrent(track.fixes, 1_000L)

        // 0.20.0: the escape hatch skipped every fix within 30 m of the auto-pause anchor, so each skip
        // run outlasted the 3 s break and the walk came out in dozens of pieces, most of its moving time
        // lost at the breaks (its distance survived here only through the long chords between them).
        assertTrue("0.20 segments ${segments(before)}", segments(before) > 20)
        assertTrue("0.20 moving time error ${movingError(track, before)}", movingError(track, before) < -0.5)
        assertEquals(1, segments(after))
        assertTrue("0.21 distance error ${distanceError(track, after)}", abs(distanceError(track, after)) < 0.03)
        assertTrue("0.21 moving time error ${movingError(track, after)}", abs(movingError(track, after)) < 0.05)
    }

    @Test
    fun `poor-accuracy driving no longer loses distance at segment breaks`() {
        val track = generate(Scenario("car, accuracy 12-42 m @1s", SyntheticRoutes.car, 600, 1, 0.5, 708L, sigmaRange = 8.0..28.0))
        val before = replayBaseline020(track.fixes, 1_000L, ultra = true)
        val after = replayCurrent(track.fixes, 1_000L)

        assertTrue("0.20 segments ${segments(before)}", segments(before) > 5)
        assertTrue("0.20 distance error ${distanceError(track, before)}", distanceError(track, before) < -0.3)
        assertEquals(1, segments(after))
        assertTrue("0.21 distance error ${distanceError(track, after)}", abs(distanceError(track, after)) < 0.03)
    }

    @Test
    fun `the live dot no longer freezes while accuracy is past the ceiling`() {
        val track = generate(Scenario("car, accuracy 12-42 m @1s", SyntheticRoutes.car, 600, 1, 0.5, 708L, sigmaRange = 8.0..28.0))
        val before = replayBaseline020(track.fixes, 1_000L, ultra = true)
        val after = replayCurrent(track.fixes, 1_000L)

        // 0.20.0 froze the dot on the last fix under 30 m while the car drove on.
        assertTrue("0.20 dot max ${dotMaxError(track, before)}", dotMaxError(track, before) > 300.0)
        // 0.21 shows every delivered fix: its error is the fix's own (multipath excursions included).
        assertTrue("0.21 dot max ${dotMaxError(track, after)}", dotMaxError(track, after) < 150.0)
    }

    @Test
    fun `past the 100 m ceiling the dot still follows a moving fix`() {
        val track = generate(Scenario("car @1s", SyntheticRoutes.car, 300, 1, 0.5, 506L))
        // A minute of cell-grade fixes (150 m) that are not stored, in the middle of the drive.
        val fixes = track.fixes.mapIndexed { i, fix -> if (i in 100 until 160) fix.copy(accuracyMeters = 150f) else fix }
        val after = replayCurrent(fixes, 1_000L)

        assertTrue(after.stored.none { (it.accuracyMeters ?: 0f) > 100f })
        val worst = (100 until 160).maxOf { dotError(track, after, it) }
        assertTrue("dot error during the episode $worst m", worst < 100.0)
    }

    private fun dotMaxError(
        track: SyntheticTrack,
        result: ReplayResult,
    ): Double {
        var worst = 0.0
        for (k in track.fixes.indices) {
            if (result.dotLat[k].isNaN()) continue
            worst = max(worst, dotError(track, result, k))
        }
        return worst
    }

    private fun dotError(
        track: SyntheticTrack,
        result: ReplayResult,
        k: Int,
    ) = hypot(TEST_PLANE.eastMeters(result.dotLon[k]) - track.truthEast[k], TEST_PLANE.northMeters(result.dotLat[k]) - track.truthNorth[k])
}
