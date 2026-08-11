package com.personaltrack.stats

import com.personaltrack.data.db.TripEntity
import java.time.LocalDate

/** Bucket size for [StatsEngine.periodSeries]. Weeks are ISO weeks (Monday start). */
enum class Granularity { DAY, WEEK, MONTH, YEAR }

/**
 * One bucket of a continuous time series. [startTs]/[endTs] are epoch millis, [endTs] exclusive.
 * Empty buckets (no trip in range) are included so charts don't skip gaps silently.
 */
data class PeriodBucket(
    val label: String,
    val startTs: Long,
    val endTs: Long,
    val distanceMeters: Double,
    val movingTimeMillis: Long,
    val tripCount: Int,
)

/** The biggest single day by cumulated distance across all trips started that day. */
data class DayDistance(val date: LocalDate, val distanceMeters: Double)

/**
 * Headline records. All-nullable/zero-valued fields degrade gracefully to an empty result
 * when there are no trips at all, instead of throwing.
 */
data class Records(
    val totalTrips: Int,
    val totalDistanceMeters: Double,
    val totalMovingTimeMillis: Long,
    val longestTripByDistance: TripEntity?,
    val longestTripByDuration: TripEntity?,
    val biggestDayByDistance: DayDistance?,
    val longestActiveDayStreak: Int,
) {
    companion object {
        val EMPTY =
            Records(
                totalTrips = 0,
                totalDistanceMeters = 0.0,
                totalMovingTimeMillis = 0L,
                longestTripByDistance = null,
                longestTripByDuration = null,
                biggestDayByDistance = null,
                longestActiveDayStreak = 0,
            )
    }
}
