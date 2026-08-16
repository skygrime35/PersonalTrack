package com.personaltrack.stats

import com.personaltrack.data.db.TrackPointEntity
import com.personaltrack.data.db.TripEntity
import java.time.LocalDateTime
import java.time.ZoneId

/** Deterministic fixtures for stats tests: fixed UTC clock, controlled dates and distances. */
val UTC: ZoneId = ZoneId.of("UTC")

fun ts(
    year: Int,
    month: Int,
    day: Int,
    hour: Int = 0,
    minute: Int = 0,
): Long = LocalDateTime.of(year, month, day, hour, minute).atZone(UTC).toInstant().toEpochMilli()

private var nextTripId = 1L

fun trip(
    year: Int,
    month: Int,
    day: Int,
    hour: Int = 0,
    minute: Int = 0,
    distanceMeters: Double = 1_000.0,
    movingTimeMillis: Long = 600_000L,
    id: Long = nextTripId++,
): TripEntity =
    TripEntity(
        id = id,
        startTs = ts(year, month, day, hour, minute),
        endTs = ts(year, month, day, hour, minute) + movingTimeMillis,
        distanceMeters = distanceMeters,
        movingTimeMillis = movingTimeMillis,
    )

fun point(
    tripId: Long,
    year: Int,
    month: Int,
    day: Int,
    hour: Int,
    minute: Int,
    lat: Double,
    lon: Double,
    segment: Int = 0,
): TrackPointEntity =
    TrackPointEntity(
        tripId = tripId,
        ts = ts(year, month, day, hour, minute),
        lat = lat,
        lon = lon,
        segment = segment,
    )

/** [TripEntity] + [TrackPointEntity] pair produced by [multiDayTrip]. */
data class MultiDayTripFixture(val trip: TripEntity, val points: List<TrackPointEntity>)

/**
 * One trip recorded/resumed across two days — J = 2026-01-31 (Saturday, ISO week 2026-W05) and
 * J+1 = 2026-02-01 (Sunday, same ISO week, next month) — moving ~1000.75 m on J and ~2001.51 m more
 * on J+1 (see [StatsEngineTest]'s point-attribution tests for the exact haversine figures). Exercises
 * [StatsEngine.periodSeries]/[StatsEngine.records]/[StatsEngine.weekdayProfile]'s point-based
 * attribution: with per-point-pair attribution the 1 km must land on J and the 2 km on J+1 — never
 * the whole ~3 km dumped on J alone (J = the trip's [TripEntity.startTs] day), which was the bug.
 * Picking J/J+1 in the same ISO week but different months also exercises WEEK granularity staying a
 * single bucket while MONTH splits into two.
 */
fun multiDayTrip(): MultiDayTripFixture {
    val t = trip(2026, 1, 31, hour = 10, distanceMeters = 3_002.2630194032, movingTimeMillis = 1_000L)
    val points =
        listOf(
            point(t.id, 2026, 1, 31, 10, 0, lat = 45.0, lon = 5.0),
            // ~1000.75 m further, still day J -> attributed to J (ts of this pair's second point).
            point(t.id, 2026, 1, 31, 20, 0, lat = 45.009, lon = 5.0),
            // ~2001.51 m further again, day J+1 -> attributed to J+1.
            point(t.id, 2026, 2, 1, 10, 0, lat = 45.027, lon = 5.0),
        )
    return MultiDayTripFixture(t, points)
}
