package com.personaltrack.ui.map

import com.personaltrack.data.db.TrackPointEntity
import com.personaltrack.map.RenderedLine
import com.personaltrack.map.SegmentThinning
import com.personaltrack.map.TrackRenderer
import com.personaltrack.map.toTrackPoint
import kotlin.math.ceil

/**
 * Renders-only point budgets of the global map (must-have #8, perf note). Never touches the database:
 * this only bounds what gets handed to [com.personaltrack.map.TrackRenderer].
 *
 * - [linesByTrip], the trace lines: beyond [DOWNSAMPLE_THRESHOLD] points, every trip's line is drawn
 *   curved and simplified within [RenderedLine.OVERVIEW_TOLERANCE_METERS] (raised until the lines fit
 *   the threshold), so a big history never cuts a corner by more than that tolerance.
 * - [downsample], the HALO heatmap's points: 1 in N per continuous segment ([SegmentThinning]),
 *   always each segment's first and last fix. A uniform stride is right there and only there: the
 *   heatmap draws point density, which a stride preserves and a line simplification (straights
 *   collapsing to their ends) would not.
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

    /** [points] (several trips, each ts-ascending) as one line per trip, within [threshold] vertices. */
    internal fun linesByTrip(
        points: List<TrackPointEntity>,
        threshold: Int = DOWNSAMPLE_THRESHOLD,
    ): Map<Long, List<TrackRenderer.TrackPoint>> {
        val byTrip = points.groupBy({ it.tripId }, { it.toTrackPoint() })
        if (points.size <= threshold) return byTrip
        return RenderedLine.ofTrips(byTrip, RenderedLine.OVERVIEW_TOLERANCE_METERS, threshold)
    }
}
