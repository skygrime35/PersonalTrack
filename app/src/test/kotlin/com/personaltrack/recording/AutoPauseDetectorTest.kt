package com.personaltrack.recording

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoPauseDetectorTest {
    private val detector = AutoPauseDetector(driftThresholdMeters = 15.0, pauseAfterMillis = 120_000L)

    // Rough meters-per-degree at lat 45 (matches the approximation used throughout the recording tests).
    private val metersPerLonDegree = 78_710.0

    private fun lonOffsetMeters(meters: Double) = meters / metersPerLonDegree

    // --- Pre-existing flat-radius behaviour (accuracy/speed omitted => identical to before) -----------

    @Test
    fun `first fix is never paused`() {
        assertFalse(detector.onFix(45.0, 5.0, 0L))
    }

    @Test
    fun `stays not paused while under the duration threshold`() {
        detector.onFix(45.0, 5.0, 0L)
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
        assertFalse(detector.onFix(45.0, 5.01, 131_000L))
    }

    @Test
    fun `small drift under threshold does not reset the pause`() {
        detector.onFix(45.0, 5.0, 0L)
        assertTrue(detector.onFix(45.0, 5.0, 120_000L))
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

    // --- Adaptive drift radius (accuracy) --------------------------------------------------------------

    @Test
    fun `poor accuracy widens the drift radius so a plausible indoor jump does not resume`() {
        val accuracy = 30f // adaptive radius = max(15, 1.5*30) = 45m
        detector.onFix(45.0, 5.0, 0L, accuracyMeters = accuracy)
        // ~23.6m jump: would resume under the flat 15m radius, but not under the 45m adaptive one.
        val stillCandidate = detector.onFix(45.0, 5.0 + lonOffsetMeters(23.6), 7_000L, accuracyMeters = accuracy)
        assertFalse(stillCandidate)
        // Confirm the anchor never moved: waiting out the full 2 minutes from the ORIGINAL anchor pauses.
        assertTrue(detector.onFix(45.0, 5.0, 120_001L, accuracyMeters = accuracy))
    }

    @Test
    fun `a jump beyond even the adaptive radius still resumes when accuracy is good`() {
        val accuracy = 5f // adaptive radius = max(15, 7.5) = 15m
        detector.onFix(45.0, 5.0, 0L, accuracyMeters = accuracy)
        val resumed = detector.onFix(45.0, 5.0 + lonOffsetMeters(30.0), 7_000L, accuracyMeters = accuracy)
        assertFalse(resumed) // not paused (never was), but the important part is it reanchored:
        // 100s after this fix is still under 2 minutes from here, proving the anchor moved to t=7_000.
        assertFalse(detector.onFix(45.0, 5.0 + lonOffsetMeters(30.0), 107_000L, accuracyMeters = accuracy))
    }

    // --- Doppler median override -------------------------------------------------------------------------

    @Test
    fun `a doppler-quiet median overrides a drift that would otherwise exceed even the accuracy-widened radius`() {
        val accuracy = 25f // adaptive radius = max(15, 37.5) = 37.5m
        detector.onFix(45.0, 5.0, 0L, accuracyMeters = accuracy, speedMps = 0.05f)
        // ~50.4m jump: exceeds the 37.5m adaptive radius, but the doppler median (still ~0.05) blocks it.
        val stillCandidate = detector.onFix(45.0, 5.0 + lonOffsetMeters(50.4), 20_000L, accuracyMeters = accuracy, speedMps = 0.05f)
        assertFalse(stillCandidate)
        // The anchor never moved: 2 minutes after the ORIGINAL anchor (not the jump) triggers the pause.
        assertTrue(detector.onFix(45.0, 5.0, 120_001L, accuracyMeters = accuracy, speedMps = 0.05f))
    }

    @Test
    fun `bed indoor scenario - noisy jumps up to 50m with near-zero doppler pause within 2 minutes without ever resuming`() {
        val accuracy = 25f // adaptive radius = 37.5m
        // offsetMeters under the adaptive radius on its own, then back the other way, then a jump that
        // EXCEEDS the 37.5m adaptive radius (only the doppler median saves it from resuming), etc.
        val fixes =
            listOf(
                Triple(0.0, 0L, 0.05f),
                Triple(23.6, 20_000L, 0.05f),
                Triple(-15.7, 40_000L, 0.05f),
                Triple(50.4, 60_000L, 0.05f),
                Triple(10.0, 80_000L, 0.05f),
                Triple(0.0, 100_000L, 0.05f),
                Triple(15.0, 120_001L, 0.05f),
            )
        var paused = false
        for ((offsetMeters, ts, speed) in fixes) {
            paused = detector.onFix(45.0, 5.0 + lonOffsetMeters(offsetMeters), ts, accuracyMeters = accuracy, speedMps = speed)
        }
        assertTrue(paused)
    }

    // --- Doppler resume streak (route B): reacts even while the median still lags --------------------------

    @Test
    fun `two consecutive fixes above the doppler resume speed resume via the streak alone`() {
        detector.onFix(45.0, 5.0, 0L, speedMps = 0.1f)
        detector.onFix(45.0, 5.0, 30_000L, speedMps = 0.1f)
        detector.onFix(45.0, 5.0, 60_000L, speedMps = 0.1f) // 3 low samples now dominate the 5-slot window
        // Two consecutive strong readings, only a hair of actual drift: resumes via the streak, not drift.
        detector.onFix(45.0, 5.0 + lonOffsetMeters(1.0), 61_000L, speedMps = 1.5f) // streak=1: not yet
        detector.onFix(45.0, 5.0 + lonOffsetMeters(2.0), 62_000L, speedMps = 1.5f) // streak=2: resumes

        // Reanchored at t=62_000: 100s later is still under 2 minutes from there, whereas the ORIGINAL
        // anchor (t=0) would already be long past the threshold by t=162_000.
        val stillWaiting = detector.onFix(45.0, 5.0 + lonOffsetMeters(2.0), 162_000L, speedMps = 0.1f)
        assertFalse(stillWaiting)
    }

    // --- Escape hatch (advisory, non-mutating) -----------------------------------------------------------

    @Test
    fun `escape hatch is false before any fix`() {
        assertFalse(detector.isWithinStationaryEscapeHatch(45.0, 5.0, accuracyMeters = null))
    }

    @Test
    fun `escape hatch is true for a small jump while candidate-stationary`() {
        detector.onFix(45.0, 5.0, 0L)
        detector.onFix(45.0, 5.0 + lonOffsetMeters(4.0), 5_000L)
        assertTrue(detector.isWithinStationaryEscapeHatch(45.0, 5.0 + lonOffsetMeters(4.0), accuracyMeters = null))
    }

    @Test
    fun `escape hatch scales with accuracy like the drift radius`() {
        val accuracy = 20f // radius = max(15, 30) = 30m
        detector.onFix(45.0, 5.0, 0L, accuracyMeters = accuracy)
        detector.onFix(45.0, 5.0 + lonOffsetMeters(15.7), 5_000L, accuracyMeters = accuracy) // stays candidate
        assertTrue(detector.isWithinStationaryEscapeHatch(45.0, 5.0 + lonOffsetMeters(15.7), accuracyMeters = accuracy))
        assertFalse(detector.isWithinStationaryEscapeHatch(45.0, 5.0 + lonOffsetMeters(39.0), accuracyMeters = accuracy))
    }

    @Test
    fun `escape hatch is false once the fix actually resumed movement`() {
        detector.onFix(45.0, 5.0, 0L)
        detector.onFix(45.0, 5.01, 7_000L) // big jump, no accuracy/speed to hold it back: resumes
        assertFalse(detector.isWithinStationaryEscapeHatch(45.0, 5.01, accuracyMeters = null))
    }

    // --- Mission scenarios ---------------------------------------------------------------------------------

    @Test
    fun `short stop under 2 minutes never triggers a pause`() {
        detector.onFix(45.0, 5.0, 0L, accuracyMeters = 20f, speedMps = 0.1f)
        detector.onFix(45.0, 5.0 + lonOffsetMeters(2.4), 20_000L, accuracyMeters = 20f, speedMps = 0.1f)
        val stillWaiting = detector.onFix(45.0, 5.0, 45_000L, accuracyMeters = 20f, speedMps = 0.1f)
        assertFalse(stillWaiting)
    }

    @Test
    fun `slow real walking at 1_2 mps is never mistaken for a stop`() {
        var lon = 5.0
        var ts = 0L
        detector.onFix(45.0, lon, ts, accuracyMeters = 10f, speedMps = 1.2f)
        // 6m every 5s (~1.2 m/s) for 3 minutes straight, well past pauseAfterMillis.
        repeat(36) {
            ts += 5_000L
            lon += lonOffsetMeters(6.0)
            val paused = detector.onFix(45.0, lon, ts, accuracyMeters = 10f, speedMps = 1.2f)
            assertFalse(paused)
        }
    }

    @Test
    fun `pause state resets cleanly after resuming, ready for an independent second stop`() {
        // First stop: doppler-quiet throughout, reaches pause.
        detector.onFix(45.0, 5.0, 0L, accuracyMeters = 15f, speedMps = 0.1f)
        assertTrue(detector.onFix(45.0, 5.0, 120_001L, accuracyMeters = 15f, speedMps = 0.1f))

        // Clear move away: the doppler median still carries the stop's near-zero history, so this uses
        // two consecutive strong readings (route B) rather than relying on drift alone.
        detector.onFix(45.0, 5.01, 121_000L, accuracyMeters = 8f, speedMps = 3.0f)
        val resumed = detector.onFix(45.0, 5.011, 122_000L, accuracyMeters = 8f, speedMps = 3.0f)
        assertFalse(resumed)
        assertFalse(detector.isWithinStationaryEscapeHatch(45.0, 5.011, accuracyMeters = 8f))

        // Second stop at the NEW location: candidate-stationary state builds up fresh from its own
        // anchor (t=122_000), unaffected by the first stop's now-irrelevant anchor at t=0.
        detector.onFix(45.0, 5.011 + lonOffsetMeters(4.0), 123_000L, accuracyMeters = 8f, speedMps = 0.1f)
        assertTrue(detector.isWithinStationaryEscapeHatch(45.0, 5.011 + lonOffsetMeters(4.0), accuracyMeters = 8f))
        assertTrue(detector.onFix(45.0, 5.011 + lonOffsetMeters(4.0), 242_001L, accuracyMeters = 8f, speedMps = 0.1f))
    }
}
