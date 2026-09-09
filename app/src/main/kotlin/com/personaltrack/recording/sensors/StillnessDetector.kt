package com.personaltrack.recording.sensors

import kotlin.math.abs

/**
 * Pure, stateful stillness detector fed one accelerometer-magnitude sample at a time (see
 * [StillnessSensor] for the Android feed). A device is read as "quiet" for a given sample once a
 * [windowMillis]-wide trailing window is full and both hold: the window's variance is below
 * [varianceThreshold], and its mean sits within [MEAN_TOLERANCE_MPS2] of Earth's gravity — variance
 * alone would also pass a device tumbling at a slow, near-constant rate, and the gravity check alone
 * would pass a jittery-but-flat surface.
 *
 * [DEFAULT_VARIANCE_THRESHOLD] is a starting estimate, not a value from `research-sensor-fusion.md`:
 * the report discusses accelerometer-variance ZUPT as the recommended technique (§5) but does not
 * cite a concrete threshold — it needs field validation against real device noise floors (which vary
 * by chipset) before being trusted as a gate on anything beyond an advisory signal.
 *
 * Hysteresis avoids flapping on a single borderline sample: [ASSERT_AFTER_MILLIS] of *continuously*
 * quiet samples are required before [isStill] flips to `true`; once `true`, [CLEAR_AFTER_MILLIS] of
 * continuously non-quiet samples clears it back to `false`. Matches the spec's "3 s still to assert,
 * one moving second to clear".
 */
class StillnessDetector(
    private val windowMillis: Long = DEFAULT_WINDOW_MILLIS,
    private val varianceThreshold: Double = DEFAULT_VARIANCE_THRESHOLD,
) {
    private val samples = ArrayDeque<Sample>()
    private var quietSinceMillis: Long? = null
    private var movingSinceMillis: Long? = null

    var isStill: Boolean = false
        private set

    /** Feeds one accelerometer-magnitude sample ([magnitude] in m/s^2) timestamped on the same
     *  monotonic clock as every other call ([elapsedMillis], e.g. `SystemClock.elapsedRealtime()`
     *  basis) — samples must arrive in non-decreasing [elapsedMillis] order. */
    fun onSample(
        magnitude: Float,
        elapsedMillis: Long,
    ) {
        samples.addLast(Sample(magnitude, elapsedMillis))
        while (samples.isNotEmpty() && elapsedMillis - samples.first().elapsedMillis > windowMillis) samples.removeFirst()

        val windowFull = samples.isNotEmpty() && elapsedMillis - samples.first().elapsedMillis >= windowMillis
        val quietNow = windowFull && isWindowQuiet()

        if (quietNow) {
            movingSinceMillis = null
            val quietSince = quietSinceMillis ?: elapsedMillis.also { quietSinceMillis = it }
            if (!isStill && elapsedMillis - quietSince >= ASSERT_AFTER_MILLIS) isStill = true
        } else {
            quietSinceMillis = null
            if (isStill) {
                val movingSince = movingSinceMillis ?: elapsedMillis.also { movingSinceMillis = it }
                if (elapsedMillis - movingSince >= CLEAR_AFTER_MILLIS) isStill = false
            }
        }
    }

    private fun isWindowQuiet(): Boolean {
        val mean = samples.sumOf { it.magnitude.toDouble() } / samples.size
        val variance =
            samples.sumOf {
                val delta = it.magnitude - mean
                delta * delta
            } / samples.size
        return variance < varianceThreshold && abs(mean - GRAVITY_MPS2) <= MEAN_TOLERANCE_MPS2
    }

    private data class Sample(val magnitude: Float, val elapsedMillis: Long)

    companion object {
        const val DEFAULT_WINDOW_MILLIS = 2_000L

        /** m^2/s^4 (variance of an m/s^2 magnitude). See the class doc: needs field validation. */
        const val DEFAULT_VARIANCE_THRESHOLD = 0.05
        const val MEAN_TOLERANCE_MPS2 = 1.5
        const val GRAVITY_MPS2 = 9.80665
        const val ASSERT_AFTER_MILLIS = 3_000L
        const val CLEAR_AFTER_MILLIS = 1_000L
    }
}
