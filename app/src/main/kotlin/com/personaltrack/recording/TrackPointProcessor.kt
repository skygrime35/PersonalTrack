package com.personaltrack.recording

import com.personaltrack.core.Geo
import com.personaltrack.core.INTERRUPTION_SEGMENT_STEP
import com.personaltrack.core.MAX_MOVING_GAP_MILLIS
import com.personaltrack.data.db.TrackPointEntity
import com.personaltrack.stats.RobustSpeedPeak
import com.personaltrack.stats.SpeedEngine
import com.personaltrack.stats.smoothing.LiveSmoothedTotals

/**
 * Pure, stateful store decision for the fixes [FixPipeline] submits (ADR 0006): **every fix the
 * fused provider delivers is stored**, except
 *  - a fix whose accuracy exceeds the sanity ceiling [MAX_ACCURACY_METERS] (see there);
 *  - a duplicate or out-of-order fix (`ts` not after the last stored one: a provider replay);
 *  - a corrupt teleport ([isTeleport]) that the next fix does not confirm.
 * Fixes during an auto-pause reach this class only on resume, the departure first ([FixPipeline]
 * holds them back).
 *
 * **No quality gate.** 0.18.0 also applied dynamic accuracy caps, a warm-up cap, an implied-speed
 * rejection at 70 m/s and an anchored minimum-displacement gate. Each was a one-shot, irreversible
 * decision made from the past alone, and each turned into holes, chords or lost corners
 * (`AGENTS/errors/recording/2026-09-11-quality-gates-shred-trace-into-holes.md`). The raw fix is
 * now kept and the read side ([com.personaltrack.stats.smoothing.RobustTrackSmoother]) down-weights
 * a poor or multipath fix instead of deleting it.
 *
 * **Segments** break only on a real hole: a stored-to-stored gap longer than
 * [SEGMENT_GAP_MULTIPLIER] times the effective request interval, at least [SEGMENT_GAP_FLOOR_MILLIS]
 * (fixes stopped arriving, or arrived past the ceiling), which also covers every auto-pause since a pause lasts at least two minutes, and
 * the resume of a completed trip ([seed]'s `forceSegmentBreakOnNextFix`). A hole of up to [MAX_MOVING_GAP_MILLIS] at a stop
 * is no break ([isStillHole], since 2026-11-01): a 15.2 s hole at a car park opened a segment of five still network fixes,
 * a phantom with a dashed join on each side.
 *
 * **Distance and moving time** are those of the smoothed geometry, maintained incrementally by
 * [LiveSmoothedTotals]: the same definition ([com.personaltrack.stats.smoothing.SmoothedTotals])
 * [TripFinalizer] applies to the stored points at stop, so the live figure is the final one.
 */
class TrackPointProcessor {
    private var lastStored: StoredFix? = null
    private var currentSegment: Int = 0
    private val totals = LiveSmoothedTotals()

    /**
     * Robust peak of the stored fixes' speed samples, the rule [SpeedEngine.topSpeedMps] applies to
     * the persisted points: the same per-fix sample ([SpeedEngine.plausibleSpeedBetween]) in the same
     * segment, streamed through a 3-sample median, so the live value equals the stored one.
     */
    private var topSpeed = RobustSpeedPeak()

    private var pendingOutlier: StoredFix? = null
    private var outlierStreak: Int = 0

    /** Set by [seed]'s `forceSegmentBreakOnNextFix`, consumed by the next stored fix. */
    private var pendingSegmentBreak: Boolean = false

    /** Set by [seed]'s `interrupted`, consumed by the next stored fix: a break there is an interruption. */
    private var pendingInterruption: Boolean = false

    /**
     * Rebuilds the state from the points already persisted for the trip: service restart mid-trip,
     * the resume of a COMPLETED trip ([RecordingControllerImpl.resumeInternal]), or the cleaned list
     * left by the auto-pause purge. One full smoothing (see [LiveSmoothedTotals.reset]).
     *
     * [forceSegmentBreakOnNextFix]: true only when reopening a COMPLETED trip, whose new session must
     * start a new segment even when it resumes within the break gap.
     *
     * [interrupted]: the recording was interrupted before these points' successor (a resume or a service restart on a trip
     * already recording, not an auto-pause purge): the next segment break steps the segment by
     * [com.personaltrack.core.INTERRUPTION_SEGMENT_STEP], so the totals never take that gap for a hole crossed while moving
     * ([com.personaltrack.stats.smoothing.HoleChords]). A forced break is always an interruption.
     */
    fun seed(
        points: List<TrackPointEntity>,
        forceSegmentBreakOnNextFix: Boolean = false,
        interrupted: Boolean = false,
    ) {
        lastStored = points.lastOrNull()?.let { StoredFix(it.lat, it.lon, it.ts, it.accuracyMeters, it.speedMps, it.speedAccuracyMps) }
        currentSegment = points.lastOrNull()?.segment ?: 0
        totals.reset(points)
        val peak = RobustSpeedPeak()
        SpeedEngine.plausibleSpeedSamples(points).values.forEach { samples -> samples.forEach(peak::accept) }
        topSpeed = peak
        pendingOutlier = null
        outlierStreak = 0
        pendingSegmentBreak = forceSegmentBreakOnNextFix
        pendingInterruption = interrupted || forceSegmentBreakOnNextFix
        storedSinceSeed = 0
    }

    /** The next stored fix is the resume of an auto-pause: its gap from the last stored point breaks the segment by the
     *  gap rule alone, never joined as a hole at a stop ([isStillHole]: a departure from the stop is still at the stop). */
    fun resumingFromPause() {
        resuming = true
    }

    /** Set by [resumingFromPause], consumed by the next stored fix. */
    private var resuming: Boolean = false

    /** Smoothed distance of everything stored so far. Read back by a caller that re-[seed]s. */
    val currentDistanceMeters: Double
        get() = totals.distanceMeters

    /** Moving time of everything stored so far; same use as [currentDistanceMeters]. */
    val currentMovingTimeMillis: Long
        get() = totals.movingTimeMillis

    /** The segment of the last stored point: a stored fix reporting another one started a segment. */
    val activeSegment: Int
        get() = currentSegment

    /** Number of fixes stored since the last [seed]: lets a caller tell whether one slipped in. */
    var storedSinceSeed: Int = 0
        private set

    /**
     * Robust top speed of the stored fixes (see [topSpeed]): the live Stats record and HUD value, equal
     * to [SpeedEngine.topSpeedMps] over the same points.
     */
    val currentTopSpeedMps: Double
        get() = topSpeed.value

    /**
     * Returns the point to store, or null when the fix is not stored (see the class doc). [deliveredThroughout]: the caller
     * saw the provider deliver over the gap since the last stored fix, fixes refused at the ceiling included (a departure
     * released by [FixPipeline]), so a gap of up to [MAX_MOVING_GAP_MILLIS] is no hole.
     */
    fun process(
        fix: RawFix,
        intervalMillis: Long,
        deliveredThroughout: Boolean = false,
    ): ProcessedPoint? {
        if (exceedsAccuracyCeiling(fix.accuracyMeters)) return null
        val previous = lastStored
        var continuesPrevious = false
        if (previous != null) {
            if (fix.ts <= previous.ts) return null
            if (isTeleport(previous.lat, previous.lon, previous.ts, fix)) {
                if (!recoversFromOutlierStreak(fix)) return null
            } else {
                pendingOutlier = null
                outlierStreak = 0
            }
            val gap = fix.ts - previous.ts
            val stillHole = !resuming && isStillHole(previous, fix, gap)
            val delivered = deliveredThroughout && !resuming && gap <= MAX_MOVING_GAP_MILLIS
            continuesPrevious = !pendingSegmentBreak && (gap <= segmentGapMillis(intervalMillis) || stillHole || delivered)
            if (!continuesPrevious) currentSegment += if (pendingInterruption) INTERRUPTION_SEGMENT_STEP else 1
            pendingSegmentBreak = false
            pendingInterruption = false
            resuming = false
        }
        recordSpeedSample(previous.takeIf { continuesPrevious }, fix)
        lastStored = StoredFix(fix.lat, fix.lon, fix.ts, fix.accuracyMeters, fix.speedMps, fix.speedAccuracyMps)
        storedSinceSeed++
        val point = fix.toPoint(currentSegment)
        totals.append(point)
        return ProcessedPoint(point, totals.distanceMeters, totals.movingTimeMillis)
    }

    /**
     * Feeds the top speed the stored [fix] contributes, exactly as [SpeedEngine] samples a stored
     * point: its device speed, or the distance over the gap from [previous] when [previous] is in the
     * same segment (null at a segment start, where only the device speed counts).
     */
    private fun recordSpeedSample(
        previous: StoredFix?,
        fix: RawFix,
    ) {
        val sample =
            if (previous != null) {
                SpeedEngine.plausibleSpeedBetween(previous.ts, previous.lat, previous.lon, fix.ts, fix.lat, fix.lon, fix.speedMps)
            } else {
                SpeedEngine.rawSpeedIfPlausible(fix.speedMps)
            }
        sample?.let(topSpeed::accept)
    }

    /**
     * Streak recovery of [isTeleport]: a fix consistent with the previous rejected one means the
     * *stored* reference was the stale side (a relocation after a long tunnel, or a stored glitch),
     * so it is accepted rather than rejected forever. A lone glitch is followed by a fix consistent
     * with the stored point again, which resets the streak.
     */
    private fun recoversFromOutlierStreak(fix: RawFix): Boolean {
        val anchor = pendingOutlier
        outlierStreak = if (anchor != null && !isTeleport(anchor.lat, anchor.lon, anchor.ts, fix)) outlierStreak + 1 else 1
        pendingOutlier = StoredFix(fix.lat, fix.lon, fix.ts, fix.accuracyMeters, fix.speedMps, fix.speedAccuracyMps)
        if (outlierStreak < OUTLIER_RECOVERY_STREAK) return false
        pendingOutlier = null
        outlierStreak = 0
        return true
    }

    private data class StoredFix(
        val lat: Double,
        val lon: Double,
        val ts: Long,
        val accuracyMeters: Float?,
        val speedMps: Float?,
        val speedAccuracyMps: Float?,
    )

    /**
     * A hole of at most [MAX_MOVING_GAP_MILLIS] at a stop: the stored fix before it and [fix] after it both read a Doppler
     * standstill (under [STILL_HOLE_MPS], or within the reading's own accuracy) or no speed at all, and lie within the larger
     * of their two accuracies of each other. The receiver did not move across it, so the new fix continues the segment; any
     * longer hole, a reading of movement on either side, or a join past the accuracy still breaks it. A side without a
     * speed (a network fix) counts as still since 2026-11-10: at a destination with auto-pause off, network fixes 16-54 s
     * apart around fixes refused at the ceiling broke 13 segments in 40 minutes (owner's 2026-11-09 trip); the join within
     * the accuracy is then the whole test, and a drive's breaks keep their GNSS side reading 5-21 m/s.
     */
    private fun isStillHole(
        previous: StoredFix,
        fix: RawFix,
        gap: Long,
    ): Boolean {
        if (gap > MAX_MOVING_GAP_MILLIS) return false
        if (!readsStill(previous.speedMps, previous.speedAccuracyMps) || !readsStill(fix.speedMps, fix.speedAccuracyMps)) return false
        val accuracy = maxOf(previous.accuracyMeters ?: return false, fix.accuracyMeters ?: return false).toDouble()
        return Geo.haversineMeters(previous.lat, previous.lon, fix.lat, fix.lon) <= accuracy
    }

    private fun readsStill(
        speedMps: Float?,
        speedAccuracyMps: Float?,
    ): Boolean = speedMps == null || speedMps < STILL_HOLE_MPS || (speedAccuracyMps != null && speedMps <= speedAccuracyMps)

    data class RawFix(
        val lat: Double,
        val lon: Double,
        val ts: Long,
        val accuracyMeters: Float? = null,
        val altitude: Double? = null,
        val speedMps: Float? = null,
        val speedAccuracyMps: Float? = null,
        val bearingDeg: Float? = null,
        /** Raw extras (schema v7), stored for later analysis only: nothing reads them back. */
        val verticalAccuracyMeters: Float? = null,
        val provider: String? = null,
    ) {
        /** The stored row for this fix, minus the trip id, which only the service knows. */
        fun toPoint(segment: Int): TrackPointEntity =
            TrackPointEntity(
                tripId = 0L,
                ts = ts,
                lat = lat,
                lon = lon,
                altitude = altitude,
                accuracyMeters = accuracyMeters,
                speedMps = speedMps,
                segment = segment,
                speedAccuracyMps = speedAccuracyMps,
                bearingDeg = bearingDeg,
                verticalAccuracyMeters = verticalAccuracyMeters,
                provider = provider,
            )
    }

    /** A stored fix ([point], `tripId` left to the caller) and the trip's totals once it counts. */
    data class ProcessedPoint(
        val point: TrackPointEntity,
        val cumulativeDistanceMeters: Double,
        val cumulativeMovingTimeMillis: Long,
    ) {
        val segment: Int get() = point.segment
    }

    companion object {
        /**
         * Sanity ceiling, not a quality gate. With GNSS in view the fused provider reports 3-30 m, and
         * Wi-Fi fixes indoors 10-50 m: those are kept and weighted by their accuracy on the read side.
         * Past 100 m the fix is a cell-grade network fallback, wider than any street: it carries no
         * trace shape, yet stored it would pull the raw view, the map's camera fit and the auto-pause
         * anchor hundreds of metres away. Rejecting it costs nothing the smoother could have used (its
         * weight there is 1 % of a 10 m fix's), and a run of them long enough to matter is a real loss
         * of signal, which the segment rule turns into a hole, as 0.18.0 did.
         */
        const val MAX_ACCURACY_METERS = 100f

        /** A stored-to-stored gap past this many effective request intervals is a hole (new segment)... */
        const val SEGMENT_GAP_MULTIPLIER = 3

        /** ...but never one shorter than this: a fused provider at 1 Hz indoors skips 7 s at a time, which
         *  three requested intervals (3 s) would shred into one-fix segments. */
        const val SEGMENT_GAP_FLOOR_MILLIS = 15_000L

        fun segmentGapMillis(intervalMillis: Long): Long = maxOf(intervalMillis * SEGMENT_GAP_MULTIPLIER, SEGMENT_GAP_FLOOR_MILLIS)

        /** A Doppler reading under this is a standstill for [isStillHole]: the smoother's still threshold. */
        const val STILL_HOLE_MPS = 0.5f

        /** Consecutive mutually consistent teleports after which the new position is accepted. */
        const val OUTLIER_RECOVERY_STREAK = 2

        fun exceedsAccuracyCeiling(accuracyMeters: Float?): Boolean = accuracyMeters != null && accuracyMeters > MAX_ACCURACY_METERS

        /**
         * Corrupt data, not movement: farther than [Geo.TELEPORT_DISTANCE_METERS_WITHOUT_DT] from the
         * reference *and* faster than [Geo.MAX_PLAUSIBLE_SPEED_MPS] to get there, the definition
         * [Geo.plausibleDistanceMeters] applies to stored pairs. A 30-80 m multipath excursion or a
         * fast car never meets both, so they are stored and left to the smoother; only a chipset
         * glitch hundreds of metres off is held back, and only until the next fix confirms it. Kept
         * at record time rather than left to the smoother because the smoother is not the only
         * reader: the raw view, the GPX export and the map's camera fit would all jump to it.
         */
        internal fun isTeleport(
            fromLat: Double,
            fromLon: Double,
            fromTs: Long,
            fix: RawFix,
        ): Boolean {
            val distance = Geo.haversineMeters(fromLat, fromLon, fix.lat, fix.lon)
            if (distance <= Geo.TELEPORT_DISTANCE_METERS_WITHOUT_DT) return false
            val seconds = (fix.ts - fromTs) / 1000.0
            return seconds <= 0.0 || distance / seconds > Geo.MAX_PLAUSIBLE_SPEED_MPS
        }
    }
}
