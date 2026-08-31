package com.personaltrack.ui.map

import com.personaltrack.data.db.TrackPointEntity
import com.personaltrack.map.SegmentThinning
import kotlin.math.ceil

/**
 * Renders-only subsampling for the global map (must-have #8, perf note): beyond
 * [DOWNSAMPLE_THRESHOLD] points, keep 1 in N per continuous segment, always keeping each segment's
 * first and last fix so shapes and gaps stay intact. Never touches the database — this only thins
 * what gets handed to [com.personaltrack.map.TrackRenderer]. The per-segment run-splitting + stride
 * logic itself lives in [SegmentThinning], shared with [com.personaltrack.map.TrackThinning]'s
 * different point type.
 */
object TrackDownsampler {
    const val DOWNSAMPLE_THRESHOLD = 200_000

    fun downsample(
        points: List<TrackPointEntity>,
        threshold: Int = DOWNSAMPLE_THRESHOLD,
    ): List<TrackPointEntity> {
        if (points.size <= threshold) return points
        val factor = ceil(points.size.toDouble() / threshold).toInt().coerceAtLeast(2)
        return points
            .groupBy { it.tripId }
            .values
            .flatMap { tripPoints -> SegmentThinning.thin(tripPoints, factor) { it.segment } }
    }
}
