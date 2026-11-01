package com.personaltrack.fieldlab

import com.personaltrack.recording.FixPipeline
import com.personaltrack.recording.TrackPointProcessor

/**
 * Why one delivered fix was or was not stored, read off the [FixPipeline.Outcome] the recorder got for it, without a hook
 * inside the pipeline: [Fate.STORED] when a stored point carries the fix's time; [Fate.CEILING] past
 * [TrackPointProcessor.MAX_ACCURACY_METERS]; [Fate.HELD] while auto-paused; otherwise [TrackPointProcessor] refused it,
 * [Fate.DUPLICATE] when its time is not after the last stored one, else [Fate.TELEPORT]. A stored fix can still be purged
 * later (the purge record says which range). Also derives the auto-pause edges. Used by [FieldLogSession] on the phone
 * and by the owner-trip replay on the same fixes, so both sides classify identically.
 */
class FixFateTracker {
    enum class Fate(val code: String) { STORED("stored"), CEILING("ceiling"), HELD("held"), DUPLICATE("duplicate"), TELEPORT("teleport") }

    /** One fix's classification: [released] fixes held during a pause stored with it, and the pause edges it crossed. */
    data class Result(
        val fate: Fate,
        val released: Int,
        val paused: Boolean,
        val resumed: Boolean,
        val pauseAnchorTs: Long?,
    )

    private var lastStoredTs: Long? = null
    private var wasPaused = false

    fun classify(
        fixTs: Long,
        accuracyMeters: Float?,
        outcome: FixPipeline.Outcome,
    ): Result {
        val storedSelf = outcome.stored.any { it.point.ts == fixTs }
        val fate =
            when {
                storedSelf -> Fate.STORED
                TrackPointProcessor.exceedsAccuracyCeiling(accuracyMeters) -> Fate.CEILING
                outcome.autoPaused -> Fate.HELD
                lastStoredTs?.let { fixTs <= it } == true -> Fate.DUPLICATE
                else -> Fate.TELEPORT
            }
        outcome.stored.maxOfOrNull { it.point.ts }?.let { ts -> lastStoredTs = maxOf(lastStoredTs ?: ts, ts) }
        val paused = outcome.autoPaused && !wasPaused
        val resumed = !outcome.autoPaused && wasPaused
        wasPaused = outcome.autoPaused
        return Result(
            fate = fate,
            released = outcome.stored.count { it.point.ts != fixTs },
            paused = paused,
            resumed = resumed,
            pauseAnchorTs = outcome.pauseAnchorTs,
        )
    }
}
