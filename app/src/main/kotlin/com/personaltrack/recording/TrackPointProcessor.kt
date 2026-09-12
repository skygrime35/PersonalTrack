package com.personaltrack.recording

import com.personaltrack.core.Geo
import com.personaltrack.data.db.TrackPointEntity

/**
 * Pure, stateful pipeline turning raw GPS fixes into stored points. Beyond the base accuracy/segment
 * logic it applies a chain of trace-fidelity gates, in this order — each one either accepts the fix or
 * drops it *without touching any state*, so a rejected fix is invisible to the segment/distance
 * machine downstream:
 *  1. **hard accuracy ceiling** ([MAX_ACCURACY_METERS]): never store a fix worse than this, in any
 *     state. The only gate that leaves [lastConsidered] untouched — see the two-gap note below.
 *  2. **GNSS quality gate** ([FixGates.passesSatelliteCount] / [FixGates.passesCn0]): satellites used
 *     and mean C/N0, when the fix reports them. A four-satellite floor and a 15 dB-Hz carrier-to-noise
 *     floor cut exactly the fixes whose *reported* accuracy still looks acceptable while the solution
 *     behind it is not. Both halves treat an empty reading as unknown rather than as a failure: the
 *     satellite status is sampled on its own callback, out of phase with the fix stream.
 *  3. **warm-up gate** (first fix of a trip only): must clear [WARMUP_MAX_ACCURACY_METERS], since the
 *     first fixes after a cold GPS start are typically cell/wifi-derived. Bounded by
 *     [WARMUP_WINDOW_MILLIS] measured from the first fix ever seen, so a slow lock never leaves the
 *     trace with a long hole at the start — past the window whatever is available is accepted (still
 *     capped by the absolute ceiling).
 *  4. **bearing-consistency gate** ([FixGates.bearingConsistent]): a fast fix whose own reported
 *     course points more than a right angle away from where it claims to have moved is a multipath
 *     sidestep, not travel. Measured from the previously *examined* fix ([lastConsidered]) and only
 *     while that reference is fresher than [FixGates.BEARING_GATE_MAX_REFERENCE_AGE_MILLIS]; against
 *     the frozen anchor instead, the gate fed itself — each rejection kept the anchor in place, which
 *     widened the next fix's implied direction, which made the next rejection likelier.
 *  5. **implausible-jump rejection**, now two tests sharing one recovery path:
 *     - the flat [MAX_IMPLIED_SPEED_MPS] backstop (anchor-to-fix implied speed), and
 *     - the **innovation gate**: the fix's 2-DOF Mahalanobis distance against [TrackKalmanFilter]'s
 *       prediction, rejected past [INNOVATION_CHI_SQUARE_GATE]. This is the sharper of the two,
 *       because it scales with how certain the filter currently is — a few metres of tolerance while
 *       standing still with a tight covariance, hundreds after a gap — where a flat speed ceiling is
 *       simultaneously too tight in one regime and too loose in the other. The flat cap stays as a
 *       backstop for the regime where the filter is deliberately uninformative (right after a
 *       re-seed, or past its coast horizon), where the chi-square is 0 by construction.
 *     Either way, a short streak of mutually consistent rejected fixes still recovers (accepts)
 *     instead of rejecting forever — see [recoversFromOutlierStreak] — so a genuine relocation (GPS
 *     reacquisition after a tunnel) is not permanently stuck against a stale reference point; on
 *     recovery the Kalman filter is re-seeded on the accepted fix rather than dragged to it. A
 *     recovered fix is *not* exempt from the accuracy cap below: recovery decides that a relocation
 *     is real, it says nothing about the quality of the fix describing it.
 *  6. **dynamic accuracy cap**: for fixes that pass the jump check, the allowed accuracy tightens
 *     below the hard ceiling depending on how fast the device is apparently moving — stationary fixes
 *     get the strictest cap since they would otherwise smear the trace with jitter the auto-pause
 *     anchor has not caught yet (it only kicks in after [AutoPauseDetector.DEFAULT_PAUSE_AFTER_MILLIS]).
 *     The GPS chip's own (Doppler-derived) [RawFix.speedMps] is preferred over the position-implied
 *     speed when available, since differencing two still-noisy positions is exactly the least reliable
 *     signal at low speed — using it to gate accuracy would be circular.
 *  7. **anchored minimum-displacement gate**: once a fix clears everything above, it is only actually
 *     stored (and only then does it become the new anchor, [lastPoint]) if it moved at least
 *     `max(`[MIN_STORE_DISPLACEMENT_METERS]`, `[STORE_DISPLACEMENT_ACCURACY_MULTIPLIER]` * accuracy)`
 *     from the current anchor. Below that, the fix is silently ignored and [lastPoint] stays put, so
 *     the *next* fix is compared against the SAME anchor rather than the ignored one. This is the fix
 *     for stationary GPS jitter: a fix-to-fix (as opposed to anchor-based) distance sum never cancels
 *     out — every noisy pair adds a positive distance, so a device sitting still still accrues a random
 *     walk of "distance". Anchoring the comparison breaks that: noise that never crosses the threshold
 *     never moves the anchor, so it never compounds; a real, sustained displacement is monotone against
 *     a fixed anchor and crosses the threshold within a fix or two, so no real movement is lost, only
 *     coalesced onto fewer stored points.
 *
 * **Distance credited per stored point: haversine, or the Doppler integral.** The anchor-to-fix
 * haversine distance still carries the residual of the same random walk the gate above suppresses:
 * every metre of position noise above the store threshold is counted as travel. When the chip vouched
 * for its own speed on *every* hop since the anchor, [DopplerDistanceAccumulator] has an independent
 * estimate of the same step, integrated from carrier-frequency shift rather than from differencing
 * positions — no random walk in it at all. That value is preferred when it lands inside a sanity band
 * around the haversine distance (see [DopplerDistanceAccumulator.acceptedDistanceMeters]); anything
 * else, including any hop with no usable speed accuracy, falls back to the haversine distance exactly
 * as before. Older devices and network fixes therefore behave identically to today.
 *
 * **Two clocks.** [RawFix.ts] is the wall clock and is what gets stored; every *duration* computed
 * here (anchor gap, segment gap, implied speed, Kalman dt, Doppler dt) prefers
 * [RawFix.elapsedRealtimeMillis], the monotonic one, whenever both ends of the interval carry it —
 * see [FixClock.gapTo]. A wall clock that jumps (an NTP correction mid-trip) would otherwise fabricate
 * an implausible speed, a phantom segment break, or a negative gap out of nothing. Fixes with no
 * monotonic stamp fall back to `ts` and behave exactly as before.
 *
 * **Ultra-precision changes nothing here.** It is a *sampling* mode — 1 Hz polling plus the barometer,
 * both driven by [RecordingService] — not a stricter filter. The accuracy thresholds above are the
 * same in both modes: tightening them at 1 Hz rejected several times more fixes than at the user's
 * ordinary cadence (a raw GPS accuracy of 25-35 m is unremarkable in a moving vehicle) and turned the
 * mode meant to produce the finest trace into the one that produced the most holes.
 *
 * None of these rejections mutate [lastPoint] / [currentSegment] / [totalDistanceMeters]: a rejected
 * fix (including one gated by the minimum-displacement check) is invisible to the segment/distance
 * state machine, so it can never fabricate a spurious segment break or phantom distance. Two
 * deliberate exceptions: [lastConsidered], which tracks *every* fix that got past the absolute
 * ceiling — see the two-gap distinction below — and the Kalman filter, which is a *measurement*
 * filter: it folds in every fix that survived gates 1-6, including ones the displacement gate then
 * declines to store, because dropping a good measurement would make the live estimate worse, not
 * safer. It is never fed a fix any gate rejected.
 *
 * **Diagnostics.** Every branch above increments a [RejectionCounters] reason, and [diagnostics]
 * publishes the running tally (see [RecordingDiagnostics]). It carries no decision — it exists so a
 * hole in a recorded trace can be attributed to a gate instead of guessed at.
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
 *  - **segment breaks** use `gapSinceLastConsidered` (this fix minus [lastConsidered]): the real
 *    cadence of fixes *examined* by the pipeline, whatever any gate then decided about them. That is
 *    the whole point — a segment break claims "fixes stopped arriving", so it must be measured on
 *    fixes arriving, not on fixes surviving. Measured on survivors instead (the pre-0.18.1 behaviour,
 *    where only the minimum-displacement gate advanced [lastConsidered]) three consecutive rejections
 *    at any cadence fabricated a break, and the trace grew a hole, a lost distance step and a lost
 *    moving-time step out of nothing but gate activity.
 *  - **a genuine total blackout still breaks a segment**, by two honest routes: no fix arrives at all,
 *    so nothing advances [lastConsidered] and the check above fires; or fixes keep arriving and
 *    nothing clears every gate for [SEGMENT_BREAK_NO_ACCEPT_MILLIS], measured on `gapMillis` (the
 *    anchor-to-fix gap, i.e. the time since the last *stored* point). "No fix" and "nothing usable for
 *    a minute" are both real discontinuities; a run of three rejections is not.
 *  - **moving time** uses `gapMillis` (this fix minus the anchor [lastPoint], i.e. the ordinary
 *    anchor-to-fix gap): whether a point is stored every tick or only every other tick (some skipped
 *    by the gate), the sum of moving-time increments across a segment telescopes to exactly
 *    `lastStoredTs - firstStoredTsOfSegment`, so real elapsed moving time is never inflated or lost by
 *    how many fixes the gate silently skipped in between.
 *
 * A fix the caller never submits at all — auto-paused, or swallowed by
 * [AutoPauseDetector.isWithinStationaryEscapeHatch] — reaches none of that accounting, so it must be
 * reported through [noteSkipped] instead: this is the same defect as a run of rejections, one layer up.
 * A caller-side skip run leaves [lastConsidered] frozen just as a rejection run used to, and fabricates
 * exactly the "fixes stopped arriving" break the rule above exists to prevent.
 */
class TrackPointProcessor {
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

    private val kalman = TrackKalmanFilter()
    private val doppler = DopplerDistanceAccumulator()
    private val counters = RejectionCounters()

    /** Clock of the last fix fed to [kalman] (predicted or updated), so the filter's `dt` measures the
     *  real interval between the fixes it saw, not the anchor gap — the two diverge as soon as the
     *  displacement gate skips a fix. */
    private var lastFilterClock: FixClock? = null

    /** The last fix that got past the absolute accuracy ceiling, stored or not, and whatever any later
     *  gate decided about it — distinct from [lastPoint] (the anchor, which only moves on an actual
     *  store). Feeds `gapSinceLastConsidered` in [process] (see the class doc for why segment breaks
     *  must be measured on fixes *arriving*, not on fixes surviving) and serves as the
     *  bearing-consistency gate's direction reference. */
    private var lastConsidered: StoredFix? = null

    /** Clock of the last fix folded into [doppler], so its trapezoid `dt` spans exactly the hop it
     *  integrates. Deliberately not [lastConsidered]: that one now advances on rejected fixes too, and
     *  measuring the hop from a fix whose speed sample was never accumulated would silently shorten the
     *  integral and push it out of its own sanity band. */
    private var lastDopplerClock: FixClock? = null

    /** Set by [seed]'s `forceSegmentBreakOnNextFix`, consumed by the next fix that reaches the
     *  segment-break decision in [process] (accepted or not — a fix rejected earlier, e.g. by the
     *  minimum-displacement gate, never reaches that decision and leaves this flag untouched). Exists
     *  because a resumed trip's very first live fix is often a provider replay of a position nearly
     *  identical to the old session's last stored point: the displacement gate correctly rejects it,
     *  but it still advances [lastConsidered] (by design, see the class doc), which silently hides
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
        lastPoint = points.lastOrNull()?.let { StoredFix(it.lat, it.lon, FixClock(it.ts, null)) }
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
        // Same base as lastPoint's. Accepted limitation: a restart mid-window forgets any pending
        // below-threshold skip streak (same class of limitation as pendingOutlier/outlierStreak below,
        // already not restored by seed() today) — at worst, one post-restart fix fabricates a segment
        // break it would not have triggered without the restart. Rare and bounded.
        lastConsidered = points.lastOrNull()?.let { StoredFix(it.lat, it.lon, FixClock(it.ts, null)) }
        pendingSegmentBreak = forceSegmentBreakOnNextFix
        // Derived state, not restorable from stored points: a persisted point carries no covariance and
        // no speed accuracy, so the filter re-seeds on the next live fix and the Doppler window reopens
        // at the next store (its first step therefore falls back to the haversine distance).
        kalman.reset()
        lastFilterClock = null
        lastDopplerClock = null
        doppler.reset()
        // Counters describe the run in progress. seed() is called at the start of every trip and again
        // after a stationary-jitter purge rewrites the point list, which is exactly when a tally of
        // what the pipeline did to the previous state stops meaning anything.
        counters.reset()
    }

    /** The absolute accuracy ceiling (see [MAX_ACCURACY_METERS]); exposed so callers doing their own
     *  coarse pre-filtering (e.g. before auto-pause) reuse the same number instead of hard-coding a
     *  second copy of it. */
    val currentMaxAccuracyMeters: Float
        get() = MAX_ACCURACY_METERS

    /** Running tally of what this pipeline did with the fixes it saw, for the trip in progress; reset
     *  by [seed]. See [RecordingDiagnostics] — it is published, never read back as a decision. */
    val diagnostics: RecordingDiagnostics
        get() = counters.snapshot()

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

    /**
     * Kalman-filtered horizontal state after the most recent accepted fix — the position/speed/heading
     * to *display* (live HUD, map cursor), never the one to store. Null before the filter holds a
     * usable prior: the very first fixes of a trip, and any moment more than
     * [TrackKalmanFilter.MAX_COAST_SECONDS] past the last accepted fix, where the honest answer is
     * "unknown" and the caller falls back to the raw fix.
     */
    val filteredPosition: TrackKalmanFilter.Estimate?
        get() = kalman.estimate

    /** Returns the processed point to store, or null when the fix is rejected. */
    fun process(
        fix: RawFix,
        intervalMillis: Long,
    ): ProcessedPoint? {
        val previous = lastPoint
        counters.countFix(previous?.clock?.gapTo(fix.clock) ?: 0L)
        // Absolute ceiling: never store a fix worse than this, in any state. Deliberately the one
        // rejection that leaves lastConsidered frozen — a fix this bad is indistinguishable from no
        // fix at all, so it must not be able to hide a real loss of signal from the segment-break check.
        if (fix.accuracyMeters != null && fix.accuracyMeters > MAX_ACCURACY_METERS) {
            counters.countRejection(RejectionReason.CEILING)
            return null
        }

        // Past this point the fix counts as examined, whatever any gate below decides: see the class
        // doc's two-gap note. The previous reference is captured first — the bearing gate needs it.
        val previousConsidered = lastConsidered
        val gapSinceLastConsidered = (previousConsidered?.clock ?: previous?.clock)?.gapTo(fix.clock) ?: 0L
        lastConsidered = StoredFix(fix.lat, fix.lon, fix.clock)

        if (!passesGnssGate(fix)) return null
        if (previous == null) {
            if (!passesWarmupGate(fix)) {
                counters.countRejection(RejectionReason.WARMUP)
                return null
            }
            feedFilter(fix)
            return store(fix, currentSegment)
        }
        return processAgainstAnchor(fix, previous, previousConsidered, gapSinceLastConsidered, intervalMillis)
    }

    /**
     * Reports a fix the caller deliberately did **not** submit to [process] — [RecordingService] calls
     * this on its auto-paused branch and on [AutoPauseDetector.isWithinStationaryEscapeHatch]'s, the two
     * places where storage is suspended on purpose. It advances [lastConsidered] and nothing else, which
     * is the whole point: a run of such skips would otherwise leave the examined-fix reference frozen
     * and make the next stored fix measure a gap that never happened, fabricating a segment break —
     * exactly the 0.18.1 defect (see the class doc's two-gap note), except one layer up, where no
     * `process()` call ran to advance anything. At a walking pace that run lasted tens of seconds, so
     * every escape of the stationary state started a new segment: a visible hole, and the transition's
     * distance and moving time dropped with it.
     *
     * What it deliberately leaves untouched:
     *  - **the counters** — the caller owns its own skip tallies (`pausedSkips` / `escapeHatchSkips`,
     *    folded in by [RecordingDiagnostics.withServiceSkips]); counting here would double them;
     *  - **[lastPoint], the Kalman filter and the Doppler integral** — a skipped fix cleared no gate, so
     *    it is not a measurement this pipeline may fold in, and the anchor stays where storage left it;
     *  - **a fix past [MAX_ACCURACY_METERS]** — the same exception [process] makes for the absolute
     *    ceiling: such a fix is indistinguishable from no fix at all and must not hide a real loss of
     *    signal from the arrival-cadence check.
     *
     * A real auto-pause still breaks the segment, on the second criterion rather than this one: it
     * engages only [AutoPauseDetector.DEFAULT_PAUSE_AFTER_MILLIS] after its anchor, so by the time
     * anything is stored again `gapMillis` necessarily exceeds [SEGMENT_BREAK_NO_ACCEPT_MILLIS]. A
     * shorter stationary window (never paused) now joins across instead, which is the honest reading:
     * under the pause threshold, the app counts a stop as movement by design.
     */
    fun noteSkipped(fix: RawFix) {
        if (fix.accuracyMeters != null && fix.accuracyMeters > MAX_ACCURACY_METERS) return
        lastConsidered = StoredFix(fix.lat, fix.lon, fix.clock)
    }

    private fun processAgainstAnchor(
        fix: RawFix,
        previous: StoredFix,
        previousConsidered: StoredFix?,
        gapSinceLastConsidered: Long,
        intervalMillis: Long,
    ): ProcessedPoint? {
        val gapMillis = previous.clock.gapTo(fix.clock)
        val distance = Geo.haversineMeters(previous.lat, previous.lon, fix.lat, fix.lon)
        if (!passesBearingGate(fix, previousConsidered, gapSinceLastConsidered)) {
            counters.countRejection(RejectionReason.BEARING)
            return null
        }
        if (!passesJumpAndAccuracyGates(fix, distance, gapMillis)) return null

        // Anchored minimum-displacement gate (see class doc). Every fix that reaches this point feeds
        // the Doppler integral, whether or not it ends up gated below.
        val dopplerGapMillis = (lastDopplerClock ?: previous.clock).gapTo(fix.clock)
        doppler.accumulate(fix.speedMps, fix.speedAccuracyMps, dopplerGapMillis / 1000.0)
        lastDopplerClock = fix.clock
        val storeThreshold = maxOf(MIN_STORE_DISPLACEMENT_METERS, STORE_DISPLACEMENT_ACCURACY_MULTIPLIER * (fix.accuracyMeters ?: 0f))
        if (distance < storeThreshold) {
            counters.countRejection(RejectionReason.MIN_DISPLACEMENT)
            return null
        }

        creditStep(fix, distance, gapMillis, gapSinceLastConsidered, intervalMillis)
        return store(fix, currentSegment)
    }

    private fun passesGnssGate(fix: RawFix): Boolean {
        if (!FixGates.passesSatelliteCount(fix.satellitesUsed)) {
            counters.countRejection(RejectionReason.GNSS_SATELLITES)
            return false
        }
        if (!FixGates.passesCn0(fix.meanCn0DbHz)) {
            counters.countRejection(RejectionReason.GNSS_CN0)
            return false
        }
        return true
    }

    /** Gate 4 of the class doc. The direction reference is the previously examined fix, and the gate
     *  stands down entirely once that reference is stale — see [FixGates.bearingConsistent]. */
    private fun passesBearingGate(
        fix: RawFix,
        reference: StoredFix?,
        gapSinceReferenceMillis: Long,
    ): Boolean {
        if (reference == null) return true
        if (gapSinceReferenceMillis <= 0L || gapSinceReferenceMillis > FixGates.BEARING_GATE_MAX_REFERENCE_AGE_MILLIS) return true
        return FixGates.bearingConsistent(
            referenceLat = reference.lat,
            referenceLon = reference.lon,
            fixLat = fix.lat,
            fixLon = fix.lon,
            distanceMeters = Geo.haversineMeters(reference.lat, reference.lon, fix.lat, fix.lon),
            accuracyMeters = fix.accuracyMeters,
            reportedBearingDeg = fix.bearingDeg,
            speedMps = fix.speedMps,
        )
    }

    /**
     * Books this stored step into the running totals. A segment break (GPS gap, auto-pause, or a
     * resumed trip's old-session-to-new-session jump) must not count `distance` — that value is the
     * span from the PREVIOUS anchor across the gap, not real travelled distance — same reasoning that
     * already excludes it from [totalMovingTimeMillis]. The point itself is still stored and becomes
     * the new anchor either way. [pendingSegmentBreak] (see its own doc) forces the break independently
     * of [gapSinceLastConsidered], for the one case where that time-based check can be silently masked;
     * it is consumed here, by whichever fix is the first to actually reach this point (accepted fixes
     * only — see the early returns in [processAgainstAnchor]).
     *
     * The two time-based criteria answer two different questions and are both needed — see the class
     * doc's two-gap note: [gapSinceLastConsidered] catches "fixes stopped arriving" at the user's own
     * cadence, [gapMillis] against [SEGMENT_BREAK_NO_ACCEPT_MILLIS] catches "fixes kept arriving and
     * none of them was usable", which the first criterion is now blind to by construction.
     */
    private fun creditStep(
        fix: RawFix,
        distanceMeters: Double,
        gapMillis: Long,
        gapSinceLastConsidered: Long,
        intervalMillis: Long,
    ) {
        val isNewSegment =
            pendingSegmentBreak ||
                gapSinceLastConsidered > intervalMillis * SEGMENT_GAP_MULTIPLIER ||
                gapMillis > SEGMENT_BREAK_NO_ACCEPT_MILLIS
        pendingSegmentBreak = false
        if (isNewSegment) {
            currentSegment++
            counters.countSegmentBreak()
            return
        }
        totalMovingTimeMillis += gapMillis
        totalDistanceMeters += doppler.acceptedDistanceMeters(distanceMeters) ?: distanceMeters
    }

    /**
     * Gates 5-6 of the class doc: the flat implied-speed backstop and the Kalman innovation gate
     * (sharing the outlier-streak recovery), then the dynamic accuracy cap. Advances the filter to
     * this fix's time either way — a prediction is not a measurement, so coasting over a fix the
     * accuracy cap declines only widens the covariance, it never lets a bad fix into the state.
     *
     * A recovered outlier runs the accuracy cap like every other fix, and only re-seeds the filter
     * once it has cleared it: recovery establishes that the relocation is real, which says nothing
     * about the quality of the fix describing it, and re-seeding on a fix that is then rejected would
     * leave the filter anchored on a position no stored point ever recorded.
     */
    private fun passesJumpAndAccuracyGates(
        fix: RawFix,
        distanceMeters: Double,
        gapMillis: Long,
    ): Boolean {
        val impliedSpeedMps = impliedSpeedMps(distanceMeters, gapMillis)
        advanceFilterTo(fix)
        val chiSquare = kalman.innovationChiSquare(fix.lat, fix.lon, fix.accuracyMeters)
        val isOutlier = impliedSpeedMps > MAX_IMPLIED_SPEED_MPS || chiSquare > INNOVATION_CHI_SQUARE_GATE
        if (isOutlier) {
            if (!recoversFromOutlierStreak(fix)) {
                counters.countRejection(RejectionReason.JUMP_OR_INNOVATION)
                return false
            }
        } else {
            pendingOutlier = null
            outlierStreak = 0
        }
        val referenceSpeedMps = fix.speedMps?.toDouble() ?: impliedSpeedMps
        val accuracyCap =
            if (referenceSpeedMps < STATIONARY_SPEED_THRESHOLD_MPS) STATIONARY_MAX_ACCURACY_METERS else MOVING_MAX_ACCURACY_METERS
        if (fix.accuracyMeters != null && fix.accuracyMeters > accuracyCap) {
            counters.countRejection(RejectionReason.ACCURACY_CAP)
            return false
        }
        // The accepted relocation is not a correction: dragging the filter to it would leave a velocity
        // pointing across the jump for the next few fixes. Re-seed on it instead.
        if (isOutlier) kalman.reset()
        feedFilter(fix)
        return true
    }

    /** Commits an accepted fix: it becomes the anchor, reopens the Doppler window, and is returned. */
    private fun store(
        fix: RawFix,
        segment: Int,
    ): ProcessedPoint {
        lastPoint = StoredFix(fix.lat, fix.lon, fix.clock)
        // Every early return happens before this line, so only a genuinely accepted fix ever reaches
        // it — see currentTopSpeedMps's own doc for why that matters.
        fix.speedMps?.let { topSpeedMps = maxOf(topSpeedMps, it.toDouble()) }
        doppler.anchorOn(fix.speedMps, fix.speedAccuracyMps)
        lastDopplerClock = fix.clock
        counters.countStored()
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

    /** Propagates the filter to this fix's time without folding it in yet (that is [feedFilter]'s job,
     *  once the fix has cleared every gate that could still reject it). */
    private fun advanceFilterTo(fix: RawFix) {
        lastFilterClock?.let { kalman.predict(it.gapTo(fix.clock) / 1000.0) }
        lastFilterClock = fix.clock
    }

    private fun feedFilter(fix: RawFix) {
        kalman.update(fix.lat, fix.lon, fix.accuracyMeters, fix.speedMps, fix.bearingDeg, fix.speedAccuracyMps)
        lastFilterClock = fix.clock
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
        val speedFromAnchor =
            anchor?.let {
                impliedSpeedMps(Geo.haversineMeters(it.lat, it.lon, fix.lat, fix.lon), it.clock.gapTo(fix.clock))
            }
        val consistentWithAnchor = speedFromAnchor != null && speedFromAnchor <= MAX_IMPLIED_SPEED_MPS
        outlierStreak = if (consistentWithAnchor) outlierStreak + 1 else 1
        pendingOutlier = StoredFix(fix.lat, fix.lon, fix.clock)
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

    /**
     * A fix's two timestamps. [gapTo] prefers the monotonic one whenever both ends carry it and falls
     * back to the wall clock otherwise, which is the whole point: seeded/persisted points and older
     * providers have no monotonic stamp, and mixing the two bases would produce a nonsensical delta.
     * A source that starts or stops reporting [RawFix.elapsedRealtimeMillis] mid-trip switches base on
     * one interval; the resulting delta is absorbed downstream (a negative one clamps to zero, a huge
     * one re-seeds the filter and breaks a segment) rather than corrupting anything.
     */
    private data class FixClock(val ts: Long, val elapsedRealtimeMillis: Long?) {
        fun gapTo(other: FixClock): Long =
            if (elapsedRealtimeMillis != null && other.elapsedRealtimeMillis != null) {
                other.elapsedRealtimeMillis - elapsedRealtimeMillis
            } else {
                other.ts - ts
            }
    }

    private data class StoredFix(val lat: Double, val lon: Double, val clock: FixClock)

    /**
     * One raw GPS fix. Everything past [ts] is optional: Android reports these fields only on some
     * providers, API levels and chipsets, and every gate that reads one is written to pass when it is
     * absent (see [FixGates]).
     */
    data class RawFix(
        val lat: Double,
        val lon: Double,
        /** Wall clock, epoch millis. Stored as-is; never used for a duration when a monotonic stamp exists. */
        val ts: Long,
        val accuracyMeters: Float? = null,
        val altitude: Double? = null,
        val speedMps: Float? = null,
        /** `SystemClock.elapsedRealtimeNanos() / 1e6` for this fix: monotonic, immune to clock corrections. */
        val elapsedRealtimeMillis: Long? = null,
        /** 68 % uncertainty on [speedMps]; gates how far this fix's Doppler readings are trusted. */
        val speedAccuracyMps: Float? = null,
        /** Course over ground, degrees clockwise from true north. */
        val bearingDeg: Float? = null,
        /** Satellites used in the solution, from the fix's satellite status. */
        val satellitesUsed: Int? = null,
        /** Mean carrier-to-noise density (dB-Hz) over the satellites used. */
        val meanCn0DbHz: Float? = null,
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

    private val RawFix.clock: FixClock
        get() = FixClock(ts, elapsedRealtimeMillis)

    companion object {
        /** Hard ceiling: never store a fix worse than this, in any state. */
        const val MAX_ACCURACY_METERS = 50f

        /** Fine-grained cap once a reference point exists and the fix is not an implausible jump.
         *  Mode-independent: ultra-precision samples faster, it does not filter harder (class doc). */
        const val MOVING_MAX_ACCURACY_METERS = 35f
        const val STATIONARY_MAX_ACCURACY_METERS = 20f
        const val STATIONARY_SPEED_THRESHOLD_MPS = 0.5

        /** First-ever fix of a trip: stricter cap, bounded by [WARMUP_WINDOW_MILLIS] so it never blanks the trace. */
        const val WARMUP_MAX_ACCURACY_METERS = 25f
        const val WARMUP_WINDOW_MILLIS = 30_000L

        /** Same cap [Geo.plausibleDistanceMeters] applies to stored-point distance summation — kept as
         *  its own named constant (this file's KDoc/tests read better locally-named) but defined in
         *  terms of the canonical value so the number itself lives in one place. */
        const val MAX_IMPLIED_SPEED_MPS = Geo.MAX_PLAUSIBLE_SPEED_MPS
        const val OUTLIER_RECOVERY_STREAK = 2

        /** 99 % point of the chi-square distribution with 2 degrees of freedom (a 2D position
         *  measurement). One fix in a hundred is expected to fail this on clean Gaussian noise alone —
         *  which is the intended cost: a rejected good fix is one skipped point on an over-sampled
         *  trace, an accepted bad one is a visible spike and phantom distance. */
        const val INNOVATION_CHI_SQUARE_GATE = 9.21

        const val SEGMENT_GAP_MULTIPLIER = 3

        /** Second, interval-independent segment-break criterion: nothing has been *stored* for this
         *  long while fixes kept arriving (see [creditStep]). Sized well above the longest cadence the
         *  app offers (`SettingsRepository.INTERVAL_CHOICES` tops out at 12 s, so the interval-scaled
         *  criterion above never exceeds 36 s) and equal to the 60 s max-gap rule the stats engine
         *  already applies to moving time, so the two agree on what counts as a pause. */
        const val SEGMENT_BREAK_NO_ACCEPT_MILLIS = 60_000L

        /** Anchor-based minimum displacement before a fix is actually stored (see class doc). Below this,
         *  the fix is silently ignored — lastPoint/segment/distance stay frozen on the current anchor. */
        const val MIN_STORE_DISPLACEMENT_METERS = 6.0
        const val STORE_DISPLACEMENT_ACCURACY_MULTIPLIER = 0.7
    }
}
