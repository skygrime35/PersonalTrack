package com.personaltrack.stats

import com.personaltrack.core.Geo
import com.personaltrack.data.db.TrackPointEntity
import com.personaltrack.data.db.TripEntity
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.TemporalAdjusters
import java.time.temporal.WeekFields
import java.util.Locale

/**
 * Pure stats engine: no DB, no Android — [com.personaltrack.data.db.TripEntity] and
 * [com.personaltrack.data.db.TrackPointEntity] in, plain data classes out.
 */
object StatsEngine {
    /**
     * Continuous, ordered series of buckets between the first and last trip's [TripEntity.startTs],
     * bucketed at [granularity] in [zone]. Empty buckets are kept so a chart never draws a
     * misleading straight line across a gap. Returns an empty list when [trips] is empty.
     */
    fun periodSeries(
        trips: List<TripEntity>,
        granularity: Granularity,
        zone: ZoneId = ZoneId.systemDefault(),
    ): List<PeriodBucket> {
        if (trips.isEmpty()) return emptyList()

        val tripsByBucketStart = trips.groupBy { bucketStart(it.startTs, granularity, zone) }
        val firstBucket = tripsByBucketStart.keys.min()
        val lastBucket = tripsByBucketStart.keys.max()

        val buckets = mutableListOf<PeriodBucket>()
        var cursor = firstBucket
        while (!cursor.isAfter(lastBucket)) {
            val end = nextBucketStart(cursor, granularity)
            val tripsInBucket = tripsByBucketStart[cursor].orEmpty()
            buckets +=
                PeriodBucket(
                    label = label(cursor, granularity),
                    startTs = cursor.toInstant().toEpochMilli(),
                    endTs = end.toInstant().toEpochMilli(),
                    distanceMeters = tripsInBucket.sumOf { it.distanceMeters },
                    movingTimeMillis = tripsInBucket.sumOf { it.movingTimeMillis },
                    tripCount = tripsInBucket.size,
                )
            cursor = end
        }
        return buckets
    }

    private fun bucketStart(
        startTs: Long,
        granularity: Granularity,
        zone: ZoneId,
    ): ZonedDateTime {
        val zdt = Instant.ofEpochMilli(startTs).atZone(zone)
        val date = zdt.toLocalDate()
        val bucketDate =
            when (granularity) {
                Granularity.DAY -> date
                Granularity.WEEK -> date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
                Granularity.MONTH -> date.withDayOfMonth(1)
                Granularity.YEAR -> date.withDayOfYear(1)
            }
        return bucketDate.atStartOfDay(zone)
    }

    private fun nextBucketStart(
        cursor: ZonedDateTime,
        granularity: Granularity,
    ): ZonedDateTime =
        when (granularity) {
            Granularity.DAY -> cursor.plusDays(1)
            Granularity.WEEK -> cursor.plusWeeks(1)
            Granularity.MONTH -> cursor.plusMonths(1)
            Granularity.YEAR -> cursor.plusYears(1)
        }

    private fun label(
        cursor: ZonedDateTime,
        granularity: Granularity,
    ): String =
        when (granularity) {
            Granularity.DAY -> cursor.toLocalDate().toString()
            Granularity.WEEK -> {
                val weekFields = WeekFields.ISO
                val date = cursor.toLocalDate()
                val year = date.get(weekFields.weekBasedYear())
                val week = date.get(weekFields.weekOfWeekBasedYear())
                String.format(Locale.ROOT, "%d-W%02d", year, week)
            }
            Granularity.MONTH -> YearMonth.from(cursor).toString()
            Granularity.YEAR -> cursor.year.toString()
        }

    /** Headline records. Never throws: an empty [trips] list yields [Records.EMPTY]. */
    fun records(
        trips: List<TripEntity>,
        zone: ZoneId = ZoneId.systemDefault(),
    ): Records {
        if (trips.isEmpty()) return Records.EMPTY

        val byDay: Map<LocalDate, List<TripEntity>> =
            trips.groupBy { Instant.ofEpochMilli(it.startTs).atZone(zone).toLocalDate() }
        val biggestDayEntry = byDay.maxByOrNull { (_, dayTrips) -> dayTrips.sumOf { it.distanceMeters } }

        return Records(
            totalTrips = trips.size,
            totalDistanceMeters = trips.sumOf { it.distanceMeters },
            totalMovingTimeMillis = trips.sumOf { it.movingTimeMillis },
            longestTripByDistance = trips.maxByOrNull { it.distanceMeters },
            longestTripByDuration = trips.maxByOrNull { it.movingTimeMillis },
            biggestDayByDistance =
                biggestDayEntry?.let { (date, dayTrips) ->
                    DayDistance(date, dayTrips.sumOf { it.distanceMeters })
                },
            longestActiveDayStreak = longestConsecutiveStreak(byDay.keys),
        )
    }

    private fun longestConsecutiveStreak(days: Set<LocalDate>): Int {
        if (days.isEmpty()) return 0
        val sorted = days.sorted()
        var best = 1
        var current = 1
        for (i in 1 until sorted.size) {
            current = if (sorted[i] == sorted[i - 1].plusDays(1)) current + 1 else 1
            if (current > best) best = current
        }
        return best
    }

    /**
     * Distance per hour of day (0..23), attributed to the hour movement actually happened.
     * When [points] cover a trip, distance is split segment by segment (a `segment` change means
     * an auto-pause or GPS gap, so that stretch is skipped rather than teleported across hours).
     * Trips with no matching points fall back to their [TripEntity.startTs] hour in full.
     */
    fun hourlyProfile(
        trips: List<TripEntity>,
        points: List<TrackPointEntity> = emptyList(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): DoubleArray {
        val result = DoubleArray(24)
        val pointsByTrip = points.groupBy { it.tripId }
        for (trip in trips) {
            val tripPoints = pointsByTrip[trip.id]
            if (tripPoints.isNullOrEmpty()) {
                val hour = Instant.ofEpochMilli(trip.startTs).atZone(zone).hour
                result[hour] += trip.distanceMeters
                continue
            }
            val sorted = tripPoints.sortedBy { it.ts }
            for (i in 1 until sorted.size) {
                val prev = sorted[i - 1]
                val curr = sorted[i]
                if (prev.segment != curr.segment) continue
                // Plausibility-gated (see Geo.plausibleDistanceMeters's own doc): a single corrupted
                // stored point must not inject an absurd distance into one hour's bucket — same class
                // of bug as "biggest day: 1400 km", seen on real device data.
                val distance = Geo.plausibleDistanceMeters(prev.lat, prev.lon, prev.ts, curr.lat, curr.lon, curr.ts)
                val hour = Instant.ofEpochMilli(curr.ts).atZone(zone).hour
                result[hour] += distance
            }
        }
        return result
    }

    /** Distance per weekday, index 0 = Monday .. 6 = Sunday. */
    fun weekdayProfile(
        trips: List<TripEntity>,
        zone: ZoneId = ZoneId.systemDefault(),
    ): DoubleArray {
        val result = DoubleArray(7)
        for (trip in trips) {
            val dayOfWeek = Instant.ofEpochMilli(trip.startTs).atZone(zone).dayOfWeek.value
            result[dayOfWeek - 1] += trip.distanceMeters
        }
        return result
    }
}
