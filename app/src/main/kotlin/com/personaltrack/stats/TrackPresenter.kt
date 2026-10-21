package com.personaltrack.stats

import com.personaltrack.data.db.TrackPointEntity
import com.personaltrack.stats.elevation.Geoid
import com.personaltrack.stats.smoothing.RobustTrackSmoother
import com.personaltrack.stats.smoothing.TripwiseSmoothing

/**
 * The single choke point every read of a stored track goes through before it is drawn, summarized
 * or exported. Raw fixes stay authoritative in Room: nothing here writes, and every correction is
 * re-derived on each read, so improving [RobustTrackSmoother] improves trips recorded years ago.
 *
 * Two independent transformations, composed in a fixed order:
 * - [mslCorrected]: `altitude` converted from the WGS84 ellipsoid height the GNSS chipset reported to
 *   a height above mean sea level, geometry untouched. That conversion is a systematic bias fix
 *   (about -45 m over France), not a display preference: it applies whatever the smoothing toggle
 *   says, and it is all that summaries (altitude range, ascent/descent) and the GPX export ever see.
 *   Summaries keep the recorded geometry so a display preference never moves a distance or a speed.
 * - [RobustTrackSmoother] on top, only for what a map *draws* when the "Smoothed tracks" toggle is
 *   on. It touches `lat`/`lon` only, so a drawn point carries exactly the altitude of its recorded
 *   twin and the altitude colour scale of a smoothed line matches the summary next to it. Toggle off,
 *   the map draws the stored fixes themselves: since 0.21 that is every fix the provider delivered,
 *   noise included — the honest raw view, drawn with strictly straight lines between the fixes
 *   ([straight]).
 *
 * The geoid is sampled at the recorded position, before smoothing: the undulation moves by well
 * under a millimetre over the few metres smoothing shifts a point, so the order does not show, and
 * doing it first is what makes the altitude identical in both toggle modes.
 *
 * Pure and O(n): no Android, no database, no coroutines. Callers run it off the main thread
 * ([kotlinx.coroutines.Dispatchers.Default]); the trip being recorded goes through
 * [LiveTrackPresenter] instead, which does the same work incrementally.
 *
 * Read side only, and a display preference only: the distance and moving time that
 * [com.personaltrack.data.trips.TripMetrics], [com.personaltrack.recording.TripFinalizer] and the
 * recorder store are always those of the smoothed geometry
 * ([com.personaltrack.stats.smoothing.SmoothedTotals]), whatever the toggle says.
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

    /** Resolves the geoid now (the 2 MB parse, off the main thread), so the first correction does not
     *  pay it. True when a grid is available. */
    fun warmUp(): Boolean = geoid != null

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
     * One trip's points as a map draws them: [mslCorrected], then [RobustTrackSmoother] when [smoothed].
     * Same size, same order, same `id`/`ts`/`tripId`/`segment`. Expects **one trip's** points,
     * ts-ascending, as every `TripDao` query returns them; use [presentByTrip] for a list mixing trips.
     */
    fun present(
        points: List<TrackPointEntity>,
        smoothed: Boolean,
    ): List<TrackPointEntity> {
        val recorded = mslCorrected(points)
        return if (smoothed) RobustTrackSmoother.smooth(recorded).applyTo(recorded) else straight(recorded)
    }

    /** [present] over a list mixing several trips (global map, merge preview), each trip smoothed on
     *  its own and input order preserved — see [TripwiseSmoothing]. */
    fun presentByTrip(
        points: List<TrackPointEntity>,
        smoothed: Boolean,
    ): List<TrackPointEntity> {
        val recorded = mslCorrected(points)
        return if (smoothed) TripwiseSmoothing(recorded).smoothedPoints() else straight(recorded)
    }

    companion object {
        /**
         * [points] as the raw view draws them: `bearingDeg` dropped, every other field untouched (a
         * point without a bearing comes back as the same instance, a list without any as the same list). The map curves a pair whose two
         * ends carry a heading (`map/TrackCurves`); the smoothed view's heading is the smoother's
         * velocity, but a stored bearing is the provider's own Doppler reading, which the smoother
         * may have judged broken ([com.personaltrack.stats.smoothing.BearingConsistency]). The raw
         * view draws the stored fixes and nothing else: strictly straight lines between them. Owner
         * decision (2026-10-12).
         */
        fun straight(points: List<TrackPointEntity>): List<TrackPointEntity> =
            if (points.none { it.bearingDeg != null }) points else points.map(::withoutBearing)

        private fun withoutBearing(point: TrackPointEntity): TrackPointEntity =
            if (point.bearingDeg == null) point else point.copy(bearingDeg = null)
    }
}
