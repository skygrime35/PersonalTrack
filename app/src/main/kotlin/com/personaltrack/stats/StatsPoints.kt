package com.personaltrack.stats

import com.personaltrack.data.db.TrackPointEntity

/**
 * The Stats screen keeps every completed trip's points for as long as its tab lives (it recomputes on each live tick and
 * granularity change). The engines ([StatsEngine], [SpeedEngine], [ExplorationEngine]) read only the trip, time,
 * position, segment and Doppler speed of a point, so a kept point drops the rest: about 110 bytes instead of 230 (the
 * boxed altitude and accuracies, the provider string), which the Stats tab held alongside the global map when 0.27.3
 * ran out of memory (`AGENTS/errors/recording/2026-11-12-crash-loop-while-recording-0272.md`).
 */
object StatsPoints {
    fun slim(point: TrackPointEntity): TrackPointEntity =
        TrackPointEntity(
            id = point.id,
            tripId = point.tripId,
            ts = point.ts,
            lat = point.lat,
            lon = point.lon,
            speedMps = point.speedMps,
            segment = point.segment,
        )
}
