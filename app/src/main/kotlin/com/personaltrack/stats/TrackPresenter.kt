package com.personaltrack.stats

import com.personaltrack.data.db.TrackPointEntity
import com.personaltrack.stats.elevation.Geoid

/**
 * The single choke point every read of a stored track goes through before it is drawn, summarized
 * or exported. Raw fixes stay authoritative in Room: nothing here writes, and every correction is
 * re-derived on each read, so improving [TrackSmoother] improves trips that were recorded years ago.
 *
 * Two independent transformations, composed in a fixed order:
 * - [mslCorrected]: `altitude` converted from the WGS84 ellipsoid height the GNSS chipset reported to
 *   a height above mean sea level, geometry untouched. That conversion is a systematic bias fix
 *   (about -45 m over France), not a display preference: it applies whatever the smoothing toggle
 *   says, and it is all that summaries (altitude range, ascent/descent) and the GPX export ever see.
 *   Summaries keep the recorded geometry so a display preference never moves a distance or a speed.
 * - [TrackSmoother] on top, only for what a map *draws* when the "Smoothed tracks" toggle is on. It
 *   touches `lat`/`lon` only, so a drawn point carries exactly the altitude of its recorded twin and
 *   the altitude colour scale of a smoothed line matches the summary next to it.
 *
 * The geoid is sampled at the recorded position, before smoothing: the undulation moves by well
 * under a millimetre over the few metres smoothing shifts a point, so the order does not show, and
 * doing it first is what makes the altitude identical in both toggle modes.
 *
 * Pure and O(n): no Android, no database, no coroutines. Callers run it off the main thread
 * ([kotlinx.coroutines.Dispatchers.Default]); the trip being recorded goes through
 * [LiveTrackPresenter] instead, which does the same work incrementally.
 *
 * Read side only. [com.personaltrack.data.trips.TripMetrics], [com.personaltrack.data.trips.TripOperations]
 * and the whole `recording/` package deliberately keep working on raw points: they write stored
 * metrics, and a display preference must never change what is persisted.
 */
class TrackPresenter(
    /**
     * Resolved on the first correction, not at construction: the production grid is a 2 MB parse
     * that must happen on whichever background thread first presents a track, never on the main
     * thread building a ViewModel. Null when the bundled grid is unreadable: altitudes then stay
     * ellipsoid heights.
     */
    geoidSource: () -> Geoid?,
) {
    /** For an already-parsed grid (tests), or none at all. */
    constructor(geoid: Geoid? = null) : this({ geoid })

    private val geoid: Geoid? by lazy(geoidSource)

    /**
     * [points] with every known altitude converted from ellipsoid height to MSL, everything else
     * untouched. Pointwise, so any list works, including one mixing several trips. Without a geoid
     * the very same list comes back.
     */
    fun mslCorrected(points: List<TrackPointEntity>): List<TrackPointEntity> {
        val geoid = geoid ?: return points
        return points.map { point ->
            val ellipsoidMeters = point.altitude ?: return@map point
            point.copy(altitude = geoid.mslFromEllipsoid(ellipsoidMeters, point.lat, point.lon))
        }
    }

    /**
     * One trip's points as a map draws them: [mslCorrected], then [TrackSmoother] when [smoothed].
     * Same size, same order, same `id`/`ts`/`tripId`/`segment`. Expects **one trip's** points,
     * ts-ascending, as every `TripDao` query returns them; use [presentByTrip] for a list mixing trips.
     */
    fun present(
        points: List<TrackPointEntity>,
        smoothed: Boolean,
    ): List<TrackPointEntity> {
        val recorded = mslCorrected(points)
        return if (smoothed) TrackSmoother.smooth(recorded) else recorded
    }

    /** [present] over a list mixing several trips (global map, merge preview), each trip smoothed on
     *  its own and input order preserved — see [TrackSmoother.smoothByTrip]. */
    fun presentByTrip(
        points: List<TrackPointEntity>,
        smoothed: Boolean,
    ): List<TrackPointEntity> {
        val recorded = mslCorrected(points)
        return if (smoothed) TrackSmoother.smoothByTrip(recorded) else recorded
    }
}
