package com.personaltrack.map

import kotlin.math.ceil

/**
 * Pure geometry+altitude math for the ALTITUDE heatmap mode: turns per-trip point lists into
 * per-pair segments carrying a plausible altitude, so a renderer only has to turn the result into
 * MapLibre features. Kept separate from any renderer (which allocates real MapLibre native
 * objects) so this is JVM-testable without a map engine, like [SpeedTrackCalculator].
 */
object AltitudeTrackCalculator {
    /** One consecutive-pair segment with its altitude (meters), ready to become a GeoJSON LineString. */
    data class AltitudeSegment(
        val fromLat: Double,
        val fromLon: Double,
        val toLat: Double,
        val toLon: Double,
        val altitudeM: Double,
    )

    /**
     * Builds altitude segments for every trip in [tracksByTrip]. A pair's value is the average of
     * its two endpoints' altitudes when both are known, the single known altitude when only one
     * is, and the pair is skipped entirely when neither endpoint carries one — unlike
     * [SpeedTrackCalculator], no timestamp is required. Applies [SpeedTrackCalculator.PAIR_THRESHOLD]
     * thinning (shared with SPEED mode, via [TrackThinning]) across the combined set when the raw
     * pair count would exceed it.
     */
    fun altitudeSegments(
        tracksByTrip: Map<Long, List<TrackRenderer.TrackPoint>>,
        pairThreshold: Int = SpeedTrackCalculator.PAIR_THRESHOLD,
    ): List<AltitudeSegment> {
        val rawPairCount = tracksByTrip.values.sumOf { (it.size - 1).coerceAtLeast(0) }
        val stride =
            if (rawPairCount > pairThreshold) {
                ceil(rawPairCount.toDouble() / pairThreshold).toInt().coerceAtLeast(2)
            } else {
                1
            }
        return tracksByTrip.values.flatMap { points ->
            segmentsForTrip(if (stride > 1) TrackThinning.thin(points, stride) else points)
        }
    }

    private fun segmentsForTrip(points: List<TrackRenderer.TrackPoint>): List<AltitudeSegment> {
        if (points.size < 2) return emptyList()
        val result = mutableListOf<AltitudeSegment>()
        for (i in 1 until points.size) {
            val prev = points[i - 1]
            val curr = points[i]
            if (prev.segment != curr.segment) continue
            val altitude = pairAltitude(prev.altitude, curr.altitude) ?: continue
            result += AltitudeSegment(prev.lat, prev.lon, curr.lat, curr.lon, altitude)
        }
        return result
    }

    private fun pairAltitude(
        from: Double?,
        to: Double?,
    ): Double? =
        when {
            from != null && to != null -> (from + to) / 2.0
            from != null -> from
            to != null -> to
            else -> null
        }
}
