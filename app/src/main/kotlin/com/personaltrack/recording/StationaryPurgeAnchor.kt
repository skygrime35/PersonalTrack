package com.personaltrack.recording

import com.personaltrack.data.db.TrackPointEntity
import com.personaltrack.stats.smoothing.RobustTrackSmoother
import com.personaltrack.stats.smoothing.SmoothedTotals

/**
 * Where `RecordingService.cleanUpStationaryJitter`'s retroactive DELETE may start once auto-pause
 * engages: everything stored after the returned timestamp is deleted. Two independent protections
 * stand between [AutoPauseDetector]'s anchor and real, stored movement.
 *
 * 1. **Current segment.** [AutoPauseDetector]'s anchor can lag behind the stored trip (its drift and
 *    Doppler heuristics are coarser than any stored point, and a Doppler median full of near-zero
 *    readings from before a hole can veto its resume). If the anchor falls before the current
 *    segment even starts, nothing in that segment is deleted rather than guessing which of its
 *    points are real: a few stray jitter points surviving is far cheaper than deleting real distance.
 * 2. **Smoothed motion.** Since 0.21 every fix is stored, so the points after the anchor include
 *    whatever was really travelled before the stop: up to two fixes at a walk (the Doppler resume
 *    streak), up to about 20 s at a slow walk (the drift band), or a whole movement burst the
 *    Doppler veto hid. The boundary therefore never falls before the last point the smoothed geometry
 *    reached moving (at [SmoothedTotals.MOVING_SPEED_MPS] or more): only the trailing stationary run
 *    is purged. A stop's zero-velocity update keeps its smoothed jitter well under that speed, so the
 *    jitter still goes.
 */
object StationaryPurgeAnchor {
    /**
     * [points] must be ordered by ts (every `TripDao` query already returns them that way) and read
     * fresh, immediately before the DELETE it guards, so the "current segment" and the smoothed motion
     * reflect whatever [TrackPointProcessor] has committed by then.
     */
    fun computeSafeAfterTs(
        points: List<TrackPointEntity>,
        detectorAnchorTs: Long,
    ): Long {
        val currentSegment = points.lastOrNull()?.segment ?: return detectorAnchorTs
        val currentSegmentPoints = points.filter { it.segment == currentSegment }
        if (detectorAnchorTs < currentSegmentPoints.first().ts) return currentSegmentPoints.last().ts
        return lastMovingTs(points, detectorAnchorTs) ?: detectorAnchorTs
    }

    /**
     * Timestamp of the last point after [afterTs] that the smoothed geometry reached moving
     * ([SmoothedTotals.movedOver] over the pair ending at it), if any. The pair entering the window
     * counts too: a walk up to the first point after the anchor keeps that point.
     */
    private fun lastMovingTs(
        points: List<TrackPointEntity>,
        afterTs: Long,
    ): Long? {
        val first = points.indexOfFirst { it.ts > afterTs }
        if (first < 0) return null
        val from = maxOf(first - 1, 0)
        val track = RobustTrackSmoother.smoothTail(points, from)
        for (i in points.size - 1 downTo from + 1) {
            val k = i - from
            val distance =
                SmoothedTotals.pairDistanceMeters(
                    points[i - 1],
                    track.lat[k - 1],
                    track.lon[k - 1],
                    points[i],
                    track.lat[k],
                    track.lon[k],
                )
            if (SmoothedTotals.movedOver(distance, points[i].ts - points[i - 1].ts)) return points[i].ts
        }
        return null
    }
}
