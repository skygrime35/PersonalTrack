package com.personaltrack.recording

import com.personaltrack.core.Geo

/**
 * Pure, stateful auto-pause detector: fed one GPS fix at a time, decides whether the user is
 * stationary (drift below an accuracy-adaptive radius for at least [pauseAfterMillis]). Movement past
 * that radius resumes immediately, matching the "resume on movement" spec.
 *
 * Indoor/urban fixes routinely carry 20-40m accuracy, which used to blow past the flat
 * [driftThresholdMeters] on almost every fix, continually re-anchoring and never letting the pause
 * timer accumulate — the "traces indoors while not moving" bug. Two independent signals now decide
 * whether a fix still counts as jitter around the anchor (either is enough, see [onFix]):
 *  - **adaptive drift radius**: `max(driftThresholdMeters, [ADAPTIVE_ACCURACY_MULTIPLIER] * accuracy)`
 *    — a poor fix earns a wider tolerance instead of being read as movement;
 *  - **Doppler median**: the median of the last [SPEED_WINDOW_SIZE] non-null reported speeds (nulls
 *    simply are not added to the window) under [DOPPLER_STATIONARY_MPS] — the chip's own velocity
 *    estimate, independent of position noise, overrides a jumpy position outright.
 *
 * Resuming movement stays reactive, but a lone fix just past the adaptive radius no longer re-anchors
 * by itself: the accuracy radius is a ~68% confidence circle, not a hard bound, so an isolated noise
 * spike just above it is common and would otherwise reset the pause timer. Instead there is an
 * **ambiguous band**, `]adaptiveDriftThreshold, [AMBIGUOUS_BAND_MULTIPLIER] * adaptiveDriftThreshold[`:
 * a single fix landing there does not re-anchor — it only starts a streak — while a fix at or beyond
 * the band's upper bound is unambiguous movement and re-anchors immediately. Re-anchoring from inside
 * the band requires [DRIFT_RESUME_STREAK] *consecutive* fixes there, symmetric with the Doppler-resume
 * streak ([highSpeedStreak]/[DOPPLER_RESUME_STREAK]) below. A Doppler median that reads stationary
 * still vetoes both the immediate and the streak path — a lone drift spike never overrides a quiet
 * Doppler reading.
 *
 * **Resuming from a pause is stricter than re-anchoring** (since 2026-10-15). Indoors the fused provider
 * sometimes reads a burst of 2-4 m/s for 2-3 fixes with the positions jumping 15-45 m, then exact zeros
 * while the positions drift back; at a 3 s interval the 2-fix Doppler streak lasted 6 s and one fix past
 * twice the radius re-anchored, so a real trip resumed three times at home and stored its indoor wander.
 * While paused, movement must therefore be *confirmed over [RESUME_CONFIRM_MILLIS]*: a Doppler streak of
 * at least [PAUSED_DOPPLER_RESUME_STREAK] fixes lasting that long, or a drift streak (consecutive fixes
 * past the radius, none reading a still Doppler of its own or by the median) lasting that long with at
 * least [DRIFT_RESUME_STREAK] fixes past twice the radius. A duration rather than a count of fixes: a
 * glitch is a time phenomenon of the provider's filter, and two fixes mean 1 s at ultra-precision but 14 s
 * at 7 s. The later confirmation costs no trace, since [FixPipeline] stores the departure it held back.
 * Before the pause the reactive rules stay: they only re-anchor, i.e. postpone a pause, and a stricter
 * re-anchor would pause stop-and-go traffic between short moves.
 *
 * This detector only decides *pausing* (and the purge of the jitter stored while waiting for it,
 * see [anchorTimestampMillis]; and, through [isWithinDriftRadius], where a departure from the pause
 * began). Since 0.21 it no longer decides what is stored before the pause:
 * 0.18.0's stationary escape hatch (skip storing a fix near the anchor) is gone, because it
 * shredded a slow walk into single-point segments (ADR 0006).
 *
 * The Doppler median contradiction also still blocks resuming outright, and — independently — two
 * consecutive fixes reporting real Doppler speed (> [DOPPLER_RESUME_MPS]) re-anchor on their own before a
 * pause (a paused detector needs the confirmation above) even if the position itself has not visibly
 * drifted yet (GPS position lagging behind a real velocity
 * reading). Because drift is always measured from the fixed anchor (not fix-to-fix), any sustained real
 * movement — even slow walking — accumulates drift past the radius, then past the ambiguous band, well
 * within [pauseAfterMillis], so genuine motion is never permanently mistaken for standing still; see
 * [AutoPauseDetectorTest] for the worked cases.
 */
class AutoPauseDetector(
    private val driftThresholdMeters: Double = DEFAULT_DRIFT_THRESHOLD_METERS,
    private val pauseAfterMillis: Long = DEFAULT_PAUSE_AFTER_MILLIS,
) {
    private var anchorLat: Double? = null
    private var anchorLon: Double? = null
    private var anchorTs: Long = 0L
    private var highSpeedStreak: Int = 0
    private var highSpeedSinceTs: Long = 0L
    private var driftStreak: Int = 0
    private var departureSinceTs: Long = 0L
    private var departureFixes: Int = 0
    private var departureBeyondBand: Int = 0
    private val recentSpeedsMps = ArrayDeque<Double>()

    var isPaused: Boolean = false
        private set

    /** Timestamp of the first fix of the streak that confirmed the last resume from a pause: where
     *  [FixPipeline] looks for the departure among the fixes it held (see the class doc). */
    var departureStartMillis: Long = 0L
        private set

    /** Timestamp of the current stationary anchor — the point storage should be truncated back to
     *  once a pause actually triggers (see the class doc and the caller's cleanup on the pause edge). */
    val anchorTimestampMillis: Long
        get() = anchorTs

    /** Feeds one fix and returns the updated paused state. [accuracyMeters]/[speedMps] are optional so
     *  existing callers that only have lat/lon/ts keep the original flat-radius, position-only behavior. */
    fun onFix(
        lat: Double,
        lon: Double,
        ts: Long,
        accuracyMeters: Float? = null,
        speedMps: Float? = null,
    ): Boolean {
        recordSpeedSample(speedMps)

        val lastLat = anchorLat
        val lastLon = anchorLon
        if (lastLat == null || lastLon == null) {
            confirmResume(lat, lon, ts)
            return isPaused
        }

        val drift = Geo.haversineMeters(lastLat, lastLon, lat, lon)
        val adaptiveDriftThreshold = maxOf(driftThresholdMeters, ADAPTIVE_ACCURACY_MULTIPLIER * (accuracyMeters?.toDouble() ?: 0.0))
        val ambiguousBandUpperBound = AMBIGUOUS_BAND_MULTIPLIER * adaptiveDriftThreshold
        val dopplerMedian = medianSpeedMps()
        val stationaryByDoppler = dopplerMedian != null && dopplerMedian < DOPPLER_STATIONARY_MPS

        // At or beyond the band's upper bound, drift is unambiguous movement and re-anchors alone (">="
        // so the boundary itself counts as obvious).
        // Inside the band, a lone fix is not enough — see the class doc — it only feeds driftStreak.
        val obviousMovement = drift >= ambiguousBandUpperBound && !stationaryByDoppler
        val ambiguousMovement = drift > adaptiveDriftThreshold && drift < ambiguousBandUpperBound && !stationaryByDoppler

        driftStreak = if (ambiguousMovement) driftStreak + 1 else 0
        countHighSpeed(speedMps, ts)
        val stillFix = speedMps != null && speedMps < DOPPLER_STATIONARY_MPS
        countDeparture(drift > adaptiveDriftThreshold && !stationaryByDoppler && !stillFix, drift >= ambiguousBandUpperBound, ts)
        val resumes =
            if (isPaused) {
                confirmedDepartureSince(ts)?.also { departureStartMillis = it } != null
            } else {
                obviousMovement || driftStreak >= DRIFT_RESUME_STREAK || highSpeedStreak >= DOPPLER_RESUME_STREAK
            }

        if (resumes) {
            confirmResume(lat, lon, ts)
        } else if (ts - anchorTs >= pauseAfterMillis) {
            isPaused = true
        }
        return isPaused
    }

    /**
     * True when [lat]/[lon] lies within the adaptive drift radius of the current anchor, the radius
     * [onFix] treats as jitter: while paused, such a fix is still standing at the stop. [FixPipeline]
     * uses it to find where a departure began among the fixes it held back during a pause.
     */
    fun isWithinDriftRadius(
        lat: Double,
        lon: Double,
        accuracyMeters: Float?,
    ): Boolean {
        val anchorLatitude = anchorLat ?: return false
        val anchorLongitude = anchorLon ?: return false
        val radius = maxOf(driftThresholdMeters, ADAPTIVE_ACCURACY_MULTIPLIER * (accuracyMeters?.toDouble() ?: 0.0))
        return Geo.haversineMeters(anchorLatitude, anchorLongitude, lat, lon) <= radius
    }

    fun reset() {
        anchorLat = null
        anchorLon = null
        anchorTs = 0L
        isPaused = false
        highSpeedStreak = 0
        driftStreak = 0
        departureFixes = 0
        departureBeyondBand = 0
        recentSpeedsMps.clear()
    }

    private fun countHighSpeed(
        speedMps: Float?,
        ts: Long,
    ) {
        if (speedMps == null || speedMps <= DOPPLER_RESUME_MPS) {
            highSpeedStreak = 0
            return
        }
        if (highSpeedStreak == 0) highSpeedSinceTs = ts
        highSpeedStreak++
    }

    /** The paused departure streak: consecutive fixes past the drift radius that no still Doppler vetoes. */
    private fun countDeparture(
        pastRadius: Boolean,
        pastBand: Boolean,
        ts: Long,
    ) {
        if (!pastRadius) {
            departureFixes = 0
            departureBeyondBand = 0
            return
        }
        if (departureFixes == 0) departureSinceTs = ts
        departureFixes++
        if (pastBand) departureBeyondBand++
    }

    /** While paused, movement confirmed over [RESUME_CONFIRM_MILLIS] by the Doppler or by the drift: the
     *  first fix of the confirming streak (the earlier one when both confirm), or null. */
    private fun confirmedDepartureSince(ts: Long): Long? {
        val byDoppler = highSpeedStreak >= PAUSED_DOPPLER_RESUME_STREAK && ts - highSpeedSinceTs >= RESUME_CONFIRM_MILLIS
        val byDrift = departureBeyondBand >= DRIFT_RESUME_STREAK && ts - departureSinceTs >= RESUME_CONFIRM_MILLIS
        return when {
            byDoppler && byDrift -> minOf(highSpeedSinceTs, departureSinceTs)
            byDoppler -> highSpeedSinceTs
            byDrift -> departureSinceTs
            else -> null
        }
    }

    private fun anchor(
        lat: Double,
        lon: Double,
        ts: Long,
    ) {
        anchorLat = lat
        anchorLon = lon
        anchorTs = ts
    }

    /**
     * Re-anchors at [lat]/[lon]/[ts] and resets the flags that go with a confirmed resume of movement
     * — the block shared by [onFix]'s two resume branches (including its very-first-fix, no-prior-anchor
     * one). Always clears [driftStreak] along with the rest: no special case left for the first fix.
     */
    private fun confirmResume(
        lat: Double,
        lon: Double,
        ts: Long,
    ) {
        anchor(lat, lon, ts)
        highSpeedStreak = 0
        driftStreak = 0
        departureFixes = 0
        departureBeyondBand = 0
        isPaused = false
    }

    private fun recordSpeedSample(speedMps: Float?) {
        if (speedMps == null) return
        recentSpeedsMps.addLast(speedMps.toDouble())
        if (recentSpeedsMps.size > SPEED_WINDOW_SIZE) recentSpeedsMps.removeFirst()
    }

    private fun medianSpeedMps(): Double? {
        if (recentSpeedsMps.isEmpty()) return null
        val sorted = recentSpeedsMps.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 0) (sorted[mid - 1] + sorted[mid]) / 2.0 else sorted[mid]
    }

    companion object {
        const val DEFAULT_DRIFT_THRESHOLD_METERS = 15.0
        const val DEFAULT_PAUSE_AFTER_MILLIS = 120_000L

        /** Widens the drift radius under poor accuracy instead of reading GPS noise as movement. */
        const val ADAPTIVE_ACCURACY_MULTIPLIER = 1.5

        const val DOPPLER_STATIONARY_MPS = 0.5
        const val DOPPLER_RESUME_MPS = 1.0
        const val DOPPLER_RESUME_STREAK = 2
        const val SPEED_WINDOW_SIZE = 5

        /** Radius multiplier defining the "ambiguous" band above the adaptive drift radius: a single
         *  fix in this band no longer re-anchors alone (needs DRIFT_RESUME_STREAK consecutive fixes);
         *  a fix at or beyond it is unambiguous movement and re-anchors immediately. */
        const val AMBIGUOUS_BAND_MULTIPLIER = 2.0
        const val DRIFT_RESUME_STREAK = 2

        /** While paused, how long a Doppler or drift streak must last to resume (see the class doc). */
        const val RESUME_CONFIRM_MILLIS = 8_000L

        /** While paused, the fewest fixes over [DOPPLER_RESUME_MPS] a Doppler resume needs. */
        const val PAUSED_DOPPLER_RESUME_STREAK = 3
    }
}
