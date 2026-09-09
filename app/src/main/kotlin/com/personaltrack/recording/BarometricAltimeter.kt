package com.personaltrack.recording

import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sign

/**
 * Turns a stream of barometric pressure samples into a relative altitude track and cumulative
 * gain/loss. Pure — the sensor plumbing (`Sensor.TYPE_PRESSURE`) stays outside; this class only
 * ever sees hPa and timestamps, so it is fully JVM-testable.
 *
 * A barometer resolves altitude *changes* about five times better than GNSS (0.01-0.1 hPa, i.e.
 * tens of centimetres) but is hopeless in absolute terms: an uncalibrated offset of 1 hPa is 8 m,
 * and a passing weather system moves sea-level pressure by several hPa over a few hours. So the
 * design splits the two: pressure drives the *shape* of the profile, and [recalibrate] slowly
 * pulls the *level* toward an external absolute reference (DEM, or geoid-corrected GPS).
 *
 * The smoothing/hysteresis pattern is OpenTracks' (`PressureSensorUtils`, Apache-2.0), which is
 * the proven reference for this exact job on Android: exponential smoothing at
 * [SMOOTHING_ALPHA], a [HYSTERESIS_METERS] dead-band, and — the subtle part — acceptance
 * *clamped* to that same dead-band, with the anchor moved by the clamped amount only. Noise below
 * the threshold can then never leak into the running total, while a real climb is credited across
 * the following samples instead of in one jump.
 */
class BarometricAltimeter(
    private val referencePressureHpa: Double = STANDARD_ATMOSPHERE_HPA,
) {
    private var smoothedPressureHpa: Double? = null
    private var anchorPressureHpa: Double = 0.0
    private var lastSampleTimestampMillis: Long = 0L
    private var consecutiveRejections: Int = 0
    private var offsetMeters: Double = 0.0
    private var calibrated: Boolean = false

    /** Total climbed metres accepted so far, noise below [HYSTERESIS_METERS] excluded. */
    var gainMeters: Double = 0.0
        private set

    /** Total descended metres accepted so far, as a positive number. */
    var lossMeters: Double = 0.0
        private set

    /** Whether any sample has been fed yet — every altitude below is null until then. */
    val hasSamples: Boolean get() = smoothedPressureHpa != null

    /**
     * Continuous altitude from the smoothed pressure, plus [recalibrate]'s offset. This is the
     * per-point series to publish in an elevation profile: it keeps the barometer's fine vertical
     * resolution, where [steppedAltitudeMeters] quantizes it to [HYSTERESIS_METERS].
     */
    val smoothedAltitudeMeters: Double?
        get() = smoothedPressureHpa?.let { pressureAltitudeMeters(referencePressureHpa, it) + offsetMeters }

    /**
     * Altitude of the hysteresis anchor — the one [gainMeters]/[lossMeters] are computed from.
     * Lags a real climb by up to [HYSTERESIS_METERS] per sample by construction.
     */
    val steppedAltitudeMeters: Double?
        get() = if (hasSamples) pressureAltitudeMeters(referencePressureHpa, anchorPressureHpa) + offsetMeters else null

    /**
     * Feeds one pressure sample. Returns true when it moved the hysteresis anchor, i.e. when it
     * added to [gainMeters]/[lossMeters].
     *
     * Samples that jump faster than [MAX_PRESSURE_RATE_HPA_PER_SECOND] are dropped: a phone going
     * into a tight pocket, a closing car door, an air-conditioned room all shift local pressure by
     * several hPa with no altitude change whatsoever, and would otherwise fabricate tens of metres
     * of climb. After [SPIKE_RESYNC_SAMPLES] consecutive rejections the new level is adopted as a
     * baseline — the offset absorbing it so the reported altitude stays continuous and no gain or
     * loss is credited — because a sealed enclosure holds its offset indefinitely and the filter
     * must not stay stuck on the pre-spike level. The cost of that guard is that a genuine climb
     * faster than ~1.7 m/s (cable car, fast road ascent) is absorbed as an artifact; [recalibrate]
     * then walks the level back over the following samples.
     */
    fun onSample(
        pressureHpa: Double,
        timestampMillis: Long,
    ): Boolean {
        val smoothed = smoothedPressureHpa
        if (smoothed == null) {
            smoothedPressureHpa = pressureHpa
            anchorPressureHpa = pressureHpa
            lastSampleTimestampMillis = timestampMillis
            return false
        }
        val elapsedSeconds = (timestampMillis - lastSampleTimestampMillis).coerceAtLeast(0L) / MILLIS_PER_SECOND
        lastSampleTimestampMillis = timestampMillis
        val window = elapsedSeconds.coerceIn(NOMINAL_SAMPLE_PERIOD_SECONDS, MAX_SPIKE_WINDOW_SECONDS)
        if (abs(pressureHpa - smoothed) > MAX_PRESSURE_RATE_HPA_PER_SECOND * window) {
            consecutiveRejections++
            if (consecutiveRejections >= SPIKE_RESYNC_SAMPLES) rebaseline(pressureHpa)
            return false
        }
        consecutiveRejections = 0
        val next = SMOOTHING_ALPHA * pressureHpa + (1.0 - SMOOTHING_ALPHA) * smoothed
        smoothedPressureHpa = next
        val anchorAltitude = pressureAltitudeMeters(referencePressureHpa, anchorPressureHpa)
        val delta = pressureAltitudeMeters(referencePressureHpa, next) - anchorAltitude
        if (abs(delta) < HYSTERESIS_METERS) return false
        val step = sign(delta) * HYSTERESIS_METERS
        if (step > 0) gainMeters += step else lossMeters -= step
        anchorPressureHpa = pressureAtAltitudeHpa(referencePressureHpa, anchorAltitude + step)
        return true
    }

    /**
     * Pulls the absolute level toward [absoluteMslMeters] (a DEM sample, or geoid-corrected GPS)
     * without touching the pressure state, so a noisy reference can never create gain or loss.
     *
     * The very first call snaps the level onto the reference — before it, altitudes are pressure
     * altitudes against a standard atmosphere and can be a hundred metres out, and a slow blend
     * would leave the start of every track wrong. Later calls move by [weight] of the disagreement
     * only: at the default and one sample every 5 s, that is a time constant of about two minutes,
     * slow enough to ignore individual bad fixes and fast enough to track weather drift.
     */
    fun recalibrate(
        absoluteMslMeters: Double,
        weight: Double = SLOW_RECALIBRATION_WEIGHT,
    ) {
        val current = smoothedAltitudeMeters ?: return
        if (!calibrated) {
            offsetMeters += absoluteMslMeters - current
            calibrated = true
        } else {
            offsetMeters += weight.coerceIn(0.0, 1.0) * (absoluteMslMeters - current)
        }
    }

    /** Adopts [pressureHpa] as the new baseline, keeping the reported altitude where it was. */
    private fun rebaseline(pressureHpa: Double) {
        val before = smoothedAltitudeMeters ?: return
        smoothedPressureHpa = pressureHpa
        anchorPressureHpa = pressureHpa
        offsetMeters = before - pressureAltitudeMeters(referencePressureHpa, pressureHpa)
        consecutiveRejections = 0
    }

    companion object {
        /** ICAO standard atmosphere at sea level; the reference when nothing better is known. */
        const val STANDARD_ATMOSPHERE_HPA = 1013.25

        /** OpenTracks' `EXPONENTIAL_SMOOTHING`. */
        const val SMOOTHING_ALPHA = 0.3

        /** OpenTracks' `ALTITUDE_CHANGE_DIFF_M`: dead-band and clamp of one accepted step. */
        const val HYSTERESIS_METERS = 3.0

        /**
         * 1 hPa (about 8.4 m) between two samples of the nominal 5 s period — anything steeper is
         * an enclosure artifact rather than movement. Applied per second so an irregular sampling
         * cadence does not change the physical rule.
         */
        const val MAX_PRESSURE_RATE_HPA_PER_SECOND = 0.2

        /** Sampling period OpenTracks uses for `TYPE_PRESSURE`, and the spike window's floor. */
        const val NOMINAL_SAMPLE_PERIOD_SECONDS = 5.0

        /** Rejections in a row before the new pressure level is adopted rather than fought. */
        const val SPIKE_RESYNC_SAMPLES = 3

        /** Default [recalibrate] weight: about a two-minute time constant at one sample per 5 s. */
        const val SLOW_RECALIBRATION_WEIGHT = 0.05

        /** Caps how much a long recording gap may relax the spike guard. */
        private const val MAX_SPIKE_WINDOW_SECONDS = 60.0

        private const val MILLIS_PER_SECOND = 1000.0

        /**
         * International barometric height formula, identical to `SensorManager.getAltitude` —
         * `44330 * (1 - (p / p0) ^ (1 / 5.255))`, the ICAO standard atmosphere with a 6.5 K/km
         * lapse rate. Reimplemented here only to keep the class free of `android.hardware`.
         */
        private const val ALTITUDE_SCALE_METERS = 44330.0
        private const val BAROMETRIC_EXPONENT = 5.255

        /** Altitude of [pressureHpa] against reference pressure [referenceHpa]. */
        fun pressureAltitudeMeters(
            referenceHpa: Double,
            pressureHpa: Double,
        ): Double = ALTITUDE_SCALE_METERS * (1.0 - (pressureHpa / referenceHpa).pow(1.0 / BAROMETRIC_EXPONENT))

        /** Inverse of [pressureAltitudeMeters]: the pressure at [altitudeMeters]. */
        fun pressureAtAltitudeHpa(
            referenceHpa: Double,
            altitudeMeters: Double,
        ): Double = referenceHpa * (1.0 - altitudeMeters / ALTITUDE_SCALE_METERS).pow(BAROMETRIC_EXPONENT)
    }
}
