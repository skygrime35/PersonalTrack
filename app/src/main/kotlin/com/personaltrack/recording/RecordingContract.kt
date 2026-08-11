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

    /** Stops the current trip: finalizes distance/duration, marks it COMPLETED. */
    fun stop()
}

/** Live snapshot rendered by the tile, the notification and the Record screen. */
data class RecordingSnapshot(
    val status: RecordingStatus = RecordingStatus.IDLE,
    val tripId: Long? = null,
    val startedAtTs: Long? = null,
    val distanceMeters: Double = 0.0,
    val elapsedMillis: Long = 0,
    val lastLat: Double? = null,
    val lastLon: Double? = null,
    /** True while auto-pause holds point storage because the user is stationary. */
    val autoPaused: Boolean = false,
)

enum class RecordingStatus { IDLE, RECORDING }
