package com.personaltrack.recording.sensors

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sin

private const val DT_MILLIS = 50L
private const val GRAVITY = StillnessDetector.GRAVITY_MPS2.toFloat()

/** Feeds [detector] one sample every [DT_MILLIS] from `t=0` up to (inclusive) [untilMillis], where
 *  [magnitudeAt] takes the elapsed time in seconds. */
private fun feed(
    detector: StillnessDetector,
    untilMillis: Long,
    magnitudeAt: (tSeconds: Double) -> Float,
) {
    var t = 0L
    while (t <= untilMillis) {
        detector.onSample(magnitudeAt(t / 1000.0), t)
        t += DT_MILLIS
    }
}

class StillnessDetectorTest {
    @Test
    fun `a device left flat on a table asserts still after the hysteresis delay`() {
        val detector = StillnessDetector()
        // Tiny noise only, magnitude hugging gravity throughout.
        feed(detector, untilMillis = 1_000L) { GRAVITY + 0.01f * sin(50 * it).toFloat() }
        assertFalse("should not assert still before the window is even full", detector.isStill)

        feed(detector, untilMillis = 6_000L) { GRAVITY + 0.01f * sin(50 * it).toFloat() }
        assertTrue("6s of quiet samples must clear both the 2s window and the 3s assert delay", detector.isStill)
    }

    @Test
    fun `a walking-like sinusoid never asserts still`() {
        val detector = StillnessDetector()
        // 2 Hz, 3 m/s^2 amplitude around gravity: typical walking-cadence accelerometer swing.
        feed(detector, untilMillis = 6_000L) { GRAVITY + 3f * sin(2 * Math.PI * 2 * it).toFloat() }
        assertFalse(detector.isStill)
    }

    @Test
    fun `car engine vibration never asserts still`() {
        val detector = StillnessDetector()
        // Two incommensurate frequencies simulate engine/road vibration noise, mean still near gravity
        // but variance well above the quiet threshold.
        feed(detector, untilMillis = 6_000L) {
            GRAVITY + 0.4f * sin(2 * Math.PI * 3.3 * it).toFloat() + 0.3f * sin(2 * Math.PI * 5.7 * it).toFloat()
        }
        assertFalse(detector.isStill)
    }

    @Test
    fun `sustained movement after being still eventually clears isStill`() {
        val detector = StillnessDetector()
        feed(detector, untilMillis = 6_000L) { GRAVITY }
        assertTrue(detector.isStill)

        // Large-amplitude movement sustained well past the 1s clear delay plus the 2s window it must
        // first flush of quiet samples.
        var t = 6_000L + DT_MILLIS
        while (t <= 10_000L) {
            val tSeconds = (t - 6_000L) / 1000.0
            detector.onSample(GRAVITY + 5f * sin(2 * Math.PI * 2 * tSeconds).toFloat(), t)
            t += DT_MILLIS
        }
        assertFalse(detector.isStill)
    }
}
