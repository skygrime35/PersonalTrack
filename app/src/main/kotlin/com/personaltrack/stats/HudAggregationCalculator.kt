package com.personaltrack.stats

import com.personaltrack.data.db.TrackPointEntity
import com.personaltrack.data.db.TripEntity
import com.personaltrack.data.trips.TripMetrics
import com.personaltrack.stats.smoothing.SmoothedTotals
import com.personaltrack.stats.smoothing.TripTotals

/**
 * Aggregates [TripSummary]-shaped totals across every trip currently shown by
 * [com.personaltrack.ui.map.GlobalMapViewModel]'s display filter, so `GlobalMapScreen`'s
 * [com.personaltrack.ui.common.StatsHud] can show the owner's chosen [HudMetric]s summed/combined
 * over the filter instead of one single trip. Reuses the exact per-trip computation the rest of the
 * app already trusts — [SmoothedTotals] for the distance/moving time (the definition
 * [TripMetrics.recompute] and the recorder store), [TripSummaryCalculator.compute] for
 * ascent/descent/altitude/top-speed — rather than re-deriving GPS-noise handling a third time.
 *
 * [aggregate] groups [points] **by trip** before summing (see [summaryFor]): a
 * [com.personaltrack.ui.map.PeriodFilter] only ever selects the fixes actually inside its time
 * window (`TripDao.getTripSpansBetween`), which can be a strict subset of a trip's own points — the
 * same "a multi-day trip must not dump its whole distance onto a single bucket" problem
 * [StatsEngine.pointAttributions] already solves for the Stats charts. Concatenating every trip's
 * fixes into one flat, cross-trip-ordered list before computing ascent/descent would invent a fake
 * elevation jump at every trip boundary (last altitude of trip A vs. first of trip B) — grouping by
 * trip first, exactly as [StatsEngine.pointAttributions] does, avoids that.
 */
object HudAggregationCalculator {
    /**
     * One [TripSummary] per distinct [TrackPointEntity.tripId] in [points], reduced via [merge].
     * Null when [points] is empty (nothing to show — caller hides the HUD, same convention
     * [com.personaltrack.ui.common.StatsHud] already applies to an empty metric selection).
     */
    fun aggregate(
        points: List<TrackPointEntity>,
        /** One trip's points to its totals. A caller that already smoothed each trip (the global map,
         *  which draws them smoothed) passes its own results instead of paying a second smoothing. */
        totalsOf: (List<TrackPointEntity>) -> TripTotals = SmoothedTotals::of,
    ): TripSummary? = merge(points.groupBy { it.tripId }.values.map { summaryFor(it, totalsOf(it)) })

    /**
     * Reduces [summaries] (one per completed trip, plus optionally the live active trip's own
     * [TripSummary]) into one: distance/elapsed/moving-time/ascent/descent/point-count are summed,
     * top speed is the max across trips, min/max altitude are the overall min/max (skipping trips
     * with no altitude data), and average speed is **recomputed** from the summed distance/moving
     * time — never averaged-of-averages, so a long slow trip and a short fast one combine correctly.
     * Null when [summaries] is empty.
     */
    fun merge(summaries: List<TripSummary>): TripSummary? {
        if (summaries.isEmpty()) return null
        val totalDistanceMeters = summaries.sumOf { it.distanceMeters }
        val totalMovingMillis = summaries.sumOf { it.movingMillis }
        return TripSummary(
            distanceMeters = totalDistanceMeters,
            elapsedMillis = summaries.sumOf { it.elapsedMillis },
            movingMillis = totalMovingMillis,
            avgSpeedMps = if (totalMovingMillis <= 0) 0.0 else totalDistanceMeters / (totalMovingMillis / 1000.0),
            topSpeedMps = summaries.maxOf { it.topSpeedMps },
            altMinMeters = summaries.mapNotNull { it.altMinMeters }.minOrNull(),
            altMaxMeters = summaries.mapNotNull { it.altMaxMeters }.maxOrNull(),
            ascentMeters = summaries.sumOf { it.ascentMeters },
            descentMeters = summaries.sumOf { it.descentMeters },
            pointCount = summaries.sumOf { it.pointCount },
        )
    }

    /**
     * One trip's [TripSummary] from its own [points] alone (already ts-ordered — every `TripDao`
     * point query is `ORDER BY ts ASC`, and [Map.groupBy] preserves encounter order within each
     * group) and their [totals]. Elapsed is the fixes' own ts span (last − first, not
     * [TripEntity.startTs]/`endTs`), so a period-filtered *partial* trip is timed by the window
     * actually shown, consistent with its partial distance/moving time. Public for the global map, which builds
     * its trips one at a time and [merge]s their summaries.
     */
    fun summaryFor(
        points: List<TrackPointEntity>,
        totals: TripTotals,
    ): TripSummary =
        TripSummaryCalculator.compute(
            points,
            totals.distanceMeters,
            points.last().ts - points.first().ts,
            totals.movingTimeMillis,
        )
}
