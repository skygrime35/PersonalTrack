package com.personaltrack.recording

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoPauseDetectorTest {
    private val detector = AutoPauseDetector(driftThresholdMeters = 15.0, pauseAfterMillis = 120_000L)

    @Test
    fun `first fix is never paused`() {
        assertFalse(detector.onFix(45.0, 5.0, 0L))
    }

    @Test
    fun `stays not paused while under the duration threshold`() {
        detector.onFix(45.0, 5.0, 0L)
        // Same spot, only 90s elapsed: below the 2 min threshold.
        assertFalse(detector.onFix(45.0, 5.0, 90_000L))
    }

    @Test
    fun `enters pause once stationary for at least the threshold duration`() {
        detector.onFix(45.0, 5.0, 0L)
        detector.onFix(45.0, 5.00001, 60_000L)
        assertTrue(detector.onFix(45.0, 5.00001, 120_001L))
    }

    @Test
    fun `resumes immediately once drift exceeds the threshold`() {
        detector.onFix(45.0, 5.0, 0L)
        assertTrue(detector.onFix(45.0, 5.0, 130_000L))
        // ~1.1 km east: well past the 15 m drift threshold.
        assertFalse(detector.onFix(45.0, 5.01, 131_000L))
    }

    @Test
    fun `small drift under threshold does not reset the pause`() {
        detector.onFix(45.0, 5.0, 0L)
        assertTrue(detector.onFix(45.0, 5.0, 120_000L))
        // ~1 m drift: still within threshold, stays paused.
        assertTrue(detector.onFix(45.00001, 5.0, 121_000L))
    }

    @Test
    fun `reset clears the anchor so the next fix is not paused`() {
        detector.onFix(45.0, 5.0, 0L)
        detector.onFix(45.0, 5.0, 130_000L)
        detector.reset()
        assertFalse(detector.isPaused)
        assertFalse(detector.onFix(45.0, 5.0, 130_001L))
    }
}
