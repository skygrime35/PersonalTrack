package com.personaltrack.recording

import com.personaltrack.core.Geo
import com.personaltrack.data.db.TrackPointEntity

/**
 * Pure, stateful pipeline turning raw GPS fixes into stored points. Beyond the base accuracy/segment
 * logic it applies three trace-fidelity refinements, in order:
 *  - **warm-up gate**: the very first fix of a trip (before any point has been accepted) must clear
 *    [WARMUP_MAX_ACCURACY_METERS], since the first fixes after a cold GPS start are typically
 *    cell/wifi-derived. Bounded by [WARMUP_WINDOW_MILLIS] measured from the first fix ever seen, so a
 *    slow lock never leaves the trace with a long hole at the start — past the window whatever is
 *    available is accepted (still capped by the absolute [MAX_ACCURACY_METERS] ceiling).
 *  - **implausible-jump rejection**: once a previous point exists, a fix implying a physically
 *    impossible speed from it (> [MAX_IMPLIED_SPEED_MPS]) is dropped rather than stored. A short
 *    streak of mutually consistent rejected fixes still recovers (accepts) instead of rejecting
 *    forever — see [recoversFromOutlierStreak] — so a genuine relocation (e.g. GPS reacquisition
 *    after a tunnel) is not permanently stuck against a stale reference point.
 *  - **dynamic accuracy cap**: for fixes that pass the jump check, the allowed accuracy tightens
 *    below the hard ceiling depending on how fast the device is apparently moving — stationary fixes
 *    get the strictest cap since they would otherwise smear the trace with jitter the auto-pause
 *    anchor has not caught yet (it only kicks in after [AutoPauseDetector.DEFAULT_PAUSE_AFTER_MILLIS]).
 *    The GPS chip's own (Doppler-derived) [RawFix.speedMps] is preferred over the position-implied
 *    speed when available, since differencing two still-noisy positions is exactly the least reliable
 *    signal at low speed — using it to gate accuracy would be circular.
 *  - **anchored minimum-displacement gate**: once a fix clears the checks above, it is only actually
 *    stored (and only then does it become the new anchor, [lastPoint]) if it moved at least
 *    `max(`[MIN_STORE_DISPLACEMENT_METERS]`, `[STORE_DISPLACEMENT_ACCURACY_MULTIPLIER]` * accuracy)`
 *    from the current anchor. Below that, the fix is silently ignored and [lastPoint] stays put, so
 *    the *next* fix is compared against the SAME anchor rather than the ignored one. This is the fix
 *    for stationary GPS jitter: a fix-to-fix (as opposed to anchor-based) distance sum never cancels
 *    out — every noisy pair adds a positive distance, so a device sitting still still accrues a random
 *    walk of "distance". Anchoring the comparison breaks that: noise that never crosses the threshold
 *    never moves the anchor, so it never compounds; a real, sustained displacement is monotone against
 *    a fixed anchor and crosses the threshold within a fix or two, so no real movement is lost, only
 *    coalesced onto fewer stored points.
 *
 * The hard ceiling and dynamic caps (not the warm-up cap, nor the jump-speed limit, nor the
 * minimum-displacement gate) come from [precisionMode], mutable at runtime so toggling ultra-precision
 * mid-session ([PrecisionMode.ULTRA]) only swaps which thresholds the *same* single code path above
 * applies — it never resets [lastPoint]/[currentSegment]/the outlier streak.
 *
 * None of these rejections mutate [lastPoint] / [currentSegment] / [totalDistanceMeters]: a rejected
 * fix (including one gated by the minimum-displacement check) is invisible to the segment/distance
 * state machine, so it can never fabricate a spurious segment break or phantom distance. The one
 * exception is [lastConsideredTs], which tracks *every* fix that reaches the minimum-displacement
 * check (stored or not) — see the two-gap distinction below.
 *
 * [ProcessedPoint.segment] increments across GPS gaps/pauses (delta between *stored* points over
 * `3 * intervalMillis`), and keeps running totals. Both distance and moving time only accumulate
 * within the same segment: a segment break's `distance`/`gapMillis` span the PREVIOUS anchor across
 * the gap (GPS loss, auto-pause, or a resumed trip's old-session-to-new-session jump), not real
 * travelled distance or "hors pauses" time, so neither must be counted for that transition — only
 * [TripFinalizer] (which mirrors this same segment-scoped summation over the persisted points) needs
 * to agree with this live running total, not the other way around.
 *
 * Two distinct notions of "gap" feed those totals, and conflating them would either fabricate segment
 * breaks or blur moving time:
 *  - **segment breaks** use `gapSinceLastConsidered` (this fix's ts minus [lastConsideredTs]): the
 *    real cadence of fixes *examined* by the pipeline, whether ultimately stored or gated by the
 *    minimum-displacement check. A run of below-threshold fixes never widens this gap beyond the real
 *    fix interval, so the gate above can never itself fabricate a false tunnel/GPS-loss segment break.
 *  - **moving time** uses `gapMillis` (this fix's ts minus the anchor [lastPoint]'s ts, i.e. the
 *    ordinary anchor-to-fix gap): whether a point is stored every tick or only every other tick (some
 *    skipped by the gate), the sum of moving-time increments across a segment telescopes to exactly
 *    `lastStoredTs - firstStoredTsOfSegment`, so real elapsed moving time is never inflated or lost by
 *    how many fixes the gate silently skipped in between.
 */
class TrackPointProcessor(precisionMode: PrecisionMode = PrecisionMode.STANDARD) {
    /** Swappable mid-session (ultra-precision toggle); never touches any other field. */
    var precisionMode: PrecisionMode = precisionMode

    private var lastPoint: StoredFix? = null
    private var currentSegment: Int = 0
    private var totalDistanceMeters: Double = 0.0
    private var totalMovingTimeMillis: Long = 0L

    /** Max of [RawFix.speedMps] across every *accepted* fix of the session/trip (device-reported
     *  value only, never a derived one — see [currentTopSpeedMps]). */
    private var topSpeedMps: Double = 0.0

    private var warmupStartTs: Long? = null
    private var pendingOutlier: StoredFix? = null
    private var outlierStreak: Int = 0

    /** Ts of the last fix that reached the minimum-displacement check, stored or not — distinct from
     *  [lastPoint]'s ts (the anchor, which only moves on an actual store). Feeds `gapSinceLastConsidered`
     *  in [process]; see the class doc for why segment breaks must use this instead of the anchor gap. */
    private var lastConsideredTs: Long? = null

    /** Set by [seed]'s `forceSegmentBreakOnNextFix`, consumed by the next fix that reaches the
     *  segment-break decision in [process] (accepted or not — a fix rejected earlier, e.g. by the
     *  minimum-displacement gate, never reaches that decision and leaves this flag untouched). Exists
     *  because a resumed trip's very first live fix is often a provider replay of a position nearly
     *  identical to the old session's last stored point: the displacement gate correctly rejects it,
     *  but it still advances [lastConsideredTs] (by design, see the class doc), which silently hides
     *  the real inter-session time gap from the ordinary `gapSinceLastConsidered` check. Forcing the
     *  break explicitly instead of relying on that check sidesteps the masking entirely — the plain
     *  recording/restart path never sets this, so its behaviour is untouched. */
    private var pendingSegmentBreak: Boolean = false

    /** Rebuilds internal state from points already persisted for the trip (service restart mid-trip, or
     *  [RecordingControllerImpl.resumeInternal] reopening a COMPLETED trip). A resumed trip's points can
     *  span two runs (old session, new session) separated by however long the trip sat completed in
     *  between: distanceMeters, like movingTimeMillis right below, only sums within the same `segment`
     *  so that gap is never counted as travelled distance — same segment-scoped semantics as
     *  [TripFinalizer.finalize] and the live [process] path.
     *
     *  [forceSegmentBreakOnNextFix] additionally arms [pendingSegmentBreak] (see its own doc): pass true
     *  only when reopening a COMPLETED trip ([RecordingControllerImpl.resumeInternal]'s case), never for
     *  an ordinary mid-trip service restart, where the segment/distance state the persisted points
     *  already encode is exactly right and forcing an extra break would be wrong. */
    fun seed(
        points: List<TrackPointEntity>,
        forceSegmentBreakOnNextFix: Boolean = false,
    ) {
        lastPoint = points.lastOrNull()?.let { StoredFix(it.lat, it.lon, it.ts) }
        currentSegment = points.lastOrNull()?.segment ?: 0
        totalDistanceMeters =
            points.zipWithNext().sumOf { (a, b) ->
                // Plausibility-gated (see Geo.plausibleDistanceMeters's own doc): unlike live process(),
                // which rejects a whole implausible fix outright, this only ever sees points already
                // persisted, so it can only choose whether to count a pair — same protection against a
                // single corrupted stored point inflating the re-seeded running total.
                if (a.segment == b.segment) Geo.plausibleDistanceMeters(a.lat, a.lon, a.ts, b.lat, b.lon, b.ts) else 0.0
            }
        totalMovingTimeMillis =
            points.zipWithNext().sumOf { (a, b) -> if (a.segment == b.segment) (b.ts - a.ts) else 0L }
        // Max of the persisted points' own device-reported speed — mirrors process()'s accepted-fix
        // rule (see topSpeedMps's own doc): only non-null readings count, nulls are skipped rather
        // than treated as zero.
        topSpeedMps = points.mapNotNull { it.speedMps }.maxOfOrNull { it.toDouble() } ?: 0.0
        // Same base as lastPoint's ts. Accepted limitation: a restart mid-window forgets any pending
        // below-threshold skip streak (same class of limitation as pendingOutlier/outlierStreak below,
        // already not restored by seed() today) — at worst, one post-restart fix fabricates a segment
        // break it would not have triggered without the restart. Rare and bounded.
        lastConsideredTs = points.lastOrNull()?.ts
        pendingSegmentBreak = forceSegmentBreakOnNextFix
    }

    /** The active hard ceiling for the current [precisionMode] (see [Thresholds]); exposed so callers
     *  doing their own coarse pre-filtering (e.g. before auto-pause) reuse the same numbers instead of
     *  hard-coding a mode-unaware constant. */
    val currentMaxAccuracyMeters: Float
        get() = thresholds.maxAccuracyMeters

    /** Current cumulative distance, i.e. what the next [ProcessedPoint] would report; exposed so a
     *  caller that retroactively [seed]s from a cleaned-up point list (e.g. after deleting stationary
     *  jitter) can re-sync a live snapshot to the exact same number, rather than recomputing it
     *  separately and risking it drifting from this class's own state. */
    val currentDistanceMeters: Double
        get() = totalDistanceMeters

    /** Current cumulative moving time, i.e. what the next [ProcessedPoint] would report; same
     *  re-sync use case as [currentDistanceMeters] (see there) — a caller re-[seed]ing from a
     *  cleaned-up point list reads this back instead of recomputing it separately. */
    val currentMovingTimeMillis: Long
        get() = totalMovingTimeMillis

    /** The segment already committed to [lastPoint], i.e. what a fix would need to differ from to
     *  count as starting a NEW one. Exposed so a caller (see [RecordingService.handleFix]) can capture
     *  this immediately before calling [process] and diff it against the returned
     *  [ProcessedPoint.segment] afterwards, to detect precisely when THIS fix is the one that just
     *  started a new segment — needed to keep [AutoPauseDetector]'s own, independently-thresholded
     *  anchor from lagging behind real, already-stored movement across that break (see
     *  [AutoPauseDetector.forceAnchor]'s doc for why that lag is possible at all). */
    val activeSegment: Int
        get() = currentSegment

    /** Max device-reported [RawFix.speedMps] across every fix [process] has accepted so far (or that
     *  [seed] restored from persisted points) — powers the Stats screen's real-time Speed section
     *  (see [com.personaltrack.recording.RecordingSnapshot.topSpeedMps]). Deliberately not a derived
     *  (position/Δt) speed: a rejected fix (bad accuracy, implausible jump, below the
     *  minimum-displacement floor) never reaches this, so it inherits the same protection against a
     *  single corrupted fix that the rest of this class already gives distance/moving time. */
    val currentTopSpeedMps: Double
        get() = topSpeedMps

    private val thresholds: Thresholds
        get() =
            when (precisionMode) {
                PrecisionMode.STANDARD -> Thresholds(MAX_ACCURACY_METERS, MOVING_MAX_ACCURACY_METERS, STATIONARY_MAX_ACCURACY_METERS)
                PrecisionMode.ULTRA ->
                    Thresholds(ULTRA_MAX_ACCURACY_METERS, ULTRA_MOVING_MAX_ACCURACY_METERS, ULTRA_STATIONARY_MAX_ACCURACY_METERS)
            }

    /** Returns the processed point to store, or null when the fix is rejected. */
    fun process(
        fix: RawFix,
        intervalMillis: Long,
    ): ProcessedPoint? {
        val active = thresholds
        // Absolute ceiling: never store a fix worse than this, in any state.
        if (fix.accuracyMeters != null && fix.accuracyMeters > active.maxAccuracyMeters) return null

        val previous = lastPoint
        if (previous == null) {
            if (!passesWarmupGate(fix)) return null
        } else {
            val gapMillis = fix.ts - previous.ts
            val distance = Geo.haversineMeters(previous.lat, previous.lon, fix.lat, fix.lon)
            val impliedSpeedMps = impliedSpeedMps(distance, gapMillis)

            if (impliedSpeedMps > MAX_IMPLIED_SPEED_MPS) {
                if (!recoversFromOutlierStreak(fix)) return null
            } else {
                pendingOutlier = null
                outlierStreak = 0
                val referenceSpeedMps = fix.speedMps?.toDouble() ?: impliedSpeedMps
                val accuracyCap =
                    if (referenceSpeedMps < STATIONARY_SPEED_THRESHOLD_MPS) {
                        active.stationaryMaxAccuracyMeters
                    } else {
                        active.movingMaxAccuracyMeters
                    }
                if (fix.accuracyMeters != null && fix.accuracyMeters > accuracyCap) return null
            }

            // Anchored minimum-displacement gate (see class doc). Every fix that reaches this point
            // updates lastConsideredTs, whether or not it ends up gated below.
            val consideredSinceTs = lastConsideredTs ?: previous.ts
            val gapSinceLastConsidered = fix.ts - consideredSinceTs
            lastConsideredTs = fix.ts
            val storeThreshold = maxOf(MIN_STORE_DISPLACEMENT_METERS, STORE_DISPLACEMENT_ACCURACY_MULTIPLIER * (fix.accuracyMeters ?: 0f))
            if (distance < storeThreshold) return null

            // A segment break (GPS gap, auto-pause, or a resumed trip's old-session-to-new-session
            // jump) must not count `distance` — that value is the span from the PREVIOUS anchor across
            // the gap, not real travelled distance — same reasoning that already excludes it from
            // totalMovingTimeMillis below. The point itself is still stored and becomes the new anchor
            // either way (see lastPoint assignment after this block). pendingSegmentBreak (see its own
            // doc) forces this independently of gapSinceLastConsidered, for the one case where that
            // time-based check can be silently masked; it is consumed here, by whichever fix is the
            // first to actually reach this point (accepted fixes only — see the early returns above).
            val isNewSegment = pendingSegmentBreak || gapSinceLastConsidered > intervalMillis * SEGMENT_GAP_MULTIPLIER
            pendingSegmentBreak = false
            if (isNewSegment) {
                currentSegment++
            } else {
                totalMovingTimeMillis += gapMillis
                totalDistanceMeters += distance
            }
        }

        val segment = currentSegment
        lastPoint = StoredFix(fix.lat, fix.lon, fix.ts)
        // Every early return above happens before this line, so only a genuinely accepted fix ever
        // reaches it — see currentTopSpeedMps's own doc for why that matters.
        fix.speedMps?.let { topSpeedMps = maxOf(topSpeedMps, it.toDouble()) }
        return ProcessedPoint(
            lat = fix.lat,
            lon = fix.lon,
            ts = fix.ts,
            altitude = fix.altitude,
            accuracyMeters = fix.accuracyMeters,
            speedMps = fix.speedMps,
            segment = segment,
            cumulativeDistanceMeters = totalDistanceMeters,
            cumulativeMovingTimeMillis = totalMovingTimeMillis,
        )
    }

    private fun passesWarmupGate(fix: RawFix): Boolean {
        val accuracy = fix.accuracyMeters
        val startTs = warmupStartTs ?: fix.ts.also { warmupStartTs = it }
        val withinWindow = fix.ts - startTs < WARMUP_WINDOW_MILLIS
        return !(withinWindow && accuracy != null && accuracy > WARMUP_MAX_ACCURACY_METERS)
    }

    /**
     * Tracks a small sliding window of a single anchor fix: consecutive implausible fixes consistent
     * with each other (i.e. describing the same real position, not independent noise) accumulate a
     * streak; once [OUTLIER_RECOVERY_STREAK] is reached the *current* fix is accepted against the
     * frozen [lastPoint], so a genuine large jump does not get rejected forever.
     */
    private fun recoversFromOutlierStreak(fix: RawFix): Boolean {
        val anchor = pendingOutlier
        val speedFromAnchor = anchor?.let { impliedSpeedMps(Geo.haversineMeters(it.lat, it.lon, fix.lat, fix.lon), fix.ts - it.ts) }
        val consistentWithAnchor = speedFromAnchor != null && speedFromAnchor <= MAX_IMPLIED_SPEED_MPS
        outlierStreak = if (consistentWithAnchor) outlierStreak + 1 else 1
        pendingOutlier = StoredFix(fix.lat, fix.lon, fix.ts)
        if (outlierStreak >= OUTLIER_RECOVERY_STREAK) {
            pendingOutlier = null
            outlierStreak = 0
            return true
        }
        return false
    }

    /** Zero/negative elapsed time with real displacement reads as an instant teleport (rejected). */
    private fun impliedSpeedMps(
        distanceMeters: Double,
        gapMillis: Long,
    ): Double {
        if (gapMillis <= 0) return if (distanceMeters > 0.0) Double.MAX_VALUE else 0.0
        return distanceMeters / (gapMillis / 1000.0)
    }

    private data class StoredFix(val lat: Double, val lon: Double, val ts: Long)

    private data class Thresholds(
        val maxAccuracyMeters: Float,
        val movingMaxAccuracyMeters: Float,
        val stationaryMaxAccuracyMeters: Float,
    )

    /** Selects which accuracy threshold set [process] applies; see the class doc for what stays fixed. */
    enum class PrecisionMode { STANDARD, ULTRA }

    data class RawFix(
        val lat: Double,
        val lon: Double,
        val ts: Long,
        val accuracyMeters: Float? = null,
        val altitude: Double? = null,
        val speedMps: Float? = null,
    )

    data class ProcessedPoint(
        val lat: Double,
        val lon: Double,
        val ts: Long,
        val altitude: Double?,
        val accuracyMeters: Float?,
        val speedMps: Float?,
        val segment: Int,
        val cumulativeDistanceMeters: Double,
        val cumulativeMovingTimeMillis: Long,
    )

    companion object {
        /** Hard ceiling: never store a fix worse than this, in any state. */
        const val MAX_ACCURACY_METERS = 50f

        /** Fine-grained cap once a reference point exists and the fix is not an implausible jump. */
        const val MOVING_MAX_ACCURACY_METERS = 35f
        const val STATIONARY_MAX_ACCURACY_METERS = 20f
        const val STATIONARY_SPEED_THRESHOLD_MPS = 0.5

        /** [PrecisionMode.ULTRA] variants: precision above all else, battery cost accepted (user opt-in). */
        const val ULTRA_MAX_ACCURACY_METERS = 30f
        const val ULTRA_MOVING_MAX_ACCURACY_METERS = 25f
        const val ULTRA_STATIONARY_MAX_ACCURACY_METERS = 15f

        /** First-ever fix of a trip: stricter cap, bounded by [WARMUP_WINDOW_MILLIS] so it never blanks the trace. */
        const val WARMUP_MAX_ACCURACY_METERS = 25f
        const val WARMUP_WINDOW_MILLIS = 30_000L

        /** Same cap [Geo.plausibleDistanceMeters] applies to stored-point distance summation — kept as
         *  its own named constant (this file's KDoc/tests read better locally-named) but defined in
         *  terms of the canonical value so the number itself lives in one place. */
        const val MAX_IMPLIED_SPEED_MPS = Geo.MAX_PLAUSIBLE_SPEED_MPS
        const val OUTLIER_RECOVERY_STREAK = 2

        const val SEGMENT_GAP_MULTIPLIER = 3

        /** Anchor-based minimum displacement before a fix is actually stored (see class doc). Below this,
         *  the fix is silently ignored — lastPoint/segment/distance stay frozen on the current anchor. */
        const val MIN_STORE_DISPLACEMENT_METERS = 6.0
        const val STORE_DISPLACEMENT_ACCURACY_MULTIPLIER = 0.7
    }
}
