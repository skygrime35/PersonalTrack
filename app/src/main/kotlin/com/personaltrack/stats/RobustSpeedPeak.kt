package com.personaltrack.stats

/**
 * Robust peak of a time-ordered speed series, streamed one sample at a time in O(1) per sample.
 *
 * The rule, shared by [SpeedEngine]'s stored-points peak and the live recording path
 * ([com.personaltrack.recording.TrackPointProcessor]): the maximum of the median over every sliding
 * window of [WINDOW] consecutive samples. A single Doppler glitch (a 60 m/s reading in a 10 m/s drive)
 * is the median of its window's neighbours and never sets the peak, while a real peak lasting at
 * least two samples is kept. Fewer than [WINDOW] samples cannot be cross-checked, so the value is
 * their raw maximum.
 */
class RobustSpeedPeak {
    /** The last [WINDOW] accepted samples, overwritten in ring order. */
    private val window = DoubleArray(WINDOW)
    private var next = 0
    private var count = 0
    private var rawMax = 0.0
    private var medianPeak = 0.0

    /** Robust peak of the samples accepted so far; 0.0 when none. */
    val value: Double
        get() = if (count < WINDOW) rawMax else medianPeak

    /** Feeds the next sample, in time order. Samples are plausible speeds, hence non-negative. */
    fun accept(sample: Double) {
        rawMax = maxOf(rawMax, sample)
        window[next] = sample
        next = (next + 1) % WINDOW
        if (count < WINDOW) count++
        if (count == WINDOW) medianPeak = maxOf(medianPeak, median3(window[0], window[1], window[2]))
    }

    companion object {
        /** Sliding-window size of the robust peak: a median over this many samples. */
        const val WINDOW = 3

        private fun median3(
            a: Double,
            b: Double,
            c: Double,
        ): Double = maxOf(minOf(a, b), minOf(maxOf(a, b), c))
    }
}
