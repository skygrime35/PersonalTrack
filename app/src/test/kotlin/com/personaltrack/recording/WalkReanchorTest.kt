package com.personaltrack.recording

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A walk the positions show under a still Doppler re-anchors the auto-pause detector before a pause (the indoor walk-in). */
class WalkReanchorTest {
    private val metersPerLonDegree = 78_710.0

    private fun AutoPauseDetector.feed(
        eastMeters: Double,
        ts: Long,
    ): Boolean = onFix(45.0, 5.0 + eastMeters / metersPerLonDegree, ts, accuracyMeters = 3f, speedMps = 0.1f)

    /** 100 s at the stop, then a 40 s walk of 1 m/s at 3 s under a still Doppler, then the stop at its end. */
    private fun AutoPauseDetector.walkIn(): List<Boolean> =
        (0 until 34).map { feed(0.0, it * 3_000L) } +
            (1..14).map { feed(3.0 * it, 99_000L + it * 3_000L) } +
            (1..60).map { feed(42.0, 141_000L + it * 3_000L) }

    @Test
    fun `the pause comes two minutes after a walk under a still Doppler ends, not two minutes after it began`() {
        val paused = AutoPauseDetector().walkIn()
        // The walk spans 102-141 s: without the re-anchor the 120 s pause would fall inside it.
        assertFalse(paused.take(48).any { it })
        // Re-anchored up to the walk's end (141 s, index 47; windows reaching back into the walk for a few fixes more):
        // paused 120 s later, within the stop.
        val firstPaused = paused.indexOfFirst { it }
        assertTrue("paused at index $firstPaused", firstPaused in 48 + 40..48 + 48)
    }

    @Test
    fun `positions jittering in place under a still Doppler do not re-anchor`() {
        val detector = AutoPauseDetector()
        val paused = (0 until 60).map { detector.feed(if (it % 2 == 0) 0.0 else 6.0, it * 3_000L) }
        assertTrue(paused[41])
    }
}
