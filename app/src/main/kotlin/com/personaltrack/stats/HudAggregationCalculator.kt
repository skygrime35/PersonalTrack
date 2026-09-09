package com.personaltrack.stats

import com.personaltrack.data.db.TrackPointEntity
import com.personaltrack.data.db.TripEntity
import com.personaltrack.data.trips.TripMetrics

/**
 * Aggregates [TripSummary]-shaped totals across every trip currently shown by
 * [com.personaltrack.ui.map.GlobalMapViewModel]'s display filter, so `GlobalMapScreen`'s
 * [com.personaltrack.ui.common.StatsHud] can show the owner's chosen [HudMetric]s summed/combined
 * over the filter instead of one single trip. Reuses the exact per-trip computation the rest of the
 * app already trusts — [TripMetrics.recompute] over the raw fixes for the plausibility-gated
 * distance/moving-time sum, [TripSummaryCalculator.compute] for ascent/descent/altitude/top-speed —
 * rather than re-deriving GPS-noise handling a third time.
 *
 * [aggregate] groups [points] **by trip** before summing (see [summaryFor]): a
 * [com.personaltrack.ui.map.PeriodFilter] only ever selects the fixes actually inside its time
 * window (`TripDao.getPointsBetween`), which can be a strict subset of a trip's own points — the
 * same "a multi-day trip must not dump its whole distance onto a single bucket" problem
 * [StatsEngine.pointAttributions] already solves for the Stats charts. Concatenating every trip's
 * fixes into one flat, cross-trip-ordered list before computing ascent/descent would invent a fake
 * elevation jump at every trip boundary (last altitude of trip A vs. first of trip B) — grouping by
 * trip first, exactly as [StatsEngine.pointAttributions] does, avoids that.
 */
object HudAggregationCalculator {
    /** For a caller with no presentation to hand: every altitude is taken for a bare GNSS fix. */
    fun aggregate(points: List<TrackPointEntity>): TripSummary? = aggregate(points, PresentedTrack.raw(points))

    /**
     * One [TripSummary] per distinct [TrackPointEntity.tripId] in [rawPoints], reduced via [merge].
     * Null when [rawPoints] is empty (nothing to show — caller hides the HUD, same convention
     * [com.personaltrack.ui.common.StatsHud] already applies to an empty metric selection).
     *
     * Both lists describe the same fixes in the same order ([presented] is [rawPoints] run through
     * [com.personaltrack.stats.TrackPresenter], which preserves size and index), and each side is
     * used for what it is entitled to decide: distance and moving time from [rawPoints], altitude
     * figures from [presented] — see [summaryFor].
     */
    fun aggregate(
        rawPoints: List<TrackPointEntity>,
        presented: PresentedTrack,
    ): TripSummary? {
        require(rawPoints.size == presented.points.size) {
            "raw (${rawPoints.size}) and presented (${presented.points.size}) point counts must match"
        }
        val indicesByTrip = LinkedHashMap<Long, MutableList<Int>>()
        rawPoints.forEachIndexed { index, point -> indicesByTrip.getOrPut(point.tripId) { ArrayList() }.add(index) }
        return merge(indicesByTrip.values.map { indices -> summaryFor(indices, rawPoints, presented) })
    }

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
     * One trip's [TripSummary] from the fixes at [indices] (already ts-ordered — every `TripDao`
     * point query is `ORDER BY ts ASC`, and the index grouping above preserves encounter order).
     *
     * [TripMetrics.recompute] runs on the **raw** fixes: this HUD's distance and moving time have to
     * stay the same numbers the History list shows for those trips, so the smoothing toggle must not
     * move them — it presents what is displayed, it never rewrites what the recording measured. It
     * supplies the plausibility-gated distance/moving-time sum and the fixes' own ts span (elapsed =
     * last − first, not [TripEntity.startTs]/`endTs`, so a period-filtered *partial* trip is timed by
     * the window actually shown, consistent with its partial distance/moving-time); the placeholder
     * [TripEntity] it takes is scaffolding only, every field but [TripEntity.startTs] is overwritten
     * by the recompute. The altitude figures come from the presented slice instead.
     */
    private fun summaryFor(
        indices: List<Int>,
        rawPoints: List<TrackPointEntity>,
        presented: PresentedTrack,
    ): TripSummary {
        val raw = indices.map { rawPoints[it] }
        val recomputed = TripMetrics.recompute(TripEntity(startTs = raw.first().ts), raw)
        val elapsedMillis = (recomputed.endTs ?: recomputed.startTs) - recomputed.startTs
        return TripSummaryCalculator.compute(
            raw,
            PresentedTrack(indices.map { presented.points[it] }, indices.map { presented.sources[it] }),
            recomputed.distanceMeters,
            elapsedMillis,
            recomputed.movingTimeMillis,
        )
    }
}
