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
