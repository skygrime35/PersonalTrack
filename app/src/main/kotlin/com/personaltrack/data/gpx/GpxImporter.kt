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

        val newTrip =
            TripEntity(
                name = trip.name,
                startTs = timestamps.first(),
                endTs = timestamps.last(),
                state = TripState.COMPLETED,
            )
        val tripId = tripDao.insertTrip(newTrip)
        val points =
            trip.points.mapIndexed { index, point ->
                TrackPointEntity(
                    tripId = tripId,
                    ts = timestamps[index],
                    lat = point.lat,
                    lon = point.lon,
                    altitude = point.ele,
                    segment = point.segment,
                    speedMps = point.speedMps,
                    bearingDeg = point.course,
                    accuracyMeters = point.accuracyMeters,
                    verticalAccuracyMeters = point.verticalAccuracyMeters,
                    speedAccuracyMps = point.speedAccuracyMps,
                    provider = point.provider,
                )
            }
        tripDao.insertPoints(points)
        // Recomputed from the in-memory points list just built above, rather than re-reading the
        // whole trip back out of the DB right after writing it (TripMetrics.recomputeTripMetrics).
        // Sorted by ts first: TripMetrics.recompute expects the same ts-ascending order the DB round
        // trip's "ORDER BY ts ASC" query used to guarantee, and a GPX file's own point order is not
        // itself guaranteed chronological.
        tripDao.updateTrip(TripMetrics.recompute(newTrip.copy(id = tripId), points.sortedBy { it.ts }))
        return tripId
    }
}
