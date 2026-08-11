package com.personaltrack.recording

import com.personaltrack.core.Geo
import com.personaltrack.data.db.TrackPointEntity

/**
 * Pure, stateful pipeline turning raw GPS fixes into stored points: rejects poor-accuracy fixes,
 * increments [ProcessedPoint.segment] across GPS gaps/pauses (delta between *stored* points over
 * `3 * intervalMillis`), and keeps running totals. Distance accumulates across every consecutive
 * stored pair (segment gaps included); moving time only accumulates within the same segment, since
 * a segment break is exactly where "hors pauses" time must not be counted.
 */
class TrackPointProcessor {
    private var lastPoint: StoredFix? = null
    private var currentSegment: Int = 0
    private var totalDistanceMeters: Double = 0.0
    private var totalMovingTimeMillis: Long = 0L

    /** Rebuilds internal state from points already persisted for the trip (service restart mid-trip). */
    fun seed(points: List<TrackPointEntity>) {
        lastPoint = points.lastOrNull()?.let { StoredFix(it.lat, it.lon, it.ts) }
        currentSegment = points.lastOrNull()?.segment ?: 0
        totalDistanceMeters = Geo.pathLengthMeters(points.map { it.lat to it.lon })
        totalMovingTimeMillis =
            points.zipWithNext().sumOf { (a, b) -> if (a.segment == b.segment) (b.ts - a.ts) else 0L }
    }

    /** Returns the processed point to store, or null when the fix is rejected (accuracy too low). */
    fun process(
        fix: RawFix,
        intervalMillis: Long,
    ): ProcessedPoint? {
        if (fix.accuracyMeters != null && fix.accuracyMeters > MAX_ACCURACY_METERS) return null

        val previous = lastPoint
        if (previous != null) {
            val gapMillis = fix.ts - previous.ts
            val isNewSegment = gapMillis > intervalMillis * SEGMENT_GAP_MULTIPLIER
            if (isNewSegment) {
                currentSegment++
            } else {
                totalMovingTimeMillis += gapMillis
            }
            totalDistanceMeters += Geo.haversineMeters(previous.lat, previous.lon, fix.lat, fix.lon)
        }

        val segment = currentSegment
        lastPoint = StoredFix(fix.lat, fix.lon, fix.ts)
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

    private data class StoredFix(val lat: Double, val lon: Double, val ts: Long)

    data class RawFix(
        val lat: Double,
        val lon: Double,
        val ts: Long,
        val accuracyMeters: Float? = null,
        val altitude: Double? = null,
        val speedMps: Float? = null,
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

    companion object {
        const val MAX_ACCURACY_METERS = 50f
        const val SEGMENT_GAP_MULTIPLIER = 3
    }
}
