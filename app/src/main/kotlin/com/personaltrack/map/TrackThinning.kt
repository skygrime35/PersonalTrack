package com.personaltrack.map

import kotlin.math.ceil

/**
 * Stride-based point thinning shared by [SpeedTrackCalculator] and [AltitudeTrackCalculator] once
 * their combined pair count exceeds their respective thresholds, and by TripDetailScreen's
 * `thinnedForPreview` for its map render/preview. The actual per-segment run-splitting + stride
 * logic lives in [SegmentThinning] (shared, in turn, with
 * [com.personaltrack.ui.map.TrackDownsampler]'s different point type) — kept every Nth point within
 * each contiguous same-segment run, plus that run's first/last fix, so a thinned track never loses
 * its segment boundaries or endpoints.
 */
internal object TrackThinning {
    fun thin(
        points: List<TrackRenderer.TrackPoint>,
        stride: Int,
    ): List<TrackRenderer.TrackPoint> = SegmentThinning.thin(points, stride) { it.segment }

    /**
     * Shared stride/thinning tail for [SpeedTrackCalculator.speedSegments] and
     * [AltitudeTrackCalculator.altitudeSegments]: derives a uniform stride from [tracksByTrip]'s
     * combined pair count vs [pairThreshold] (no-op below it), thins each trip's points via [thin]
     * when a stride applies, then hands the (possibly thinned) points to [segmentsForTrip].
     */
    fun <S> buildThinnedSegments(
        tracksByTrip: Map<Long, List<TrackRenderer.TrackPoint>>,
        pairThreshold: Int,
        segmentsForTrip: (List<TrackRenderer.TrackPoint>) -> List<S>,
    ): List<S> {
        val rawPairCount = tracksByTrip.values.sumOf { (it.size - 1).coerceAtLeast(0) }
        val stride =
            if (rawPairCount > pairThreshold) {
                ceil(rawPairCount.toDouble() / pairThreshold).toInt().coerceAtLeast(2)
            } else {
                1
            }
        return tracksByTrip.values.flatMap { points ->
            segmentsForTrip(if (stride > 1) thin(points, stride) else points)
        }
    }
}
