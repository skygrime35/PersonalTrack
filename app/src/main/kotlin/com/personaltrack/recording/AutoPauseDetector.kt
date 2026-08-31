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
 * spike just above it is common and would otherwise reset the pause timer AND lose the escape hatch
 * (see [isWithinStationaryEscapeHatch]) for that one fix. Instead there is an **ambiguous band**,
 * `]adaptiveDriftThreshold, [AMBIGUOUS_BAND_MULTIPLIER] * adaptiveDriftThreshold[`: a single fix landing
 * there does not re-anchor — it only starts a streak — while a fix at or beyond the band's upper bound
 * is unambiguous movement and re-anchors immediately, same as before. Re-anchoring from inside the band
 * requires [DRIFT_RESUME_STREAK] *consecutive* fixes there, symmetric with the existing Doppler-resume
 * streak ([highSpeedStreak]/[DOPPLER_RESUME_STREAK]) below. [isWithinStationaryEscapeHatch] widens by
 * the same multiplier so the two mechanisms agree: a fix that is not yet a confirmed resume must not be
 * dropped from storage as "obviously stationary" either. A Doppler median that reads stationary still
 * vetoes both the immediate and the streak path, same as before — a lone drift spike never overrides a
 * quiet Doppler reading.
 *
 * The Doppler median contradiction also still blocks resuming outright, and — independently — two
 * consecutive fixes reporting real Doppler speed (> [DOPPLER_RESUME_MPS]) resume on their own even if
 * the position itself has not visibly drifted yet (GPS position lagging behind a real velocity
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
    private var isCandidateStationary: Boolean = false
    private var highSpeedStreak: Int = 0
    private var driftStreak: Int = 0
    private val recentSpeedsMps = ArrayDeque<Double>()

    var isPaused: Boolean = false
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
            // No prior anchor to have accumulated a driftStreak against yet (construction/reset both
            // already leave it at 0), so this branch — unlike confirmResume's other two call sites —
            // does not reset it explicitly.
            confirmResume(lat, lon, ts, resetDriftStreak = false)
            return isPaused
        }

        val drift = Geo.haversineMeters(lastLat, lastLon, lat, lon)
        val adaptiveDriftThreshold = maxOf(driftThresholdMeters, ADAPTIVE_ACCURACY_MULTIPLIER * (accuracyMeters?.toDouble() ?: 0.0))
        val ambiguousBandUpperBound = AMBIGUOUS_BAND_MULTIPLIER * adaptiveDriftThreshold
        val dopplerMedian = medianSpeedMps()
        val stationaryByDoppler = dopplerMedian != null && dopplerMedian < DOPPLER_STATIONARY_MPS

        // At or beyond the band's upper bound, drift is unambiguous movement and re-anchors alone (">="
        // so the boundary itself counts as obvious, matching the escape hatch's widened radius below).
        // Inside the band, a lone fix is not enough — see the class doc — it only feeds driftStreak.
        val obviousMovement = drift >= ambiguousBandUpperBound && !stationaryByDoppler
        val ambiguousMovement = drift > adaptiveDriftThreshold && drift < ambiguousBandUpperBound && !stationaryByDoppler

        driftStreak = if (ambiguousMovement) driftStreak + 1 else 0
        highSpeedStreak = if (speedMps != null && speedMps > DOPPLER_RESUME_MPS) highSpeedStreak + 1 else 0
        val resumesByDrift = obviousMovement || driftStreak >= DRIFT_RESUME_STREAK
        val resumesByDoppler = highSpeedStreak >= DOPPLER_RESUME_STREAK

        if (resumesByDrift || resumesByDoppler) {
            confirmResume(lat, lon, ts)
        } else {
            isCandidateStationary = true
            if (ts - anchorTs >= pauseAfterMillis) isPaused = true
        }
        return isPaused
    }

    /**
     * True when [lat]/[lon] is an obvious micro-jitter relative to the current anchor — still within
     * `[AMBIGUOUS_BAND_MULTIPLIER] * max(driftThresholdMeters, [ADAPTIVE_ACCURACY_MULTIPLIER] *
     * accuracy)` of it — AND this fix was itself just classified candidate-stationary by [onFix] (call
     * this only after [onFix] for the same fix). The widened radius matches [onFix]'s own ambiguous-band
     * upper bound: a fix that has not yet confirmed a resume (a lone jump into the band only starts a
     * streak, see the class doc) must not be treated as obviously-stationary-and-droppable either — both
     * mechanisms need to agree on what still counts as "maybe jitter, don't commit yet". Meant for a
     * caller to skip *storing* such fixes while waiting out [pauseAfterMillis]: they get deleted
     * retroactively once the pause actually triggers anyway, this only avoids the extra writes/segment
     * churn in the meantime. Purely advisory — never mutates state.
     */
    fun isWithinStationaryEscapeHatch(
        lat: Double,
        lon: Double,
        accuracyMeters: Float?,
    ): Boolean {
        if (!isCandidateStationary) return false
        val la = anchorLat ?: return false
        val lo = anchorLon ?: return false
        val distance = Geo.haversineMeters(la, lo, lat, lon)
        val threshold =
            AMBIGUOUS_BAND_MULTIPLIER * maxOf(driftThresholdMeters, ADAPTIVE_ACCURACY_MULTIPLIER * (accuracyMeters?.toDouble() ?: 0.0))
        return distance <= threshold
    }

    /**
     * Snaps the stationary anchor straight to [lat]/[lon]/[ts], as if a resume had just been confirmed
     * there, for a caller with independent, more authoritative evidence that real movement occurred at
     * this exact fix — [RecordingService.handleFix] calls this for every fix [TrackPointProcessor]
     * accepts within a segment that started via a genuine break (see its own `segmentNeedingAnchorSync`
     * doc for why a single one-shot call on just the break's first fix is not enough), regardless of
     * what this detector's own drift/Doppler heuristics concluded about that very same fix.
     *
     * Necessary because this detector's own anchor is driven by a DIFFERENT, coarser threshold than
     * [TrackPointProcessor]'s storage gate (a `max(driftThresholdMeters, accuracy-scaled)` radius, up to
     * [AMBIGUOUS_BAND_MULTIPLIER] wide and gated behind [DRIFT_RESUME_STREAK] consecutive fixes, versus
     * [TrackPointProcessor.MIN_STORE_DISPLACEMENT_METERS]'s few metres) and can legitimately lag behind
     * real, already-stored movement — most visibly right after a resumed trip's session gap or this same
     * detector's own long stationary window, where a Doppler-median window still full of near-zero
     * samples from JUST BEFORE the gap can veto this detector's own resume confirmation ([onFix]'s
     * `stationaryByDoppler`) well past the point [TrackPointProcessor] already committed a whole new
     * segment to disk — and can keep vetoing it fix after fix for as long as no fix in the burst reports
     * a fresh, non-null speed to flush that stale window. Left uncorrected, a later purge keyed off
     * [anchorTimestampMillis] (see `RecordingService.cleanUpStationaryJitter`) would delete that entire
     * new segment's real points as if they were stale jitter accumulated before a pause.
     * [StationaryPurgeAnchor] is the purge's own, independent backstop for whatever this call does not
     * already cover (in particular, a segment that gains more real points via a timing race while the
     * purge coroutine is itself in flight — see that class's own doc).
     */
    fun forceAnchor(
        lat: Double,
        lon: Double,
        ts: Long,
    ) {
        confirmResume(lat, lon, ts)
    }

    fun reset() {
        anchorLat = null
        anchorLon = null
        anchorTs = 0L
        isPaused = false
        isCandidateStationary = false
        highSpeedStreak = 0
        driftStreak = 0
        recentSpeedsMps.clear()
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
     * Re-anchors at [lat]/[lon]/[ts] and resets the flags that go with a confirmed (or assumed)
     * resume of movement — the block shared by [onFix]'s two resume branches and [forceAnchor].
     * [resetDriftStreak] defaults to true; [onFix]'s very-first-fix branch passes false, since
     * [driftStreak] is already 0 there (no prior anchor to have accumulated one against) and that
     * branch never explicitly reset it even before this extraction — kept as-is rather than folded
     * into the same reset every other call site does.
     */
    private fun confirmResume(
        lat: Double,
        lon: Double,
        ts: Long,
        resetDriftStreak: Boolean = true,
    ) {
        anchor(lat, lon, ts)
        isCandidateStationary = false
        highSpeedStreak = 0
        if (resetDriftStreak) driftStreak = 0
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
         *  a fix at or beyond it is unambiguous movement and re-anchors immediately, matching the
         *  escape hatch's own widened radius so both mechanisms agree on what still counts as "maybe
         *  jitter, don't commit yet". */
        const val AMBIGUOUS_BAND_MULTIPLIER = 2.0
        const val DRIFT_RESUME_STREAK = 2
    }
}
