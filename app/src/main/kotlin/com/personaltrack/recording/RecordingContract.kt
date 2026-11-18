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
    /** Live cumulative moving time, mirroring [TrackPointProcessor]'s smoothed-geometry running total
     *  (the definition [TripFinalizer] stores at stop) — kept in step with [distanceMeters] at every
     *  propagation point. */
    val movingTimeMillis: Long = 0,
    val elapsedMillis: Long = 0,
    /** Live mirror of [TrackPointProcessor.currentTopSpeedMps] — robust peak (3-sample median, the
     *  [SpeedEngine.topSpeedMps] rule) over the accepted fixes of the current session/trip. Powers Stats' Speed section in real time: the
     *  displayed top speed is `max(last heavy recompute's stored value, this)` — see
     *  [com.personaltrack.ui.stats.StatsViewModel]'s class doc. */
    val topSpeedMps: Double = 0.0,
    val lastLat: Double? = null,
    val lastLon: Double? = null,
    /** True while auto-pause holds point storage because the user is stationary. */
    val autoPaused: Boolean = false,
    /** Set by [RecordingControllerImpl.resumeInternal], consumed by [RecordingService.beginRecording]
     *  (which republishes the snapshot with this back at false): a one-shot signal telling the service
     *  to force a segment break on the next stored fix ([TrackPointProcessor.seed]'s
     *  `forceSegmentBreakOnNextFix`), since a resume within the time-gap threshold would otherwise
     *  continue the old session's segment. */
    val resumed: Boolean = false,
)

enum class RecordingStatus { IDLE, RECORDING }
