package com.personaltrack.recording

import com.personaltrack.core.Geo
import com.personaltrack.data.db.TrackPointEntity

/**
 * Pure trip finalization: derives endTs/distance/movingTime from the points actually stored for
 * a trip. Used both for a normal stop() and for recovering a trip left RECORDING by a crash/reboot
 * (no live service state to rely on, only what made it to the database).
 */
object TripFinalizer {
    data class Result(
        val endTs: Long,
        val distanceMeters: Double,
        val movingTimeMillis: Long,
    )

    fun finalize(
        startTs: Long,
        points: List<TrackPointEntity>,
    ): Result {
        val endTs = points.lastOrNull()?.ts ?: startTs
        val distanceMeters = Geo.pathLengthMeters(points.map { it.lat to it.lon })
        val movingTimeMillis =
            points.zipWithNext().sumOf { (a, b) -> if (a.segment == b.segment) (b.ts - a.ts) else 0L }
        return Result(endTs, distanceMeters, movingTimeMillis)
    }
}
