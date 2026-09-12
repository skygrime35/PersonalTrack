package com.personaltrack.recording.sensors

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.sin

/**
 * The separation this detector lives or dies by: a slow walk must read as *moving*, a device resting
 * on a table or idling in a car must read as *still*. It got that wrong in the field — a hand-steady
 * walk read as motionless, which held [com.personaltrack.recording.AutoPauseDetector]'s stationary
 * state (where nothing is stored) through real travel — so the signals below are synthetic but
 * quantified, and every threshold claim in [StillnessDetector]'s own doc is asserted from the same
 * measurements ([windowStats]) instead of only commented.
 *
 * Noise is one seeded Gaussian draw per sample, so the numbers in the test names are exact and
 * reproducible; sampling is 16 Hz, [StillnessSensor]'s own `SENSOR_DELAY_UI` rate, over the
 * detector's 2 s windows (33 samples each).
 */
class StillnessDetectorTest {
    // --- Measured window statistics: the numbers the thresholds were chosen from ------------------

    @Test
    fun `every window of a slow hand-steady walk breaches both criteria - variance from 0_052, peak-to-peak from 0_739`() {
        val stats = windowStats(SLOW_WALK)
        // Not one window of a 30 s walk looks quiet under either criterion: 2.6x and 1.14x of margin.
        assertTrue("min variance was ${stats.minVariance}", stats.minVariance >= StillnessDetector.DEFAULT_VARIANCE_THRESHOLD)
        assertTrue("min peak-to-peak was ${stats.minPeakToPeak}", stats.minPeakToPeak >= StillnessDetector.MAX_PEAK_TO_PEAK_MPS2)
    }

    @Test
    fun `a gentler gait had whole windows under the old 0_05 variance threshold - from 0_019 - and peak-to-peak saves it`() {
        val stats = windowStats(GENTLE_WALK)
        // The regression, measured: at a 0.25 m/s^2 gait the shipped 0.05 threshold saw quiet windows
        // (variance 0.019-0.052, mean 0.039), so 3 s of them asserted stillness on a walking owner.
        assertTrue("min variance was ${stats.minVariance}", stats.minVariance < OLD_VARIANCE_THRESHOLD)
        // The gait excursion is what a whole window's variance dilutes, and what still catches it.
        assertTrue("max peak-to-peak was ${stats.maxPeakToPeak}", stats.maxPeakToPeak >= StillnessDetector.MAX_PEAK_TO_PEAK_MPS2)
    }

    @Test
    fun `a car idling at a red light stays under both criteria - variance to 0_0164, peak-to-peak to 0_570`() {
        val stats = windowStats(IDLING_AT_A_RED_LIGHT)
        // The case this signal exists for, and the reason the thresholds are not lower still. Both
        // margins are deliberately thin on this side: a false "moving" is inert, a false "still"
        // loses trace (see the detector's own doc).
        assertTrue("max variance was ${stats.maxVariance}", stats.maxVariance < StillnessDetector.DEFAULT_VARIANCE_THRESHOLD)
        assertTrue("max peak-to-peak was ${stats.maxPeakToPeak}", stats.maxPeakToPeak < StillnessDetector.MAX_PEAK_TO_PEAK_MPS2)
    }

    // --- The verdicts those statistics have to produce --------------------------------------------

    @Test
    fun `a slow hand-steady walk never asserts still`() {
        assertFalse(feed(StillnessDetector(), seconds = 30.0, signal = SLOW_WALK))
    }

    @Test
    fun `a gentler 0_25 mps2 gait never asserts still either`() {
        assertFalse(feed(StillnessDetector(), seconds = 30.0, signal = GENTLE_WALK))
    }

    @Test
    fun `a device left flat on a table asserts still once the hysteresis delay has run`() {
        val detector = StillnessDetector()
        // 2 s to fill the window, then 5 s of continuously quiet samples: nothing asserts before 7 s.
        assertFalse(feed(detector, seconds = 6.0, signal = FLAT_ON_A_TABLE))
        feed(detector, seconds = 3.0, fromMillis = 6_062L, signal = FLAT_ON_A_TABLE)
        assertTrue(detector.isStill)
    }

    @Test
    fun `a phone idling in a car at a red light asserts still`() {
        val detector = StillnessDetector()
        feed(detector, seconds = 12.0, signal = IDLING_AT_A_RED_LIGHT)
        assertTrue(detector.isStill)
    }

    @Test
    fun `a quiet feed whose sample period does not divide the window still asserts still`() {
        // The shipped window-full test required a *retained* sample exactly windowMillis old, which
        // only happens when the sample period divides 2 s. Measured over truncated-ms timestamps: a
        // 20.00 ms period satisfied it on 97 % of samples, 19.99 ms — a 50 Hz feed on a real crystal —
        // on 0.2 %, and 66.5 ms on none, so on such a device stillness could never assert at all.
        val detector = StillnessDetector()
        val random = Random(NOISE_SEED)
        var index = 0
        while (index * REAL_CRYSTAL_PERIOD_MILLIS <= 12_000.0) {
            detector.onSample((GRAVITY + 0.03 * random.nextGaussian()).toFloat(), (index * REAL_CRYSTAL_PERIOD_MILLIS).toLong())
            index++
        }
        assertTrue(detector.isStill)
    }

    @Test
    fun `a gap as long as the window itself makes the detector rebuild its history`() {
        val detector = StillnessDetector()
        feed(detector, seconds = 12.0, signal = FLAT_ON_A_TABLE)
        assertTrue(detector.isStill)
        // The sensor stopped and restarted, or its FIFO dropped samples: nothing is known about the
        // interval, so no verdict may be carried across it and none may be computed from a window
        // stitched out of the two stretches either.
        feed(detector, seconds = 1.0, fromMillis = 20_000L, signal = FLAT_ON_A_TABLE)
        assertFalse(detector.isStill)
        // It asserts again once a fresh window plus the hysteresis delay has run on the new stretch.
        feed(detector, seconds = 7.0, fromMillis = 21_062L, signal = FLAT_ON_A_TABLE)
        assertTrue(detector.isStill)
    }

    @Test
    fun `a single non-quiet window clears stillness at once`() {
        val detector = StillnessDetector()
        feed(detector, seconds = 12.0, signal = FLAT_ON_A_TABLE)
        assertTrue(detector.isStill)
        // One sample 3 m/s^2 off gravity is enough: the window it lands in is no longer quiet, and
        // clearing is immediate by design (the asymmetry in the detector's own doc).
        detector.onSample((StillnessDetector.GRAVITY_MPS2 + 3.0).toFloat(), 12_062L)
        assertFalse(detector.isStill)
    }

    @Test
    fun `a walking-like sinusoid never asserts still`() {
        // 2 Hz, 3 m/s^2 amplitude around gravity: a phone in a pocket at an ordinary walking cadence.
        assertFalse(feed(StillnessDetector(), seconds = 6.0) { t, _ -> GRAVITY + 3.0 * sin(2 * Math.PI * 2 * t) })
    }

    @Test
    fun `car engine vibration never asserts still`() {
        // Two incommensurate frequencies simulate engine/road vibration, mean still near gravity.
        assertFalse(
            feed(StillnessDetector(), seconds = 6.0) { t, _ ->
                GRAVITY + 0.4 * sin(2 * Math.PI * 3.3 * t) + 0.3 * sin(2 * Math.PI * 5.7 * t)
            },
        )
    }

    @Test
    fun `sustained movement after being still clears isStill`() {
        val detector = StillnessDetector()
        feed(detector, seconds = 12.0, signal = FLAT_ON_A_TABLE)
        assertTrue(detector.isStill)
        feed(detector, seconds = 4.0, fromMillis = 12_062L) { t, _ -> GRAVITY + 5.0 * sin(2 * Math.PI * 2 * t) }
        assertFalse(detector.isStill)
    }

    private data class WindowStats(
        val minVariance: Double,
        val maxVariance: Double,
        val minPeakToPeak: Double,
        val maxPeakToPeak: Double,
    )

    /** Variance and peak-to-peak extremes over every full 2 s window of [signal], computed exactly as
     *  [StillnessDetector] does internally — so a threshold claim is checked against the signal it was
     *  chosen from rather than against a comment. */
    private fun windowStats(
        signal: Signal,
        seconds: Double = 30.0,
    ): WindowStats {
        val window = ArrayDeque<Pair<Double, Long>>()
        val random = Random(NOISE_SEED)
        var minVariance = Double.MAX_VALUE
        var maxVariance = 0.0
        var minPeakToPeak = Double.MAX_VALUE
        var maxPeakToPeak = 0.0
        for (index in 0..(seconds * SAMPLES_PER_SECOND).toInt()) {
            val elapsedMillis = index * MILLIS_PER_SECOND / SAMPLES_PER_SECOND
            window.addLast(signal(index.toDouble() / SAMPLES_PER_SECOND, random.nextGaussian()) to elapsedMillis)
            while (elapsedMillis - window.first().second > StillnessDetector.DEFAULT_WINDOW_MILLIS) window.removeFirst()
            if (elapsedMillis - window.first().second < StillnessDetector.DEFAULT_WINDOW_MILLIS) continue
            val magnitudes = window.map { it.first }
            val mean = magnitudes.average()
            minVariance = minOf(minVariance, magnitudes.sumOf { (it - mean) * (it - mean) } / magnitudes.size)
            maxVariance = maxOf(maxVariance, magnitudes.sumOf { (it - mean) * (it - mean) } / magnitudes.size)
            minPeakToPeak = minOf(minPeakToPeak, magnitudes.max() - magnitudes.min())
            maxPeakToPeak = maxOf(maxPeakToPeak, magnitudes.max() - magnitudes.min())
        }
        return WindowStats(minVariance, maxVariance, minPeakToPeak, maxPeakToPeak)
    }
}

/** One accelerometer-magnitude sample of a modelled signal: `(elapsed seconds, one standard normal
 *  draw) -> magnitude in m/s^2`. The signal itself scales the draw to the noise floor it models. */
private typealias Signal = (tSeconds: Double, noise: Double) -> Double

private const val GRAVITY = StillnessDetector.GRAVITY_MPS2
private const val SAMPLES_PER_SECOND = 16
private const val MILLIS_PER_SECOND = 1_000L
private const val NOISE_SEED = 20_260_912L
private const val OLD_VARIANCE_THRESHOLD = 0.05

/** A 50 Hz accelerometer on a real crystal: a period that does not divide the 2 s window. */
private const val REAL_CRYSTAL_PERIOD_MILLIS = 19.99

/** Gait cadence of a slow walk: about 1.6 steps per second. */
private const val GAIT_HZ = 1.6

/** Slow walk, phone held steady in the hand: a 0.4 m/s^2 gait oscillation on a 0.1 m/s^2 noise floor.
 *  Measured over 2 s windows: variance 0.052-0.109 (mean 0.086), peak-to-peak 0.739-1.169. */
private val SLOW_WALK: Signal = { t, noise -> GRAVITY + 0.4 * sin(2 * Math.PI * GAIT_HZ * t) + 0.1 * noise }

/** The same walk with a gentler hand: 0.25 m/s^2 gait. Variance 0.019-0.052 (mean 0.039),
 *  peak-to-peak 0.493-0.884 — the case the shipped 0.05 variance threshold read as motionless. */
private val GENTLE_WALK: Signal = { t, noise -> GRAVITY + 0.25 * sin(2 * Math.PI * GAIT_HZ * t) + 0.1 * noise }

/** Phone flat on a table: 0.03 m/s^2 noise only. Variance 0.0004-0.0015, peak-to-peak 0.083-0.171. */
private val FLAT_ON_A_TABLE: Signal = { _, noise -> GRAVITY + 0.03 * noise }

/** Phone on a mount, engine idling at a red light: 0.1 m/s^2 noise, no periodic component. Variance
 *  0.0047-0.0164, peak-to-peak 0.278-0.570 — quiet, and the reason the thresholds are not lower. */
private val IDLING_AT_A_RED_LIGHT: Signal = { _, noise -> GRAVITY + 0.1 * noise }

/** Feeds [signal] to [detector] for [seconds] at 16 Hz starting at [fromMillis], and returns whether
 *  [StillnessDetector.isStill] was true after ANY of those samples — "never asserts still" is a claim
 *  about the whole feed, not about its last sample. */
private fun feed(
    detector: StillnessDetector,
    seconds: Double,
    fromMillis: Long = 0L,
    signal: Signal,
): Boolean {
    val random = Random(NOISE_SEED)
    var everStill = false
    for (index in 0..(seconds * SAMPLES_PER_SECOND).toInt()) {
        val magnitude = signal(index.toDouble() / SAMPLES_PER_SECOND, random.nextGaussian())
        detector.onSample(magnitude.toFloat(), fromMillis + index * MILLIS_PER_SECOND / SAMPLES_PER_SECOND)
        everStill = everStill || detector.isStill
    }
    return everStill
}
