package com.personaltrack.recording

import com.personaltrack.data.db.TrackPointEntity

/**
 * Everything [RecordingService.handleFix] decides for one delivered fix, as a pure, stateful class:
 * the live dot, the auto-pause state, and what to store. The service only adds Android I/O around it
 * (location callback, Room, notification), which is what lets the evaluation replay
 * (`PipelineEvaluationTest`) run the recorder's real decisions rather than a copy of them.
 *
 * Order, per fix:
 * 1. **Live dot**: [DisplayPositionGate], for every delivered fix, before anything can reject it.
 *    0.18.0 returned before the gate on a fix past the accuracy ceiling, which froze the dot for as
 *    long as accuracy stayed poor (301 m of dot error in the audit's harsh car replay).
 * 2. **Sanity ceiling** ([TrackPointProcessor.MAX_ACCURACY_METERS]): such a fix goes no further.
 * 3. **Auto-pause** ([AutoPauseDetector]): while paused nothing is stored; on the pause edge
 *    [Outcome.pauseAnchorTs] asks the caller to purge the jitter stored since the anchor
 *    ([safePurgeAfterTs], then [onPurged]). The fixes received while paused are held back, the last
 *    [MAX_HELD_FIXES] of them; on resume, those from the departure on are stored before the resuming
 *    fix (see [departure]); none when the resume is the setting switched off ([autoPauseEnabled]).
 * 4. **Store** ([TrackPointProcessor]): every other fix. There is no stationary escape hatch any
 *    more (0.18.0 skipped storing fixes near the auto-pause anchor, which shredded a slow walk into
 *    single-point segments): a stop shorter than the pause delay is stored, and the smoother's
 *    zero-velocity update keeps it from adding distance or moving time.
 *
 * 0.18.0 also re-anchored the auto-pause detector on every fix stored in a segment entered through
 * a break, as evidence of movement protecting that segment from a stale purge anchor. A stored fix is
 * no such evidence any more (every fix is stored, and doing so would disable auto-pause for good after
 * the first hole); the purge protects real movement by itself ([StationaryPurgeAnchor]).
 */
class FixPipeline(
    processor: TrackPointProcessor = TrackPointProcessor(),
    private val autoPause: AutoPauseDetector = AutoPauseDetector(),
    private val displayGate: DisplayPositionGate = DisplayPositionGate(),
) {
    /** Replaced only by [adoptSeeded]. */
    var processor: TrackPointProcessor = processor
        private set

    /**
     * Mirrors the user setting; off, nothing ever pauses. Every switch restarts the detector ([AutoPauseDetector.reset]):
     * off it is not fed, so switched back on it would judge the next fix against an anchor minutes or hours old (owner's
     * 2026-11 field logs: 22 of 23 pauses of a trip engaged on the first fix after a switch-on, one mid-walk, and a stale
     * anchor at a segment's start lets the purge go back to it). Detection restarts from the next fix, with a fresh pause
     * delay and purge anchor. A switch off while paused means "record from now": the held fixes are dropped (their logged
     * fate stays `held`), none is released, and the next fix opens the new segment; releasing them stored 10-70 min of
     * past stillness per switch (trip 14: 3 phantom segments, about 1.9 km and 35 min during a long indoor stay).
     */
    var autoPauseEnabled: Boolean = true
        set(value) {
            if (value == field) return
            field = value
            autoPause.reset()
            held.clear()
            heldRefusedTs.clear()
        }

    /** Edge detector, so the purge runs once per pause and not on every paused fix. */
    private var wasAutoPaused = false

    /** Fixes received while paused, oldest first, each flagged with whether it was still at the stop. */
    private val held = ArrayDeque<HeldFix>()

    /** Times of the fixes refused at the accuracy ceiling while paused: deliveries, so no hole for [departure]. */
    private val heldRefusedTs = ArrayDeque<Long>()

    /** The trip's last stored point when the service restarted on it, until the first fix ([resumeAfterRestart]). */
    private var restartAnchor: TrackPointEntity? = null

    /**
     * The recording service (re)started on an existing trip whose last stored point is [lastStored]. A fresh
     * [AutoPauseDetector] starts running: it anchors on the first fix, stores two minutes of stationary jitter
     * and only then pauses and purges, which leaves a phantom segment of a few points wherever a restart
     * happens at a stop (a probable mid-trip restart on the owner's 2026-10-19 trip: 4 fixes, two dashed
     * joins). So, on the first fix, when auto-pause is on and that fix comes [RESTART_PAUSED_GAP_MILLIS] or
     * more after [lastStored] (a gap a living recorder would have spent paused), the detector starts paused,
     * anchored at [lastStored]: nothing is stored until a departure is confirmed, and that departure is
     * stored from the stop as after any pause. A shorter gap, or no point yet, changes nothing.
     */
    fun resumeAfterRestart(lastStored: TrackPointEntity?) {
        restartAnchor = lastStored
    }

    fun onFix(
        fix: TrackPointProcessor.RawFix,
        intervalMillis: Long,
    ): Outcome {
        val display = displayGate.update(fix.lat, fix.lon, fix.accuracyMeters, fix.speedMps)
        if (TrackPointProcessor.exceedsAccuracyCeiling(fix.accuracyMeters)) {
            if (autoPauseEnabled && wasAutoPaused) holdRefused(fix.ts)
            return Outcome(display, wasAutoPaused, null, emptyList())
        }

        restartAnchor?.let { seedAfterRestart(it, fix.ts) }
        val paused = autoPauseEnabled && autoPause.onFix(fix.lat, fix.lon, fix.ts, fix.accuracyMeters, fix.speedMps, fix.speedAccuracyMps)
        val justPaused = paused && !wasAutoPaused
        val justResumed = !paused && wasAutoPaused
        wasAutoPaused = paused
        if (paused) {
            hold(fix)
            return Outcome(display, true, if (justPaused) autoPause.anchorTimestampMillis else null, emptyList())
        }

        val released = if (justResumed) departure(fix.ts, intervalMillis) else emptyList()
        if (justResumed) processor.resumingFromPause()
        held.clear()
        heldRefusedTs.clear()
        // A release has no hole on the delivered stream ([departure]): its fixes continue one another.
        val stored = (released + fix).mapIndexedNotNull { i, it -> processor.process(it, intervalMillis, deliveredThroughout = i > 0) }
        return Outcome(display, false, null, stored)
    }

    private fun seedAfterRestart(
        lastStored: TrackPointEntity,
        ts: Long,
    ) {
        restartAnchor = null
        if (!autoPauseEnabled || ts - lastStored.ts < RESTART_PAUSED_GAP_MILLIS) return
        autoPause.seedPaused(lastStored.lat, lastStored.lon, lastStored.ts)
        wasAutoPaused = true
    }

    private fun hold(fix: TrackPointProcessor.RawFix) {
        held.addLast(HeldFix(fix, fix.speedMps != null && autoPause.isWithinDriftRadius(fix.lat, fix.lon, fix.accuracyMeters)))
        if (held.size > MAX_HELD_FIXES) held.removeFirst()
    }

    private fun holdRefused(ts: Long) {
        heldRefusedTs.addLast(ts)
        if (heldRefusedTs.size > MAX_HELD_FIXES) heldRefusedTs.removeFirst()
    }

    /** No delivery, held or refused at the ceiling, for over [gap] between [fromTs] and [toTs]. */
    private fun holeBetween(
        fromTs: Long,
        toTs: Long,
        gap: Long,
    ): Boolean {
        var last = fromTs
        for (ts in heldRefusedTs) {
            if (ts <= fromTs || ts >= toTs) continue
            if (ts - last > gap) return true
            last = ts
        }
        return toTs - last > gap
    }

    /**
     * The held fixes from the departure on: from the last one still within the stop's drift radius
     * (inclusive, so the new run starts at the stop itself) up to the first fix of the streak that
     * confirmed the resume ([AutoPauseDetector.departureStartMillis]: since the confirmation takes 30 s, a
     * walker leaving slowly or round a bend can be back within the radius in the meantime, and the
     * departure must not start there); all of them when none is. Starting instead from the last held fix
     * reading a still Doppler when none is within the radius was tried and rejected (2026-10-15): real
     * walkers' Doppler reads under 0.5 m/s as they set off, and the bench's Hervanta walks lost the start
     * of their departures. The pause resumes only once movement is confirmed (see [AutoPauseDetector], over
     * 8 s since 2026-10-15, 30 s since 2026-11-01), and 0.21.0 stored nothing before that confirmation: the walk
     * or drive from the stop to the resuming fix (about 100 m for a car pulling away at the default 7 s interval, in the
     * `TraceContinuityTest` replay) was missing from the trace and from the distance. The segment
     * boundary stays where the pause was (the gap from the last stored fix before the pause is minutes
     * long), so pause semantics are unchanged; the departure itself now counts as distance and moving
     * time, as any travel does.
     *
     * Never across a hole (a gap over [TrackPointProcessor.segmentGapMillis] without a delivery, up to the resuming fix at
     * [resumeTs]; a fix refused at the ceiling is a delivery: at 12 s one cell-grade fix between two held ones 38 s apart cut
     * a car's departure 600 m into the drive, owner's 2026-11-09 trip): a fix
     * still at the stop before the hole would be stored alone, a one-point segment with a dashed join on each side (a
     * night's last paused fix released hours later by the morning's departure, 2026-11-01). The departure then starts after
     * the last hole. A held fix without a speed reading is never at the stop: a network fix far off (65 m accuracy, 91 m
     * from the stop) lies within its own widened radius, and a car's departure confirmed 30 s into the drive started
     * there, 80 m into it (owner's 2026-10-27 drive). Extending the departure back over the fixes within the radius that
     * already read a moving Doppler (a slow walker confirmed by a later streak loses the walk inside the radius: 14 m of the
     * owner's 2026-10-21 departure) was tried and rejected: the held-out 1 Hz walks drew 16 % more heading jitter
     * (`improvement-loop.md`, 2026-11-01, step 1d). Since the final wave, [DepartureStart] moves that start back to the
     * stop's last still fix when the positions confirm the movement, and over a walk to the car before a short wait.
     */
    private fun departure(
        resumeTs: Long,
        intervalMillis: Long,
    ): List<TrackPointProcessor.RawFix> {
        val gap = TrackPointProcessor.segmentGapMillis(intervalMillis)
        if (held.isEmpty() || holeBetween(held.last().fix.ts, resumeTs, gap)) return emptyList()
        val since = autoPause.departureStartMillis
        val afterHole = (1 until held.size).lastOrNull { holeBetween(held[it - 1].fix.ts, held[it].fix.ts, gap) } ?: 0
        val fixes = held.map { it.fix }
        val start = maxOf(held.indexOfLast { it.atStop && it.fix.ts <= since }, afterHole)
        return fixes.drop(DepartureStart.extend(fixes, start, afterHole))
    }

    private class HeldFix(val fix: TrackPointProcessor.RawFix, val atStop: Boolean)

    /** Where the purge triggered by [Outcome.pauseAnchorTs] may start, given the trip's stored points
     *  read fresh right before the delete (see [StationaryPurgeAnchor]). */
    fun safePurgeAfterTs(
        points: List<TrackPointEntity>,
        pauseAnchorTs: Long,
    ): Long = StationaryPurgeAnchor.computeSafeAfterTs(points, pauseAnchorTs)

    /** The purge deleted everything after its boundary: [remaining] is the trip as it now stands. */
    fun onPurged(remaining: List<TrackPointEntity>) = processor.seed(remaining)

    /**
     * Swaps in [seeded], a fresh [TrackPointProcessor] already seeded elsewhere
     * ([TrackPointProcessor.seed] is a full smoothing, which the service keeps off the main thread):
     * at service start, or as [onPurged] after a purge — the latter only valid if the current
     * [processor] stored nothing since those points were read ([TrackPointProcessor.storedSinceSeed]
     * unchanged).
     */
    fun adoptSeeded(seeded: TrackPointProcessor) {
        processor = seeded
    }

    data class Outcome(
        /** Where the live dot goes: the raw fix, or its anchor while jittering in place. */
        val display: DisplayPositionGate.DisplayPosition,
        val autoPaused: Boolean,
        /** Non-null exactly on the fix where auto-pause engaged: the detector's anchor timestamp. */
        val pauseAnchorTs: Long?,
        /** The points to store, in order: none, this fix's, or on the resume of an auto-pause the
         *  departure fixes held back while paused followed by this fix's. */
        val stored: List<TrackPointProcessor.ProcessedPoint>,
    )

    companion object {
        /** Held-back fixes kept while paused: 10 min at 1 s, 70 min at 7 s, far more than a departure takes to
         *  confirm (30 s since 2026-11-01, longer for a walker whose Doppler dips, or a walk to a car that waits
         *  before driving off: 120 fixes, 2 min at 1 s, could drop the start of such a departure). */
        const val MAX_HELD_FIXES = 600

        /** Gap since the last stored point past which a restarted service starts paused ([resumeAfterRestart]):
         *  the detector's own pause delay. */
        const val RESTART_PAUSED_GAP_MILLIS = AutoPauseDetector.DEFAULT_PAUSE_AFTER_MILLIS
    }
}
