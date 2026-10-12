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

    /** Above this, a raw or derived sample is treated as a GPS spike, not real movement. Kept as its
     *  own named constant (this file's KDoc/tests read better locally-named) but defined in terms of
     *  [Geo.MAX_PLAUSIBLE_SPEED_MPS] so the canonical ~252 km/h value itself lives in one place —
     *  same cap [Geo.plausibleDistanceMeters] applies to distance summation elsewhere. */
    const val MAX_PLAUSIBLE_SPEED_MPS = Geo.MAX_PLAUSIBLE_SPEED_MPS

    /** Trips shorter than this never compete for "fastest trip" — a 50 m sprint isn't a meaningful average. */
    private const val MIN_FASTEST_TRIP_DISTANCE_METERS = 200.0

    /** Sliding-window size of the robust top speed ([robustPeak]): a median over this many samples. */
    private const val TOP_SPEED_WINDOW = 3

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
     * Returns the raw samples per trip id, in time order.
     */
    private fun plausibleSpeedSamples(points: List<TrackPointEntity>): Map<Long, List<Double>> =
        points.groupBy { it.tripId }.mapValues { (_, tripPoints) ->
            val sorted = tripPoints.sortedBy { it.ts }
            val samples = ArrayList<Double>(sorted.size)
            for (i in sorted.indices) {
                val curr = sorted[i]
                val speed =
                    if (i > 0 && sorted[i - 1].segment == curr.segment) {
                        val prev = sorted[i - 1]
                        plausibleSpeedBetween(prev.ts, prev.lat, prev.lon, curr.ts, curr.lat, curr.lon, curr.speedMps)
                    } else {
                        rawSpeedIfPlausible(curr.speedMps)
                    }
                if (speed != null) samples += speed
            }
            samples
        }

    /**
     * Robust peak of one trip's time-ordered [samples]: the maximum of the median over every sliding
     * window of [TOP_SPEED_WINDOW] consecutive samples. Since 0.21 every fused fix is stored, so a
     * single Doppler glitch (a 60 m/s reading in a 10 m/s drive, still under the plausibility cap)
     * would otherwise set the record; the median of three discards any single outlier yet keeps a
     * real peak that lasts at least two samples (2 s at 1 Hz, 14 s at 7 s). Fewer than
     * [TOP_SPEED_WINDOW] samples cannot be cross-checked and fall back to their raw maximum.
     */
    internal fun robustPeak(samples: List<Double>): Double {
        if (samples.size < TOP_SPEED_WINDOW) return samples.maxOrNull() ?: 0.0
        var peak = 0.0
        for (i in 1 until samples.size - 1) {
            peak = maxOf(peak, median3(samples[i - 1], samples[i], samples[i + 1]))
        }
        return peak
    }

    private fun median3(
        a: Double,
        b: Double,
        c: Double,
    ): Double = maxOf(minOf(a, b), minOf(maxOf(a, b), c))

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

    /** Highest sustained plausible speed across [points] (see [robustPeak]), filtered for GPS noise. 0.0 when none. */
    fun topSpeedMps(points: List<TrackPointEntity>): Double =
        plausibleSpeedSamples(points).values.maxOfOrNull { robustPeak(it) } ?: 0.0

    /**
     * Fastest trip by average moving speed (see [MIN_FASTEST_TRIP_DISTANCE_METERS]), or null if none
     * qualify. Trip-only — needs no points, unlike [topSpeedMps]/[speedRecords]'s `topSpeedMps`/
     * `topSpeedDate` fields — so [com.personaltrack.ui.stats.StatsViewModel]'s light, per-fix
     * recompute tier (which overlays a synthetic trip mirroring the live recording, the same way it
     * already does for [StatsEngine.records]) can call this directly instead of the full,
     * points-needing [speedRecords].
     */
    fun fastestTrip(trips: List<TripEntity>): TripEntity? =
        trips
            .filter { it.distanceMeters >= MIN_FASTEST_TRIP_DISTANCE_METERS && it.movingTimeMillis > 0 }
            .maxByOrNull { avgMovingSpeedMps(it) }

    /** Headline speed records. Never throws: an empty [trips] list yields [SpeedRecords.EMPTY]. */
    fun speedRecords(
        trips: List<TripEntity>,
        points: List<TrackPointEntity>,
        zone: ZoneId = ZoneId.systemDefault(),
    ): SpeedRecords {
        if (trips.isEmpty()) return SpeedRecords.EMPTY

        val fastest = fastestTrip(trips)

        val topSample = plausibleSpeedSamples(points).mapValues { robustPeak(it.value) }.maxByOrNull { it.value }
        val topSpeedTripDate =
            topSample?.let { (tripId, _) ->
                trips.find { it.id == tripId }?.let { Instant.ofEpochMilli(it.startTs).atZone(zone).toLocalDate() }
            }

        return SpeedRecords(
            globalAvgMovingSpeedMps = globalAvgMovingSpeedMps(trips),
            fastestTrip = fastest,
            fastestTripAvgSpeedMps = fastest?.let { avgMovingSpeedMps(it) } ?: 0.0,
            topSpeedMps = topSample?.value ?: 0.0,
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
