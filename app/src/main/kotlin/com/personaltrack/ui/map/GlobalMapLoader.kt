package com.personaltrack.ui.map

import com.personaltrack.data.db.TrackPointEntity
import com.personaltrack.data.db.TripSpan
import com.personaltrack.map.TrackRenderer
import com.personaltrack.stats.HudAggregationCalculator
import com.personaltrack.stats.TripSummary
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlin.math.ceil

/**
 * HALO/camera-bounds point cap (perf note, audit #1): additive GPU blending cost is proportional to point count; 25k
 * stays fluid on pan at high zoom.
 */
internal const val HEATMAP_POINT_THRESHOLD = 25_000

/** The global map's history for one display filter: every trip's overview, the HALO points and the HUD aggregate. */
internal class GlobalMapModel(
    val trips: List<TripOverview>,
    /** Thinned to [HEATMAP_POINT_THRESHOLD] over all trips together, trip-keyed (see GlobalMapViewModel.applySnapshot). */
    val heatmapByTrip: Map<Long, List<TrackRenderer.TrackPoint>>,
    val hudSummary: TripSummary?,
    val smoothed: Boolean,
) {
    companion object {
        val EMPTY = GlobalMapModel(emptyList(), emptyMap(), hudSummary = null, smoothed = false)
    }
}

/** The lines the map shows for a [GlobalMapModel] and a camera: one per trip, each at its [LevelOfDetail.Band]. */
internal class ShownLines(
    val model: GlobalMapModel,
    val plan: Map<Long, LevelOfDetail.Band>,
    val tracksByTrip: Map<Long, List<TrackRenderer.TrackPoint>>,
)

/**
 * Streams the global map's history one trip at a time (out-of-memory crash of 0.27.3,
 * `AGENTS/errors/recording/2026-11-12-crash-loop-while-recording-0272.md`): the whole-history load used to hold every stored point
 * of the display filter three times over as entities (about 520 bytes a point at its peak); now a single trip's points
 * are in memory at once, and what stays is [TripOverview]s, the thinned HALO points and a bounded [TripLevelsCache].
 */
internal class GlobalMapLoader(
    /** A [TripSpan]'s stored points, ts-ascending. */
    private val pointsOf: suspend (TripSpan) -> List<TrackPointEntity>,
    /** Stored points to the recorded geometry (sea-level altitudes, see [com.personaltrack.stats.TrackPresenter]). */
    private val present: (List<TrackPointEntity>) -> List<TrackPointEntity>,
    private val cache: TripLevelsCache = TripLevelsCache(),
) {
    /** The model of [spans] (one per trip, the display filter's), cancellable between two trips. */
    suspend fun load(
        spans: List<TripSpan>,
        smoothed: Boolean,
    ): GlobalMapModel {
        val stride = heatmapStride(spans.sumOf { it.count.toLong() })
        val trips = ArrayList<TripOverview>(spans.size)
        val heatmap = LinkedHashMap<Long, List<TrackRenderer.TrackPoint>>()
        for (span in spans) {
            val levels = levelsOf(span, smoothed) ?: continue
            trips += levels.overview
            heatmap[span.tripId] = levels.detail.positions.thinned(stride)
        }
        return GlobalMapModel(trips, heatmap, HudAggregationCalculator.merge(trips.map { it.summary }), smoothed)
    }

    /**
     * The lines of [model] for [viewport]: [LevelOfDetail.plan], the finer lines of the trips in view taken from the
     * cache or rebuilt. Returns [previous] itself when nothing changed, and reuses its point lists where a trip's band
     * did not change, so a camera move that changes nothing uploads nothing.
     */
    suspend fun show(
        model: GlobalMapModel,
        viewport: MapViewport?,
        previous: ShownLines?,
    ): ShownLines {
        val details = LinkedHashMap<Long, TripDetail>()
        for (trip in LevelOfDetail.inView(model.trips, viewport)) {
            levelsOf(trip.span, model.smoothed)?.let { details[trip.span.tripId] = it.detail }
        }
        val plan = LevelOfDetail.plan(model.trips, viewport, details)
        val reusable = previous?.takeIf { it.model === model }
        if (reusable != null && reusable.plan == plan) return reusable
        val tracks =
            model.trips.associate { trip ->
                val id = trip.span.tripId
                val band = plan.getValue(id)
                id to
                    when {
                        band == LevelOfDetail.Band.COARSE -> trip.coarsePoints
                        reusable?.plan?.get(id) == band -> reusable.tracksByTrip.getValue(id)
                        else -> details.getValue(id).line(band).toTrackPoints()
                    }
            }
        return ShownLines(model, plan, tracks)
    }

    /** One trip, cached or rebuilt from the database; null when it has no point left. */
    private suspend fun levelsOf(
        span: TripSpan,
        smoothed: Boolean,
    ): TripLevels? {
        currentCoroutineContext().ensureActive()
        val key = TripLevelsCache.Key(span, smoothed)
        cache[key]?.let { return it }
        val points = pointsOf(span)
        if (points.isEmpty()) return null
        return TripLevels.build(span, present(points), smoothed).also { cache.put(key, it) }
    }

    companion object {
        /** The HALO stride over [total] points: 1 (every point) up to [HEATMAP_POINT_THRESHOLD], then at least 2. */
        fun heatmapStride(total: Long): Int =
            if (total <= HEATMAP_POINT_THRESHOLD) 1 else ceil(total.toDouble() / HEATMAP_POINT_THRESHOLD).toInt().coerceAtLeast(2)
    }
}
