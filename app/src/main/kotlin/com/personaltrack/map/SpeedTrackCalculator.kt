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
     *
     * Lowered from 50_000: each pair becomes its own tiny (2-point) feature, and — because
     * [SpeedTrackRenderer] needs `withTolerance(0f)` to keep those mini-features from being
     * simplified away at low zoom (see its doc) — every one of them gets tiled at every zoom level
     * from 0 up to the source's maxzoom, each tiling pass duplicating features that fall within the
     * per-tile buffer into neighboring tiles. 15_000 keeps that fixed per-feature tiling cost down
     * by 70% versus the old cap, in exchange for a visual step [TrackThinning]'s existing uniform
     * stride already makes imperceptible: a speed gradient reads the same whether it's drawn from
     * every fix or every third one. Chosen as the same order of magnitude as
     * [com.personaltrack.ui.map.GlobalMapViewModel]'s HEATMAP_POINT_THRESHOLD (25_000 points): SPEED's
     * pairs carry 2 vertices each, so 15_000 pairs is a comparable total-vertex budget to HALO's
     * 25_000 single-point features.
     */
    const val PAIR_THRESHOLD = 15_000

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
        return tracksByTrip.values.flatMap { points ->
            segmentsForTrip(if (stride > 1) TrackThinning.thin(points, stride) else points)
        }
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
}
