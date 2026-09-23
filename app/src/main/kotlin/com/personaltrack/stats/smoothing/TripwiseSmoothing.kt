package com.personaltrack.stats.smoothing

import com.personaltrack.data.db.TrackPointEntity

/**
 * [RobustTrackSmoother] over a list mixing several trips (the global map's history, the merge
 * preview): each trip smoothed on its own, since smoothing them as one list would let one trip's
 * last fix pull the next trip's first whenever the two sit within a run gap or interleave in time.
 * Each trip is smoothed exactly once, so a caller drawing the geometry and summing the totals
 * ([totals]) pays for a single pass.
 */
class TripwiseSmoothing(private val points: List<TrackPointEntity>) {
    private val pointsByTrip: Map<Long, List<TrackPointEntity>> = points.groupBy { it.tripId }
    private val tracks: Map<Long, SmoothedTrack> = pointsByTrip.mapValues { (_, tripPoints) -> RobustTrackSmoother.smooth(tripPoints) }

    /** [points] in their input order, each with its trip's smoothed geometry. */
    fun smoothedPoints(): List<TrackPointEntity> {
        val smoothedByTrip = pointsByTrip.mapValues { (tripId, tripPoints) -> tracks.getValue(tripId).applyTo(tripPoints).iterator() }
        return points.map { smoothedByTrip.getValue(it.tripId).next() }
    }

    /** [SmoothedTotals] of [tripId]'s points in this list (all of them, in input order). */
    fun totals(tripId: Long): TripTotals {
        val tripPoints = pointsByTrip[tripId] ?: return TripTotals.ZERO
        return SmoothedTotals.of(tripPoints, tracks.getValue(tripId))
    }
}
