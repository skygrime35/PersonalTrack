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
