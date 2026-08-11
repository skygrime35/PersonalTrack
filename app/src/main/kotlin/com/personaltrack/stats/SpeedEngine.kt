package com.personaltrack.stats

import com.personaltrack.core.Geo
import com.personaltrack.data.db.TrackPointEntity
import com.personaltrack.data.db.TripEntity
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Pure speed engine: no DB, no Android — [TripEntity] and [TrackPointEntity] in, plain data
 * classes out. Companion to [StatsEngine], split out to keep the GPS-noise filtering
 * (see [MIN_SAMPLE_DT_SECONDS] / [MAX_PLAUSIBLE_SPEED_MPS]) self-contained.
 */
object SpeedEngine {
    /** Below this gap, consecutive fixes are too close together for a stable derived speed (GPS jitter). */
    const val MIN_SAMPLE_DT_SECONDS = 2.0

    /** ~252 km/h: above this, a raw or derived sample is treated as a GPS spike, not real movement. */
    const val MAX_PLAUSIBLE_SPEED_MPS = 70.0

    /** Trips shorter than this never compete for "fastest trip" — a 50 m sprint isn't a meaningful average. */
    private const val MIN_FASTEST_TRIP_DISTANCE_METERS = 200.0

    /** distanceMeters / movingTimeMillis for one trip; 0.0 when [TripEntity.movingTimeMillis] is 0. */
    fun avgMovingSpeedMps(trip: TripEntity): Double =
        if (trip.movingTimeMillis <= 0) 0.0 else trip.distanceMeters / (trip.movingTimeMillis / 1000.0)

    /** Distance-weighted average moving speed across all [trips]; 0.0 when total moving time is 0. */
    fun globalAvgMovingSpeedMps(trips: List<TripEntity>): Double {
        val totalMovingTimeMillis = trips.sumOf { it.movingTimeMillis }
        if (totalMovingTimeMillis <= 0) return 0.0
        val totalDistanceMeters = trips.sumOf { it.distanceMeters }
        return totalDistanceMeters / (totalMovingTimeMillis / 1000.0)
    }

    /** Average moving speed derived from a [PeriodBucket]'s cumulated distance/moving time; 0.0 when empty. */
    fun bucketAvgSpeedMps(bucket: PeriodBucket): Double =
        if (bucket.movingTimeMillis <= 0) 0.0 else bucket.distanceMeters / (bucket.movingTimeMillis / 1000.0)

    /**
     * One plausible speed sample per point: the point's own [TrackPointEntity.speedMps] when present,
     * otherwise derived from the gap to the previous point of the *same* trip and segment (a segment
     * change means an auto-pause or GPS gap, so it never yields a fake sprint). Filters GPS noise:
     * gaps under [MIN_SAMPLE_DT_SECONDS] and speeds above [MAX_PLAUSIBLE_SPEED_MPS] are dropped.
     */
    private fun plausibleSpeedSamples(points: List<TrackPointEntity>): List<Pair<Long, Double>> {
        val samples = mutableListOf<Pair<Long, Double>>()
        for ((tripId, tripPoints) in points.groupBy { it.tripId }) {
            val sorted = tripPoints.sortedBy { it.ts }
            for (i in sorted.indices) {
                val curr = sorted[i]
                val speed =
                    if (i > 0 && sorted[i - 1].segment == curr.segment) {
                        val prev = sorted[i - 1]
                        plausibleSpeedBetween(prev.ts, prev.lat, prev.lon, curr.ts, curr.lat, curr.lon, curr.speedMps)
                    } else {
                        rawSpeedIfPlausible(curr.speedMps)
                    }
                if (speed != null) samples += tripId to speed
            }
        }
        return samples
    }

    /**
     * A single plausible speed sample between two consecutive fixes of the same trip/segment: the
     * current fix's own device (Doppler) speed when present and plausible, otherwise distance/Δt
     * derived from the gap to the previous fix. Returns null when neither is plausible (GPS jitter
     * below [MIN_SAMPLE_DT_SECONDS], or a spike above [MAX_PLAUSIBLE_SPEED_MPS]). Public so map
     * rendering (SPEED heatmap mode) reuses the exact same noise-filtering rules as the stats
     * engine, instead of duplicating [MIN_SAMPLE_DT_SECONDS]/[MAX_PLAUSIBLE_SPEED_MPS].
     */
    fun plausibleSpeedBetween(
        prevTs: Long,
        prevLat: Double,
        prevLon: Double,
        currTs: Long,
        currLat: Double,
        currLon: Double,
        currSpeedMps: Float?,
    ): Double? {
        rawSpeedIfPlausible(currSpeedMps)?.let { return it }
        val dtSeconds = (currTs - prevTs) / 1000.0
        if (dtSeconds < MIN_SAMPLE_DT_SECONDS) return null
        val distance = Geo.haversineMeters(prevLat, prevLon, currLat, currLon)
        return (distance / dtSeconds).takeIf { it <= MAX_PLAUSIBLE_SPEED_MPS }
    }

    private fun rawSpeedIfPlausible(speedMps: Float?): Double? = speedMps?.toDouble()?.takeIf { it in 0.0..MAX_PLAUSIBLE_SPEED_MPS }

    /** Highest plausible speed observed across [points], filtered for GPS noise. 0.0 when none. */
    fun topSpeedMps(points: List<TrackPointEntity>): Double = plausibleSpeedSamples(points).maxOfOrNull { it.second } ?: 0.0

    /** Headline speed records. Never throws: an empty [trips] list yields [SpeedRecords.EMPTY]. */
    fun speedRecords(
        trips: List<TripEntity>,
        points: List<TrackPointEntity>,
        zone: ZoneId = ZoneId.systemDefault(),
    ): SpeedRecords {
        if (trips.isEmpty()) return SpeedRecords.EMPTY

        val fastestTrip =
            trips
                .filter { it.distanceMeters >= MIN_FASTEST_TRIP_DISTANCE_METERS && it.movingTimeMillis > 0 }
                .maxByOrNull { avgMovingSpeedMps(it) }

        val topSample = plausibleSpeedSamples(points).maxByOrNull { it.second }
        val topSpeedTripDate =
            topSample?.let { (tripId, _) ->
                trips.find { it.id == tripId }?.let { Instant.ofEpochMilli(it.startTs).atZone(zone).toLocalDate() }
            }

        return SpeedRecords(
            globalAvgMovingSpeedMps = globalAvgMovingSpeedMps(trips),
            fastestTrip = fastestTrip,
            fastestTripAvgSpeedMps = fastestTrip?.let { avgMovingSpeedMps(it) } ?: 0.0,
            topSpeedMps = topSample?.second ?: 0.0,
            topSpeedDate = topSpeedTripDate,
        )
    }
}

/**
 * Headline speed records. All-nullable/zero-valued fields degrade gracefully to an empty result
 * when there are no trips at all, instead of throwing.
 */
data class SpeedRecords(
    val globalAvgMovingSpeedMps: Double,
    val fastestTrip: TripEntity?,
    val fastestTripAvgSpeedMps: Double,
    val topSpeedMps: Double,
    val topSpeedDate: LocalDate?,
) {
    companion object {
        val EMPTY =
            SpeedRecords(
                globalAvgMovingSpeedMps = 0.0,
                fastestTrip = null,
                fastestTripAvgSpeedMps = 0.0,
                topSpeedMps = 0.0,
                topSpeedDate = null,
            )
    }
}
