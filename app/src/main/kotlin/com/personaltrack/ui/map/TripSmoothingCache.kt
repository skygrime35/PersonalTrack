package com.personaltrack.ui.map

import com.personaltrack.data.db.TrackPointEntity
import com.personaltrack.stats.smoothing.RobustTrackSmoother
import com.personaltrack.stats.smoothing.SmoothedTotals
import com.personaltrack.stats.smoothing.SmoothedTrack
import com.personaltrack.stats.smoothing.TripTotals

/**
 * Memoizes [RobustTrackSmoother] per trip for the global map, so a historical reload (a filter
 * change, a trip completing, the smoothing toggle) only re-smooths the trips whose stored points
 * changed instead of the whole history. The cached unit is the smoothing itself ([SmoothedTrack],
 * the expensive O(n) part), not the presented entities: applying it to the points is a cheap array
 * read, so the same entry serves both values of the "Smoothed tracks" toggle (the totals are the
 * smoothed ones whatever the toggle says) and a flip never re-smooths nor shows stale geometry.
 *
 * An entry is valid for a trip's exact (id, point count, first ts, last ts): a crop, split, merge,
 * resume or GPX re-import changes at least one of them, an unchanged trip changes none. Memory is
 * bounded to [maxPoints] cached points (about 50 bytes each), least recently used trips evicted
 * first; a single trip larger than the budget is simply recomputed on each reload.
 *
 * Thread-safe: reloads run on `Dispatchers.IO` under `mapLatest` and may briefly overlap.
 */
class TripSmoothingCache(
    private val maxPoints: Int = DEFAULT_MAX_POINTS,
    private val smooth: (List<TrackPointEntity>) -> SmoothedTrack = RobustTrackSmoother::smooth,
) {
    private data class Key(val tripId: Long, val count: Int, val firstTs: Long, val lastTs: Long)

    private class Entry(val track: SmoothedTrack) {
        var totals: TripTotals? = null
    }

    private val entries = LinkedHashMap<Key, Entry>(16, 0.75f, true)
    private var cachedPoints = 0

    /** [points] (several trips, input order kept) viewed through this cache; smooths lazily per trip. */
    fun tripwise(points: List<TrackPointEntity>): Tripwise = Tripwise(points)

    inner class Tripwise internal constructor(private val points: List<TrackPointEntity>) {
        private val pointsByTrip: Map<Long, List<TrackPointEntity>> = points.groupBy { it.tripId }
        private val entryByTrip: Map<Long, Entry> = pointsByTrip.mapValues { (_, tripPoints) -> entryFor(tripPoints) }

        /** [points] in their input order, each with its trip's smoothed geometry. */
        fun smoothedPoints(): List<TrackPointEntity> {
            val byTrip = pointsByTrip.mapValues { (id, tripPoints) -> entryByTrip.getValue(id).track.applyTo(tripPoints).iterator() }
            return points.map { byTrip.getValue(it.tripId).next() }
        }

        /** Smoothed totals of [tripId]'s points in this view. */
        fun totals(tripId: Long): TripTotals {
            val tripPoints = pointsByTrip[tripId] ?: return TripTotals.ZERO
            val entry = entryByTrip.getValue(tripId)
            return entry.totals ?: SmoothedTotals.of(tripPoints, entry.track).also { entry.totals = it }
        }
    }

    private fun entryFor(tripPoints: List<TrackPointEntity>): Entry {
        val key = Key(tripPoints.first().tripId, tripPoints.size, tripPoints.first().ts, tripPoints.last().ts)
        synchronized(entries) { entries[key] }?.let { return it }
        val entry = Entry(smooth(tripPoints))
        synchronized(entries) {
            if (tripPoints.size <= maxPoints) {
                entries.keys.filter { it.tripId == key.tripId }.forEach { dropLocked(it) }
                entries[key] = entry
                cachedPoints += tripPoints.size
                val iterator = entries.entries.iterator()
                while (cachedPoints > maxPoints && iterator.hasNext()) {
                    val eldest = iterator.next()
                    cachedPoints -= eldest.key.count
                    iterator.remove()
                }
            }
        }
        return entry
    }

    private fun dropLocked(key: Key) {
        if (entries.remove(key) != null) cachedPoints -= key.count
    }

    /** Number of cached points, for tests. */
    internal fun cachedPointCount(): Int = synchronized(entries) { cachedPoints }

    companion object {
        /** About 20 MB of smoothed arrays; the owner's whole history is a fraction of this. */
        const val DEFAULT_MAX_POINTS = 400_000
    }
}
