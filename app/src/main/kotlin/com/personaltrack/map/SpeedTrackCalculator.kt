package com.personaltrack.map

import com.personaltrack.stats.SpeedEngine
import kotlin.math.ceil

/**
 * Pure geometry+speed math for the SPEED heatmap mode: turns per-trip point lists into
 * per-pair segments carrying a plausible speed, so [SpeedTrackRenderer] only has to turn the
 * result into MapLibre features. Kept separate from [SpeedTrackRenderer] (which allocates real
 * MapLibre native objects) so this is JVM-testable without a map engine, like [LayerAnchor].
 */
object SpeedTrackCalculator {
    /**
     * Beyond this many pair-segments, thin further before building features: SPEED mode draws
     * one LineString per consecutive pair — roughly double the geometry of TRACES mode for the
     * same point count — so it needs a tighter cap than [com.personaltrack.ui.map.TrackDownsampler].
     */
    const val PAIR_THRESHOLD = 50_000

    /** One consecutive-pair segment with its plausible speed (m/s), ready to become a GeoJSON LineString. */
    data class SpeedSegment(
        val fromLat: Double,
        val fromLon: Double,
        val toLat: Double,
        val toLon: Double,
        val speedMps: Double,
    )

    /**
     * Builds speed segments for every trip in [tracksByTrip]. Points lacking [TrackRenderer.TrackPoint.ts]
     * (callers that never populate it) simply never yield a segment, since a speed can't be derived
     * or attributed without a timestamp. Applies [PAIR_THRESHOLD] thinning across the combined set
     * when the raw pair count would exceed it.
     */
    fun speedSegments(
        tracksByTrip: Map<Long, List<TrackRenderer.TrackPoint>>,
        pairThreshold: Int = PAIR_THRESHOLD,
    ): List<SpeedSegment> {
        val rawPairCount = tracksByTrip.values.sumOf { (it.size - 1).coerceAtLeast(0) }
        val stride =
            if (rawPairCount > pairThreshold) {
                ceil(rawPairCount.toDouble() / pairThreshold).toInt().coerceAtLeast(2)
            } else {
                1
            }
        return tracksByTrip.values.flatMap { points -> segmentsForTrip(if (stride > 1) thin(points, stride) else points) }
    }

    private fun segmentsForTrip(points: List<TrackRenderer.TrackPoint>): List<SpeedSegment> {
        if (points.size < 2) return emptyList()
        val result = mutableListOf<SpeedSegment>()
        for (i in 1 until points.size) {
            val prev = points[i - 1]
            val curr = points[i]
            if (prev.segment != curr.segment) continue
            val prevTs = prev.ts ?: continue
            val currTs = curr.ts ?: continue
            val speed =
                SpeedEngine.plausibleSpeedBetween(prevTs, prev.lat, prev.lon, currTs, curr.lat, curr.lon, curr.speedMps)
                    ?: continue
            result += SpeedSegment(prev.lat, prev.lon, curr.lat, curr.lon, speed)
        }
        return result
    }

    /** Keeps every Nth point within each contiguous same-segment run, plus that run's first/last fix. */
    private fun thin(
        points: List<TrackRenderer.TrackPoint>,
        stride: Int,
    ): List<TrackRenderer.TrackPoint> {
        val result = mutableListOf<TrackRenderer.TrackPoint>()
        var start = 0
        while (start < points.size) {
            var end = start + 1
            while (end < points.size && points[end].segment == points[start].segment) end++
            result += thinRun(points.subList(start, end), stride)
            start = end
        }
        return result
    }

    private fun thinRun(
        run: List<TrackRenderer.TrackPoint>,
        stride: Int,
    ): List<TrackRenderer.TrackPoint> {
        if (run.size <= 2) return run
        val kept = mutableListOf(run.first())
        for (i in 1 until run.size - 1) {
            if (i % stride == 0) kept += run[i]
        }
        kept += run.last()
        return kept
    }
}
