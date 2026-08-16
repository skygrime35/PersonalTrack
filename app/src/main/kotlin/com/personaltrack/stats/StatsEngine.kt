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
    /** Same "gap too long to count as moving" bound as
     *  [com.personaltrack.data.trips.TripMetrics]'s own (private, so duplicated here as a value, not
     *  as logic) `MAX_MOVING_GAP_MILLIS` — see [pointAttributions]'s doc for why. */
    private const val MAX_MOVING_GAP_MILLIS = 60_000L

    /**
     * Continuous, ordered series of buckets between the first and last [TripEntity.startTs] /
     * point-pair attribution (see [pointAttributions]), bucketed at [granularity] in [zone]. Empty
     * buckets are kept so a chart never draws a misleading straight line across a gap. Returns an
     * empty list when [trips] is empty.
     *
     * [PeriodBucket.distanceMeters]/[PeriodBucket.movingTimeMillis] come from [points] via
     * [pointAttributions] — split per day/bucket instead of dumped whole onto the bucket of
     * [TripEntity.startTs], so a multi-day trip's distance lands on the days it was actually covered.
     * [PeriodBucket.tripCount] stays trip-level on purpose: one trip is one event, counted once, on
     * the bucket of its own [TripEntity.startTs] — never split across the buckets its points fall
     * into.
     */
    fun periodSeries(
        trips: List<TripEntity>,
        points: List<TrackPointEntity> = emptyList(),
        granularity: Granularity,
        zone: ZoneId = ZoneId.systemDefault(),
    ): List<PeriodBucket> {
        if (trips.isEmpty()) return emptyList()

        val tripCountByBucket = trips.groupingBy { bucketStart(it.startTs, granularity, zone) }.eachCount()
        val distanceByBucket = mutableMapOf<ZonedDateTime, Double>()
        val movingTimeByBucket = mutableMapOf<ZonedDateTime, Long>()
        for (attribution in pointAttributions(trips, points)) {
            val bucket = bucketStart(attribution.attributionTs, granularity, zone)
            distanceByBucket[bucket] = (distanceByBucket[bucket] ?: 0.0) + attribution.distanceMeters
            movingTimeByBucket[bucket] = (movingTimeByBucket[bucket] ?: 0L) + attribution.movingTimeMillis
        }

        val allBuckets = tripCountByBucket.keys + distanceByBucket.keys
        val firstBucket = allBuckets.min()
        val lastBucket = allBuckets.max()

        val buckets = mutableListOf<PeriodBucket>()
        var cursor = firstBucket
        while (!cursor.isAfter(lastBucket)) {
            val end = nextBucketStart(cursor, granularity)
            buckets +=
                PeriodBucket(
                    label = label(cursor, granularity),
                    startTs = cursor.toInstant().toEpochMilli(),
                    endTs = end.toInstant().toEpochMilli(),
                    distanceMeters = distanceByBucket[cursor] ?: 0.0,
                    movingTimeMillis = movingTimeByBucket[cursor] ?: 0L,
                    tripCount = tripCountByBucket[cursor] ?: 0,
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

    /**
     * Headline records. Never throws: an empty [trips] list yields [Records.EMPTY].
     *
     * [Records.totalTrips]/[Records.totalDistanceMeters]/[Records.totalMovingTimeMillis] and the
     * per-trip [Records.longestTripByDistance]/[Records.longestTripByDuration] stay trip-level
     * (summed/picked from [TripEntity] fields directly — same totals [com.personaltrack.ui.history]
     * shows). [Records.biggestDayByDistance] and [Records.longestActiveDayStreak] instead come from
     * [points] via [pointAttributions], split per day rather than dumped whole onto
     * [TripEntity.startTs]'s day — see that function's doc. A day counts as "active" for the streak
     * only once actual distance landed on it (`> 0.0`), not merely because a trip started there.
     */
    fun records(
        trips: List<TripEntity>,
        points: List<TrackPointEntity> = emptyList(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): Records {
        if (trips.isEmpty()) return Records.EMPTY

        val distanceByDay: Map<LocalDate, Double> =
            pointAttributions(trips, points)
                .groupBy { Instant.ofEpochMilli(it.attributionTs).atZone(zone).toLocalDate() }
                .mapValues { (_, dayAttributions) -> dayAttributions.sumOf { it.distanceMeters } }
        val biggestDayEntry = distanceByDay.maxByOrNull { (_, distance) -> distance }
        val activeDays = distanceByDay.filterValues { it > 0.0 }.keys

        return Records(
            totalTrips = trips.size,
            totalDistanceMeters = trips.sumOf { it.distanceMeters },
            totalMovingTimeMillis = trips.sumOf { it.movingTimeMillis },
            longestTripByDistance = trips.maxByOrNull { it.distanceMeters },
            longestTripByDuration = trips.maxByOrNull { it.movingTimeMillis },
            biggestDayByDistance = biggestDayEntry?.let { (date, distance) -> DayDistance(date, distance) },
            longestActiveDayStreak = longestConsecutiveStreak(activeDays),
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

    /**
     * Distance per weekday, index 0 = Monday .. 6 = Sunday. Built from [points] via
     * [pointAttributions] — same per-day split as [records]/[periodSeries] — so a multi-day trip's
     * distance lands on the weekday it was actually covered, not on [TripEntity.startTs]'s weekday
     * alone.
     */
    fun weekdayProfile(
        trips: List<TripEntity>,
        points: List<TrackPointEntity> = emptyList(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): DoubleArray {
        val result = DoubleArray(7)
        for (attribution in pointAttributions(trips, points)) {
            val dayOfWeek = Instant.ofEpochMilli(attribution.attributionTs).atZone(zone).dayOfWeek.value
            result[dayOfWeek - 1] += attribution.distanceMeters
        }
        return result
    }

    /**
     * One entry per unit of distance/moving-time attributable to a point in time — the shared basis
     * behind [periodSeries]'s distance/moving-time columns, [records]'s
     * [Records.biggestDayByDistance]/[Records.longestActiveDayStreak], and [weekdayProfile]. Built
     * from [points] the same way [hourlyProfile] already does: grouped by trip, split into
     * contiguous same-[TrackPointEntity.segment] runs, one entry per consecutive intra-segment pair —
     * so a trip resumed across multiple days no longer dumps its ENTIRE distance onto the single
     * day/bucket of [TripEntity.startTs] (real report: a multi-day trip's whole distance landed on
     * day one).
     *
     * **Attribution convention**: a pair's distance/time is attributed to the timestamp of the
     * SECOND point of the pair ([TrackPointEntity.ts] of `curr`, not `prev`) — mirrors
     * [hourlyProfile]'s existing choice.
     *
     * **Distance**: [Geo.plausibleDistanceMeters], same GPS-plausibility gate [hourlyProfile] and
     * [com.personaltrack.data.trips.TripMetrics.recomputeTripMetrics] already use.
     *
     * **Moving time**: the pair's raw Δt, counted only when within [MAX_MOVING_GAP_MILLIS] — same
     * bound/reasoning as [com.personaltrack.data.trips.TripMetrics]'s own moving-time recompute
     * (private to that file, hence the duplicated constant here, not duplicated logic): a gap that
     * size is an auto-pause/GPS hole, not time spent moving. A gap beyond the bound still contributes
     * its (plausible) distance — same asymmetry [TripMetrics] applies — just no moving time.
     *
     * Trip *count* is deliberately not produced here: a trip is one event, always attributed whole to
     * the bucket of its own [TripEntity.startTs] — see [periodSeries]'s direct use of `trips` for that.
     *
     * **Fallback**: a trip with no points in [points] at all (empty or absent for that id —
     * theoretical: a completed trip always has stored points, but keeps every caller total-safe)
     * keeps the OLD whole-trip attribution: full [TripEntity.distanceMeters]/
     * [TripEntity.movingTimeMillis] on [TripEntity.startTs].
     */
    private data class PointAttribution(val attributionTs: Long, val distanceMeters: Double, val movingTimeMillis: Long)

    private fun pointAttributions(
        trips: List<TripEntity>,
        points: List<TrackPointEntity>,
    ): List<PointAttribution> {
        val pointsByTrip = points.groupBy { it.tripId }
        val result = mutableListOf<PointAttribution>()
        for (trip in trips) {
            val tripPoints = pointsByTrip[trip.id]
            if (tripPoints.isNullOrEmpty()) {
                result += PointAttribution(trip.startTs, trip.distanceMeters, trip.movingTimeMillis)
                continue
            }
            val sorted = tripPoints.sortedBy { it.ts }
            for (i in 1 until sorted.size) {
                val prev = sorted[i - 1]
                val curr = sorted[i]
                if (prev.segment != curr.segment) continue
                val distance = Geo.plausibleDistanceMeters(prev.lat, prev.lon, prev.ts, curr.lat, curr.lon, curr.ts)
                val deltaMillis = curr.ts - prev.ts
                val movingTime = if (deltaMillis in 0..MAX_MOVING_GAP_MILLIS) deltaMillis else 0L
                result += PointAttribution(curr.ts, distance, movingTime)
            }
        }
        return result
    }
}
