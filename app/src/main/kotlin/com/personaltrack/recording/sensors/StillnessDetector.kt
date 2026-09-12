package com.personaltrack.recording.sensors

import kotlin.math.abs

/**
 * Pure, stateful stillness detector fed one accelerometer-magnitude sample at a time (see
 * [StillnessSensor] for the Android feed). A device is read as "quiet" for a given sample once a
 * [windowMillis]-wide trailing window is full and all three hold: the window's mean sits within
 * [MEAN_TOLERANCE_MPS2] of Earth's gravity, its peak-to-peak amplitude stays under
 * [MAX_PEAK_TO_PEAK_MPS2], and its variance stays under [varianceThreshold]. Each covers what the
 * others miss: the gravity check alone would pass a jittery-but-flat surface, variance alone would
 * pass a device tumbling at a slow, near-constant rate, and the peak-to-peak bound is what catches a
 * *slow walk* — one gait excursion per step, which the variance of a whole window dilutes.
 *
 * **Thresholds, measured.** The original [DEFAULT_VARIANCE_THRESHOLD] (0.05 m^2/s^4) was an
 * unvalidated estimate, and a slow walk with the phone held steady reads *below* it. Over 2 s windows
 * sampled at 16 Hz ([StillnessSensor]'s rate), a gait oscillation of 0.4 m/s^2 at 1.6 Hz on a
 * 0.1 m/s^2 noise floor measures variance 0.052-0.109 (mean 0.086) — its quietest window barely 5 %
 * clear of that threshold — and a gentler 0.25 m/s^2 gait measures 0.019-0.052 (mean 0.039), i.e.
 * mostly *under* it. Reading a walk as motionless is not cosmetic: it held [AutoPauseDetector]'s
 * stationary state through real travel, and the caller stores nothing in that state, so the trace lost
 * every point of it. The reference quiet cases measure far lower on the same windows: a phone flat on
 * a table (0.03 m/s^2 noise) variance 0.0004-0.0015, peak-to-peak 0.08-0.17; a phone idling in a car
 * at a red light (0.1 m/s^2 noise) variance 0.0047-0.0164, peak-to-peak 0.28-0.57. Hence
 * [DEFAULT_VARIANCE_THRESHOLD] = 0.02 (1.2x above the red light's worst window, 2.6x below the walk's
 * quietest) and [MAX_PEAK_TO_PEAK_MPS2] = 0.65 (1.14x above the red light's worst, below every one of
 * the walk's). Measured against the synthetic signals in `StillnessDetectorTest`; real noise floors
 * vary by chipset, so field confirmation is still owed (`TODO.md` §8).
 *
 * One accepted property of the peak-to-peak bound: unlike variance, the expected range of Gaussian
 * noise grows with the number of samples in the window (about 4 sigma over 33 samples, 7 over 400),
 * so a device delivering far faster than the ~15 Hz this detector asks for reads a quiet phone as
 * moving. That is the harmless direction — a "moving" verdict is inert, see below — so it is left
 * documented rather than corrected with a rate-dependent threshold.
 *
 * **Hysteresis is deliberately asymmetric**: [ASSERT_AFTER_MILLIS] of *continuously* quiet samples are
 * required before [isStill] flips to `true`, while a single non-quiet window clears it back to `false`
 * at once. The two errors do not cost the same. A false "still" can hold an auto-pause — or its
 * candidate window, where the caller also stores nothing — through real movement, which loses trace
 * outright; a false "moving" is inert by construction, since [AutoPauseDetector.onFix] never resumes
 * on an accelerometer "moving" reading, it merely falls back to its GPS-only logic.
 *
 * **A window counts as full once the feed has run for [windowMillis], not once a retained sample is
 * exactly that old.** The obvious test — the oldest sample still inside the window being at least
 * [windowMillis] old — silently depended on the sample period dividing [windowMillis] exactly, since
 * eviction leaves the oldest retained sample somewhere in `]windowMillis - period, windowMillis]`.
 * Measured over truncated-millisecond timestamps (what [StillnessSensor] feeds): a 20 ms period
 * satisfies it on 97 % of samples and 66.667 ms on 99.5 %, but 19.99 ms on 0.2 % and 66.5 ms on none
 * at all — so on any device whose real period is not a divisor of 2 s, [isStill] could never assert,
 * and the whole signal was silently dead. Tracking the feed's own start instead has no such
 * dependency; [MIN_WINDOW_SAMPLES] keeps a sparse window from being judged, and a gap as long as the
 * window itself (a stopped sensor, a dropped FIFO) starts the history over rather than let statistics
 * be computed across two unrelated stretches.
 */
class StillnessDetector(
    private val windowMillis: Long = DEFAULT_WINDOW_MILLIS,
    private val varianceThreshold: Double = DEFAULT_VARIANCE_THRESHOLD,
) {
    private val samples = ArrayDeque<Sample>()
    private var quietSinceMillis: Long? = null
    private var historyStartMillis: Long? = null

    var isStill: Boolean = false
        private set

    /** Feeds one accelerometer-magnitude sample ([magnitude] in m/s^2) timestamped on the same
     *  monotonic clock as every other call ([elapsedMillis], e.g. `SystemClock.elapsedRealtime()`
     *  basis) — samples must arrive in non-decreasing [elapsedMillis] order. */
    fun onSample(
        magnitude: Float,
        elapsedMillis: Long,
    ) {
        val previous = samples.lastOrNull()
        if (previous != null && elapsedMillis - previous.elapsedMillis >= windowMillis) forgetHistory()
        samples.addLast(Sample(magnitude, elapsedMillis))
        while (samples.size > 1 && elapsedMillis - samples.first().elapsedMillis > windowMillis) samples.removeFirst()

        val historyStart = historyStartMillis ?: elapsedMillis.also { historyStartMillis = it }
        val windowFull = elapsedMillis - historyStart >= windowMillis && samples.size >= MIN_WINDOW_SAMPLES
        if (!windowFull || !isWindowQuiet()) {
            quietSinceMillis = null
            isStill = false
            return
        }
        val quietSince = quietSinceMillis ?: elapsedMillis.also { quietSinceMillis = it }
        if (elapsedMillis - quietSince >= ASSERT_AFTER_MILLIS) isStill = true
    }

    /** The feed was interrupted: nothing known before the next sample, so no verdict either. */
    private fun forgetHistory() {
        samples.clear()
        historyStartMillis = null
        quietSinceMillis = null
        isStill = false
    }

    private fun isWindowQuiet(): Boolean {
        var sum = 0.0
        var lowest = Double.MAX_VALUE
        var highest = -Double.MAX_VALUE
        for (sample in samples) {
            val magnitude = sample.magnitude.toDouble()
            sum += magnitude
            if (magnitude < lowest) lowest = magnitude
            if (magnitude > highest) highest = magnitude
        }
        val mean = sum / samples.size
        if (abs(mean - GRAVITY_MPS2) > MEAN_TOLERANCE_MPS2) return false
        if (highest - lowest >= MAX_PEAK_TO_PEAK_MPS2) return false
        val variance = samples.sumOf { (it.magnitude - mean) * (it.magnitude - mean) } / samples.size
        return variance < varianceThreshold
    }

    private data class Sample(val magnitude: Float, val elapsedMillis: Long)

    companion object {
        const val DEFAULT_WINDOW_MILLIS = 2_000L

        /** m^2/s^4 (variance of an m/s^2 magnitude). See the class doc for the measured separation. */
        const val DEFAULT_VARIANCE_THRESHOLD = 0.02

        /** m/s^2: one gait cycle's excursion inside a window, which that window's variance dilutes. */
        const val MAX_PEAK_TO_PEAK_MPS2 = 0.65

        const val MEAN_TOLERANCE_MPS2 = 1.5
        const val GRAVITY_MPS2 = 9.80665

        /** Below this, a window's variance and peak-to-peak say nothing: 8 samples is a 2 s window at
         *  4 Hz, far slower than the ~15 Hz feed [StillnessSensor] registers for. */
        const val MIN_WINDOW_SAMPLES = 8

        /** Continuously quiet samples required to assert stillness; one non-quiet window clears it. */
        const val ASSERT_AFTER_MILLIS = 5_000L
    }
}
