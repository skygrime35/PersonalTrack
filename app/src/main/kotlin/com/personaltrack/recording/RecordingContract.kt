package com.personaltrack.recording

import kotlinx.coroutines.flow.StateFlow

/**
 * Shared contract between the recording engine (foreground service + quick
 * settings tile) and every UI surface. Implemented in wave 1 by the recording
 * package; consumed by the tile, the notification and the Record screen.
 */
interface RecordingController {
    val state: StateFlow<RecordingSnapshot>

    /** Starts a new trip (creates the RECORDING TripEntity, starts the foreground service). */
    fun start()

    /** Reopens a COMPLETED trip and appends new points to it: flips it back to RECORDING (clearing
     *  endTs) and starts the foreground service, which adopts it like any other RECORDING trip. */
    fun resume(tripId: Long)

    /** Stops the current trip: finalizes distance/duration, marks it COMPLETED. */
    fun stop()
}

/** Live snapshot rendered by the tile, the notification and the Record screen. */
data class RecordingSnapshot(
    val status: RecordingStatus = RecordingStatus.IDLE,
    val tripId: Long? = null,
    val startedAtTs: Long? = null,
    val distanceMeters: Double = 0.0,
    /** Live cumulative moving time, mirroring [TrackPointProcessor]'s own segment-scoped running
     *  total (see its class doc) — kept in step with [distanceMeters] at every propagation point. */
    val movingTimeMillis: Long = 0,
    val elapsedMillis: Long = 0,
    /** Live mirror of [TrackPointProcessor.currentTopSpeedMps] — max device-reported speed across
     *  accepted fixes of the current session/trip. Powers Stats' Speed section in real time: the
     *  displayed top speed is `max(last heavy recompute's stored value, this)` — see
     *  [com.personaltrack.ui.stats.StatsViewModel]'s class doc. */
    val topSpeedMps: Double = 0.0,
    val lastLat: Double? = null,
    val lastLon: Double? = null,
    /** True while auto-pause holds point storage because the user is stationary. */
    val autoPaused: Boolean = false,
    /** Set by [RecordingControllerImpl.resumeInternal], consumed by [RecordingService.beginRecording]
     *  (which republishes the snapshot with this back at false): a one-shot signal telling the service
     *  to force a segment break on the next accepted fix ([TrackPointProcessor.seed]'s
     *  `forceSegmentBreakOnNextFix`) instead of relying on the ordinary time-gap check, which a
     *  provider-replayed near-duplicate fix right after resume can silently mask. */
    val resumed: Boolean = false,
    /** Live tally of what the pipeline did with the fixes of the trip in progress: how many were
     *  stored, and which gate refused each of the others (see [RecordingDiagnostics]). Rendered as the
     *  ongoing notification's second line; carries no decision, and stays at its empty default outside
     *  a recording session. */
    val diagnostics: RecordingDiagnostics = RecordingDiagnostics(),
)

enum class RecordingStatus { IDLE, RECORDING }
