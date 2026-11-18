package com.personaltrack.ui.map

import com.personaltrack.data.db.TrackPointEntity
import com.personaltrack.data.db.TripSpan
import com.personaltrack.map.RenderedLine
import com.personaltrack.map.TrackRenderer
import com.personaltrack.map.toTrackPoints
import com.personaltrack.stats.HudAggregationCalculator
import com.personaltrack.stats.TrackPresenter
import com.personaltrack.stats.TripSummary
import com.personaltrack.stats.smoothing.RobustTrackSmoother
import com.personaltrack.stats.smoothing.SmoothedTotals

/**
 * What the global map keeps of one trip whatever the camera: its HUD summary and its [LevelOfDetail.Band.COARSE] line.
 * A few hundred bytes for an hour of 1 Hz fixes.
 */
internal class TripOverview(
    val span: TripSpan,
    val summary: TripSummary,
    private val coarse: PackedLine,
) {
    val bounds: GeoBox? = coarse.bounds()

    /** The coarse line as points, built once: every trip shows it, so the map keeps it for as long as the trip shows. */
    val coarsePoints: List<TrackRenderer.TrackPoint> by lazy { coarse.toTrackPoints() }

    val bytes: Long get() = coarse.bytes + OBJECT_OVERHEAD_BYTES
}

/** The rest of one trip: its finer lines, and every drawn position for the HALO heatmap. Lives in [TripLevelsCache]. */
internal class TripDetail(
    val positions: PackedPositions,
    private val mid: PackedLine,
    private val fine: PackedLine,
) {
    fun line(band: LevelOfDetail.Band): PackedLine =
        when (band) {
            LevelOfDetail.Band.FINE -> fine
            else -> mid
        }

    val bytes: Long get() = positions.bytes + mid.bytes + fine.bytes + OBJECT_OVERHEAD_BYTES
}

/** One trip built for the global map. */
internal class TripLevels(val overview: TripOverview, val detail: TripDetail) {
    val bytes: Long get() = overview.bytes + detail.bytes

    companion object {
        /**
         * Builds one trip from its [recorded] points (sea-level altitudes, ts-ascending): smoothed once
         * ([RobustTrackSmoother]), its HUD summary from the smoothed totals whatever [smoothed] says (the recording's
         * own definition), and its lines and positions from the smoothed geometry, or the recorded one when [smoothed]
         * is off. The same computations the whole-history load ran on the concatenated trips, one trip at a time.
         */
        fun build(
            span: TripSpan,
            recorded: List<TrackPointEntity>,
            smoothed: Boolean,
        ): TripLevels {
            val track = RobustTrackSmoother.smooth(recorded)
            val summary = HudAggregationCalculator.summaryFor(recorded, SmoothedTotals.of(recorded, track))
            val drawn = if (smoothed) track.applyTo(recorded) else TrackPresenter.straight(recorded)
            val positions = PackedPositions.of(drawn)
            val bands =
                RenderedLine
                    .bands(drawn.toTrackPoints(), LevelOfDetail.TOLERANCES, LevelOfDetail.MAX_VERTICES_PER_TRIP)
                    .map(PackedLine::of)
            return TripLevels(
                TripOverview(span, summary, bands[LevelOfDetail.Band.COARSE.ordinal]),
                TripDetail(positions, bands[LevelOfDetail.Band.MID.ordinal], bands[LevelOfDetail.Band.FINE.ordinal]),
            )
        }
    }
}

private const val OBJECT_OVERHEAD_BYTES = 64L

/**
 * Least-recently-used [TripLevels], bounded by [budgetBytes] of packed geometry (about 11 bytes a stored point for a
 * smoothed trip), keyed by the trip's [TripSpan] and the smoothing toggle: a crop, split, merge, resume or re-import
 * changes the span, an unchanged trip keeps it. A reload or a zoom reuses what it holds and rebuilds the rest from the
 * database, so memory stays bounded however long the history grows, at the cost of rebuilding past the budget. A
 * single trip larger than the budget is never cached. Thread-safe: reloads run on `Dispatchers.IO` and may overlap.
 */
internal class TripLevelsCache(
    private val budgetBytes: Long = DEFAULT_BUDGET_BYTES,
) {
    data class Key(val span: TripSpan, val smoothed: Boolean)

    private class Entry(val levels: TripLevels, val bytes: Long)

    private val entries = LinkedHashMap<Key, Entry>(16, 0.75f, true)
    private var cachedBytes = 0L

    operator fun get(key: Key): TripLevels? = synchronized(entries) { entries[key]?.levels }

    fun put(
        key: Key,
        levels: TripLevels,
    ) {
        val bytes = levels.bytes
        if (bytes > budgetBytes) return
        synchronized(entries) {
            entries.keys.filter { it.span.tripId == key.span.tripId && it != key }.forEach { drop(it) }
            drop(key)
            entries[key] = Entry(levels, bytes)
            cachedBytes += bytes
            val iterator = entries.entries.iterator()
            while (cachedBytes > budgetBytes && iterator.hasNext()) {
                cachedBytes -= iterator.next().value.bytes
                iterator.remove()
            }
        }
    }

    private fun drop(key: Key) {
        entries.remove(key)?.let { cachedBytes -= it.bytes }
    }

    /** Bytes held, for tests. */
    internal fun cachedBytes(): Long = synchronized(entries) { cachedBytes }

    companion object {
        /** About 2 million smoothed points: eight times the owner's history in November 2026. */
        const val DEFAULT_BUDGET_BYTES = 24L * 1024 * 1024
    }
}
