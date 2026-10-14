package com.personaltrack.map

import com.personaltrack.stats.SpeedEngine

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
     * by 70% versus the old cap. Past it, [ColoredRuns] merges runs of pairs of nearly the same
     * speed (band [SPEED_BAND_MPS], doubled until the pieces fit) into one piece each, their line
     * simplified within a tolerance rather than strided, so no corner is cut. Chosen as the same order of magnitude as
     * [com.personaltrack.ui.map.GlobalMapViewModel]'s HEATMAP_POINT_THRESHOLD (25_000 points): SPEED's
     * pairs carry 2 vertices each, so 15_000 pairs is a comparable total-vertex budget to HALO's
     * 25_000 single-point features.
     */
    const val PAIR_THRESHOLD = 15_000

    /** Initial speed band of a merged run past [PAIR_THRESHOLD] ([ColoredRuns]): 1.8 km/h, invisible
     *  on a ramp spanning the trips' speed range. */
    const val SPEED_BAND_MPS = 0.5

    /** One consecutive-pair segment with its plausible speed (m/s), ready to become a GeoJSON LineString. */
    data class SpeedSegment(
        val fromLat: Double,
        val fromLon: Double,
        val toLat: Double,
        val toLon: Double,
        val speedMps: Double,
        /** The pair is a long `segment` break, drawn dashed ([DashedJoins]). */
        val dashedJoin: Boolean = false,
        /** The curve's vertices between the two ends ([TrackCurves.between]), drawn in the same colour:
         *  empty for a straight pair. */
        val via: List<TrackRenderer.TrackPoint> = emptyList(),
    )

    /**
     * Builds speed segments for every trip in [tracksByTrip], one per consecutive pair, a `segment`
     * break included so the trip draws continuous (see `continuousLineOf` in TrackGeometry.kt). Points lacking [TrackRenderer.TrackPoint.ts]
     * (callers that never populate it) simply never yield a segment, since a speed can't be derived
     * or attributed without a timestamp. Bounded by [pairThreshold] across the combined set
     * ([ColoredRuns.bounded]).
     */
    fun speedSegments(
        tracksByTrip: Map<Long, List<TrackRenderer.TrackPoint>>,
        pairThreshold: Int = PAIR_THRESHOLD,
    ): List<SpeedSegment> =
        ColoredRuns.bounded(tracksByTrip.values.map(::pairsForTrip), pairThreshold, SPEED_BAND_MPS).map {
            SpeedSegment(it.fromLat, it.fromLon, it.toLat, it.toLon, it.value, it.dashed, it.via)
        }

    private fun pairsForTrip(points: List<TrackRenderer.TrackPoint>): List<ColoredPair> {
        if (points.size < 2) return emptyList()
        val result = mutableListOf<ColoredPair>()
        for (i in 1 until points.size) {
            val prev = points[i - 1]
            val curr = points[i]
            val prevTs = prev.ts ?: continue
            val currTs = curr.ts ?: continue
            val speed =
                SpeedEngine.plausibleSpeedBetween(prevTs, prev.lat, prev.lon, currTs, curr.lat, curr.lon, curr.speedMps)
                    ?: continue
            val dashed = DashedJoins.isDashed(prev, curr)
            val via = if (dashed) emptyList() else TrackCurves.between(prev, curr)
            result += ColoredPair(prev.lat, prev.lon, curr.lat, curr.lon, speed, dashed, via)
        }
        return result
    }
}
