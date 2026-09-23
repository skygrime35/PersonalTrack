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
 *    ([safePurgeAfterTs], then [onPurged]).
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

    /** Mirrors the user setting; off, nothing ever pauses. */
    var autoPauseEnabled: Boolean = true

    /** Edge detector, so the purge runs once per pause and not on every paused fix. */
    private var wasAutoPaused = false

    fun onFix(
        fix: TrackPointProcessor.RawFix,
        intervalMillis: Long,
    ): Outcome {
        val display = displayGate.update(fix.lat, fix.lon, fix.accuracyMeters, fix.speedMps)
        if (TrackPointProcessor.exceedsAccuracyCeiling(fix.accuracyMeters)) return Outcome(display, wasAutoPaused, null, null)

        val paused = autoPauseEnabled && autoPause.onFix(fix.lat, fix.lon, fix.ts, fix.accuracyMeters, fix.speedMps)
        val justPaused = paused && !wasAutoPaused
        wasAutoPaused = paused
        if (paused) return Outcome(display, true, if (justPaused) autoPause.anchorTimestampMillis else null, null)

        return Outcome(display, false, null, processor.process(fix, intervalMillis))
    }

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
        /** The point to store, or null. */
        val stored: TrackPointProcessor.ProcessedPoint?,
    )
}
