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
 * twice the radius re-anchored, so a real trip resumed three times during a long indoor stay and stored its indoor wander.
 * While paused, movement must therefore be *confirmed over [RESUME_CONFIRM_MILLIS]*: a Doppler streak of
 * at least [PAUSED_DOPPLER_RESUME_STREAK] fixes lasting that long, or a drift streak (consecutive fixes
 * past the radius, none reading a still Doppler of its own or by the median) lasting that long with at
 * least [DRIFT_RESUME_STREAK] fixes past twice the radius. A duration rather than a count of fixes: a
 * glitch is a time phenomenon of the provider's filter, and two fixes mean 1 s at ultra-precision but 14 s
 * at 7 s. The later confirmation costs no trace, since [FixPipeline] stores the departure it held back.
 * Before the pause the reactive rules stay: they only re-anchor, i.e. postpone a pause, and a stricter
 * re-anchor would pause stop-and-go traffic between short moves.
 *
 * **A paused departure must be sustained and the positions must confirm it** (since 2026-11-01). During a long stationary night, the
 * test phone read Doppler bursts of 1-4 m/s at a confident speed accuracy for 9-30 s while its fused positions moved
 * with them (the provider integrates its own velocity, so speed and positions agree over such a burst) by 30-90 m at an
 * indoor accuracy of 15-50 m, then stopped or jumped back: 44 resumes over two nights. The confirmation therefore lasts
 * [RESUME_CONFIRM_MILLIS] (30 s: the bursts end sooner, a real departure goes on), and a Doppler resume also needs the
 * fixes since the start of its run of fast readings to have moved past max(drift threshold, twice their median accuracy)
 * at a median accuracy of [PAUSED_DOPPLER_MAX_ACCURACY_METERS] or better ([RecentFixes.confirmsMovement]): a phantom run
 * lasting 30 s or more (a 37 s "drive" at 20-95 m, a 20-minute circle at 35 m) is drawn by indoor fixes. The same
 * displacement test, over the last [REANCHOR_WINDOW_MILLIS], gates the Doppler re-anchor before a pause: 1-5 s bursts every minute or two kept an unpaused detector from ever pausing at 1 Hz. The
 * drift paths keep their own position evidence.
 *
 * **A walk the positions show re-anchors before a pause** (since the final wave of 2026-11-01). Walking into an indoor venue,
 * the test phone read 0.06-0.15 m/s while its fixes walked on 15-30 m ([RecentFixes.walksNow], the smoother's
 * `PositionWalks` test): the still Doppler vetoed every drift path, the detector paused 2 minutes after the walk's start and
 * purged the walk to the stop point that came 70 s later. Such a window now re-anchors like any movement, so the pause comes
 * 2 minutes after the walk ends and keeps it. While paused it does not resume (a confirmed departure still decides).
 *
 * **While paused, a Doppler reading within its own accuracy is no evidence of movement** (since 2026-10-20).
 * Indoors the provider also reads bursts of 4-5 fixes at 1.0-2.4 m/s over 9-15 s, past the 8 s confirmation,
 * each with a speed accuracy of 2.7-7.6 m/s, i.e. at or above the speed it qualifies; a real trip resumed
 * four times during a long indoor stay on them. A paused fix whose `speedMps <= speedAccuracyMps` ([onFix]'s speedAccuracyMps;
 * nothing changes when it is null) is *uncertain*: it does not count toward the Doppler streak (neither does
 * it break it), within twice the radius it vetoes the drift streak like a still reading, and past twice the
 * radius it still counts toward the drift streak: a walker leaving a building under a large rounded speed
 * accuracy (1.5-1.9 m/s at 1.2 m/s) must still resume on the drift, while a burst whose positions jump 15-35 m
 * and come back cannot stay that far for the confirmation. The
 * departure of a Doppler resume starts at the first fix of the run of readings over [DOPPLER_RESUME_MPS],
 * uncertain ones included: a car pulling away under a rounded accuracy keeps its first metres.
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
    private var lastHighSpeedTs: Long = 0L

    /** First fix of the current run of readings over [DOPPLER_RESUME_MPS], certain or not (see the class doc). */
    private var fastRunSinceTs: Long = 0L
    private var fastRun: Boolean = false
    private var driftStreak: Int = 0
    private var departureSinceTs: Long = 0L
    private var lastDepartureTs: Long = 0L
    private var departureFixes: Int = 0
    private var departureBeyondBand: Int = 0
    private val recentSpeedsMps = ArrayDeque<Double>()
    private val recent = RecentFixes()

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

    /** Feeds one fix and returns the updated paused state. [accuracyMeters]/[speedMps]/[speedAccuracyMps] are
     *  optional so existing callers that only have lat/lon/ts keep the original flat-radius, position-only
     *  behavior. */
    fun onFix(
        lat: Double,
        lon: Double,
        ts: Long,
        accuracyMeters: Float? = null,
        speedMps: Float? = null,
        speedAccuracyMps: Float? = null,
    ): Boolean {
        recordSpeedSample(speedMps)
        recent.add(lat, lon, ts, accuracyMeters, speedMps)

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
        val uncertain = isPaused && speedMps != null && speedAccuracyMps != null && speedMps <= speedAccuracyMps
        val dip = isPaused && speedMps == 0f
        countHighSpeed(speedMps, uncertain, dip, ts)
        val stillFix = speedMps != null && speedMps < DOPPLER_STATIONARY_MPS
        val vetoed = stillFix || (uncertain && drift < ambiguousBandUpperBound)
        countDeparture(
            drift > adaptiveDriftThreshold && !stationaryByDoppler && !vetoed,
            drift >= ambiguousBandUpperBound,
            dip && drift > adaptiveDriftThreshold,
            ts,
        )
        val resumes =
            if (isPaused) {
                confirmedDepartureSince(ts)?.also { departureStartMillis = it } != null
            } else {
                val dopplerReanchor =
                    highSpeedStreak >= DOPPLER_RESUME_STREAK && recent.confirmsMovement(ts - REANCHOR_WINDOW_MILLIS, driftThresholdMeters)
                obviousMovement || driftStreak >= DRIFT_RESUME_STREAK || dopplerReanchor || recent.walksNow()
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

    /**
     * Starts paused, anchored at [lat]/[lon]/[ts]: a recording service restarted on a trip whose last stored
     * point is older than a pause would have been paused had it lived (see [FixPipeline.resumeAfterRestart]).
     */
    fun seedPaused(
        lat: Double,
        lon: Double,
        ts: Long,
    ) {
        confirmResume(lat, lon, ts)
        isPaused = true
    }

    fun reset() {
        anchorLat = null
        anchorLon = null
        anchorTs = 0L
        isPaused = false
        highSpeedStreak = 0
        fastRun = false
        driftStreak = 0
        departureFixes = 0
        departureBeyondBand = 0
        recentSpeedsMps.clear()
        recent.clear()
    }

    /** The Doppler streak: consecutive readings over [DOPPLER_RESUME_MPS], of which only the [uncertain] ones
     *  (paused, within their own accuracy) do not count, and a paused walking [dip] (see [isWalkingDip]) does not break. */
    private fun countHighSpeed(
        speedMps: Float?,
        uncertain: Boolean,
        dip: Boolean,
        ts: Long,
    ) {
        if (speedMps == null || speedMps <= DOPPLER_RESUME_MPS) {
            if (highSpeedStreak > 0 && isWalkingDip(dip, ts, lastHighSpeedTs)) return
            highSpeedStreak = 0
            fastRun = false
            return
        }
        if (!fastRun) fastRunSinceTs = ts
        fastRun = true
        if (uncertain) return
        if (highSpeedStreak == 0) highSpeedSinceTs = ts
        highSpeedStreak++
        lastHighSpeedTs = ts
    }

    /** The paused departure streak: consecutive fixes past the drift radius that no still Doppler vetoes, a walking
     *  dip past the radius ([dipPastRadius], see [isWalkingDip]) neither counting nor breaking it. */
    private fun countDeparture(
        pastRadius: Boolean,
        pastBand: Boolean,
        dipPastRadius: Boolean,
        ts: Long,
    ) {
        if (departureFixes > 0 && isWalkingDip(dipPastRadius, ts, lastDepartureTs)) return
        if (!pastRadius) {
            departureFixes = 0
            departureBeyondBand = 0
            return
        }
        if (departureFixes == 0) departureSinceTs = ts
        departureFixes++
        if (pastBand) departureBeyondBand++
        lastDepartureTs = ts
    }

    /**
     * A paused exact-zero reading within [WALKING_DIP_MILLIS] of the streak's last counted fix: the fused provider's
     * walking Doppler drops to exactly 0 for 1-11 s, which would otherwise restart a 30 s confirmation over and over.
     * Exact zeros only: the indoor bursts of the owner's nights were separated by readings of 0.05-0.3 m/s, never by
     * an exact 0 (none among 14 212 night fixes), so they still break the streaks.
     */
    private fun isWalkingDip(
        dip: Boolean,
        ts: Long,
        lastCountedTs: Long,
    ): Boolean = dip && ts - lastCountedTs <= WALKING_DIP_MILLIS

    /** While paused, movement confirmed over [RESUME_CONFIRM_MILLIS] by the Doppler (the fixes moved since its run
     *  began) or by the drift: the first fix of the confirming streak (the earlier one when both confirm; for the
     *  Doppler, of its run of fast readings), or null. */
    private fun confirmedDepartureSince(ts: Long): Long? {
        val byDoppler =
            highSpeedStreak >= PAUSED_DOPPLER_RESUME_STREAK && ts - highSpeedSinceTs >= RESUME_CONFIRM_MILLIS &&
                recent.confirmsMovement(fastRunSinceTs, driftThresholdMeters, PAUSED_DOPPLER_MAX_ACCURACY_METERS)
        val byDrift = departureBeyondBand >= DRIFT_RESUME_STREAK && ts - departureSinceTs >= RESUME_CONFIRM_MILLIS
        return when {
            byDoppler && byDrift -> minOf(fastRunSinceTs, departureSinceTs)
            byDoppler -> fastRunSinceTs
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
        fastRun = false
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

        /** While paused, how long a Doppler or drift streak must last to resume (see the class doc; 8 s until 2026-11-01). */
        const val RESUME_CONFIRM_MILLIS = 30_000L

        /** Before a pause, the window over which the fixes must confirm a Doppler re-anchor (see the class doc). */
        const val REANCHOR_WINDOW_MILLIS = 20_000L

        /** While paused, the median accuracy over which fixes cannot confirm a Doppler resume (see the class doc): the
         *  owner's night bursts carried 15-50 m indoors, every real Doppler departure of six trips 10.1 m at most. */
        const val PAUSED_DOPPLER_MAX_ACCURACY_METERS = 20.0

        /** Longest exact-zero walking dip that does not break a paused streak ([isWalkingDip]): the FLP dips last 1-11 s. */
        const val WALKING_DIP_MILLIS = 12_000L

        /** While paused, the fewest fixes over [DOPPLER_RESUME_MPS] a Doppler resume needs. */
        const val PAUSED_DOPPLER_RESUME_STREAK = 3
    }
}
