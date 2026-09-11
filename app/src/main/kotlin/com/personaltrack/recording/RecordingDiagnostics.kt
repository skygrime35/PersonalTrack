package com.personaltrack.recording

/**
 * Why a recorded trace has the shape it has: how many fixes the pipeline saw, how many it stored,
 * and which gate refused each of the others. Pure counters, no timestamps beyond
 * [longestRejectionRunMillis] — enough to tell "the GPS went quiet" apart from "the GPS kept
 * talking and every gate refused it", which is exactly the distinction a hole in the trace hides.
 *
 * Published live in [RecordingSnapshot.diagnostics] and rendered as the ongoing notification's
 * second line ([DiagnosticsFormatter]), so a field test needs no logcat and no instrumentation: the
 * numbers are on the lock screen while the trip is being recorded.
 *
 * Reset per trip ([TrackPointProcessor.seed], and the service's own counters at
 * [RecordingService.beginRecording]) — these describe the run in progress, never a lifetime total.
 */
data class RecordingDiagnostics(
    /** Fixes delivered by the location source, including the ones no gate ever saw (see [pausedSkips]). */
    val fixesSeen: Int = 0,
    val storedCount: Int = 0,
    /** Absolute accuracy ceiling, counted at both places it is applied: [RecordingService.handleFix]'s
     *  pre-filter and [TrackPointProcessor.process]'s own first check. */
    val ceiling: Int = 0,
    val gnssSatellites: Int = 0,
    val gnssCn0: Int = 0,
    val warmup: Int = 0,
    val bearing: Int = 0,
    val jumpOrInnovation: Int = 0,
    val accuracyCap: Int = 0,
    val minDisplacement: Int = 0,
    val segmentBreaks: Int = 0,
    /** Longest span between two consecutive *stored* points so far, i.e. the biggest hole in the
     *  trace — measured on every fix examined, so an ongoing hole shows up while it is still open. */
    val longestRejectionRunMillis: Long = 0L,
    /** Fixes auto-pause swallowed before the pipeline: not rejections, storage is suspended on purpose. */
    val pausedSkips: Int = 0,
    /** Fixes the stationary escape hatch swallowed while auto-pause was still only a candidate. */
    val escapeHatchSkips: Int = 0,
) {
    /**
     * Folds in the counters [RecordingService] owns, for the fixes that never reach
     * [TrackPointProcessor.process] at all. They are added rather than assigned for [ceiling] (the
     * same gate fires on both sides of that boundary) and for [fixesSeen] (a fix skipped before the
     * pipeline was still delivered by the source), which is what makes the published `storedCount /
     * fixesSeen` ratio describe the whole chain instead of its tail.
     */
    fun withServiceSkips(
        ceilingPreFilter: Int,
        paused: Int,
        escapeHatch: Int,
    ): RecordingDiagnostics =
        copy(
            fixesSeen = fixesSeen + ceilingPreFilter + paused + escapeHatch,
            ceiling = ceiling + ceilingPreFilter,
            pausedSkips = paused,
            escapeHatchSkips = escapeHatch,
        )
}

/** One gate of [TrackPointProcessor]'s chain, as a countable reason; the order matches the chain. */
enum class RejectionReason {
    CEILING,
    GNSS_SATELLITES,
    GNSS_CN0,
    WARMUP,
    BEARING,
    JUMP_OR_INNOVATION,
    ACCURACY_CAP,
    MIN_DISPLACEMENT,
}

/**
 * The mutable side of [RecordingDiagnostics]: [TrackPointProcessor] holds one and calls it on the
 * recording hot path, so it stores plain counters and allocates only in [snapshot]. Not thread-safe
 * by design — every caller runs on the service's single dispatcher, same as the processor state it
 * describes.
 */
class RejectionCounters {
    private val counts = IntArray(RejectionReason.entries.size)
    private var fixesSeen = 0
    private var storedCount = 0
    private var segmentBreaks = 0
    private var longestRejectionRunMillis = 0L

    fun reset() {
        counts.fill(0)
        fixesSeen = 0
        storedCount = 0
        segmentBreaks = 0
        longestRejectionRunMillis = 0L
    }

    /**
     * One fix entering the pipeline. [millisSinceLastStored] is the gap from the current anchor (0
     * when there is none yet): tracking its maximum here, rather than only when a point is finally
     * stored, is what makes a hole visible while it is still open.
     */
    fun countFix(millisSinceLastStored: Long) {
        fixesSeen++
        if (millisSinceLastStored > longestRejectionRunMillis) longestRejectionRunMillis = millisSinceLastStored
    }

    fun countRejection(reason: RejectionReason) {
        counts[reason.ordinal]++
    }

    fun countStored() {
        storedCount++
    }

    fun countSegmentBreak() {
        segmentBreaks++
    }

    fun snapshot(): RecordingDiagnostics =
        RecordingDiagnostics(
            fixesSeen = fixesSeen,
            storedCount = storedCount,
            ceiling = counts[RejectionReason.CEILING.ordinal],
            gnssSatellites = counts[RejectionReason.GNSS_SATELLITES.ordinal],
            gnssCn0 = counts[RejectionReason.GNSS_CN0.ordinal],
            warmup = counts[RejectionReason.WARMUP.ordinal],
            bearing = counts[RejectionReason.BEARING.ordinal],
            jumpOrInnovation = counts[RejectionReason.JUMP_OR_INNOVATION.ordinal],
            accuracyCap = counts[RejectionReason.ACCURACY_CAP.ordinal],
            minDisplacement = counts[RejectionReason.MIN_DISPLACEMENT.ordinal],
            segmentBreaks = segmentBreaks,
            longestRejectionRunMillis = longestRejectionRunMillis,
        )
}
