package com.personaltrack.core

import com.personaltrack.data.db.TrackPointEntity

/**
 * Splits points already ordered by ts into contiguous runs sharing the same
 * [TrackPointEntity.segment] value. Shared by [com.personaltrack.data.trips.TripMetrics] and
 * [com.personaltrack.recording.TripFinalizer] — both used to carry an identical private copy of
 * this exact function. [com.personaltrack.data.gpx.GpxWriter] keeps its own separate copy on
 * purpose (documented there): it splits for a different reason (one `<trkseg>` per run) and
 * living in `data/gpx` would pull that package into `core`'s dependency graph for no benefit.
 */
fun groupConsecutiveBySegment(points: List<TrackPointEntity>): List<List<TrackPointEntity>> {
    val groups = mutableListOf<MutableList<TrackPointEntity>>()
    for (point in points) {
        val current = groups.lastOrNull()
        if (current != null && current.last().segment == point.segment) {
            current.add(point)
        } else {
            groups.add(mutableListOf(point))
        }
    }
    return groups
}

/** Gap beyond which a Δt is an auto-pause/GPS hole, not time actually spent moving. Canonical value
 *  behind every moving-time computation in this codebase — [com.personaltrack.data.trips.TripMetrics],
 *  [com.personaltrack.recording.TripFinalizer] and [com.personaltrack.stats.StatsEngine] all gate their
 *  own moving-time sum on this same bound, via [movingTimeContributionMillis], so the three never drift
 *  apart the way [com.personaltrack.recording.TripFinalizer] and [com.personaltrack.data.trips.TripMetrics]
 *  once did (TripFinalizer summed every Δt unconditionally). */
const val MAX_MOVING_GAP_MILLIS = 60_000L

/** A consecutive pair's Δt, counted as moving time only when within [MAX_MOVING_GAP_MILLIS]; a larger
 *  gap contributes zero (it is an auto-pause/GPS hole, not movement). Shared by every moving-time sum
 *  in this codebase so the gate itself lives in exactly one place. */
fun movingTimeContributionMillis(deltaMillis: Long): Long = if (deltaMillis in 0..MAX_MOVING_GAP_MILLIS) deltaMillis else 0L
