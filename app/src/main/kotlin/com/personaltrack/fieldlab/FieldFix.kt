package com.personaltrack.fieldlab

/**
 * Every field of one delivered `android.location.Location`, null where the fix has no such reading, copied out by
 * [FieldLogSession] so the record format ([FieldLogRecords.fix]) stays pure JVM.
 */
data class FieldFix(
    /** Fix time, epoch ms (`Location.time`). */
    val time: Long,
    /** Fix time on the monotonic clock (`Location.elapsedRealtimeNanos`). */
    val elapsedRealtimeNanos: Long,
    val lat: Double,
    val lon: Double,
    val altitude: Double? = null,
    val accuracy: Float? = null,
    val verticalAccuracy: Float? = null,
    val speed: Float? = null,
    val speedAccuracy: Float? = null,
    val bearing: Float? = null,
    val bearingAccuracy: Float? = null,
    val provider: String? = null,
    val isMock: Boolean = false,
)
