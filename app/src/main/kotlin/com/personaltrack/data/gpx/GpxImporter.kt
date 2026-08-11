package com.personaltrack.data.gpx

import com.personaltrack.data.db.TrackPointEntity
import com.personaltrack.data.db.TripDao
import com.personaltrack.data.db.TripEntity
import com.personaltrack.data.db.TripState
import com.personaltrack.data.trips.TripMetrics

/**
 * Turns a parsed GPX file into COMPLETED trips (must-have #10). Distance and moving time are
 * always recomputed from the imported points via [TripMetrics] — never trusted from the file.
 */
class GpxImporter(private val tripDao: TripDao) {
    /** Imports every track in [result] as a new trip. Returns the created trip ids, in order. */
    suspend fun import(
        result: GpxParseResult,
        importTimeMillis: Long = System.currentTimeMillis(),
    ): List<Long> = result.trips.mapNotNull { trip -> importTrip(trip, importTimeMillis) }

    private suspend fun importTrip(
        trip: GpxTrip,
        importTimeMillis: Long,
    ): Long? {
        if (trip.points.isEmpty()) return null

        // A file with no <time> at all gets a synthetic timeline anchored at import time, points
        // spaced 1s apart, rather than mixing real epoch values with missing ones.
        val timestamps =
            if (trip.points.all { it.ts != null }) {
                trip.points.map { requireNotNull(it.ts) }
            } else {
                trip.points.indices.map { index -> importTimeMillis + index * 1_000L }
            }

        val tripId =
            tripDao.insertTrip(
                TripEntity(
                    name = trip.name,
                    startTs = timestamps.first(),
                    endTs = timestamps.last(),
                    state = TripState.COMPLETED,
                ),
            )
        tripDao.insertPoints(
            trip.points.mapIndexed { index, point ->
                TrackPointEntity(
                    tripId = tripId,
                    ts = timestamps[index],
                    lat = point.lat,
                    lon = point.lon,
                    altitude = point.ele,
                    segment = point.segment,
                )
            },
        )
        TripMetrics.recomputeTripMetrics(tripDao, tripId)
        return tripId
    }
}
