package com.personaltrack.stats

import com.personaltrack.data.db.TrackPointEntity
import com.personaltrack.stats.elevation.DemSampler
import com.personaltrack.stats.elevation.ElevationPipeline
import com.personaltrack.stats.elevation.ElevationSample
import com.personaltrack.stats.elevation.ElevationSource
import com.personaltrack.stats.elevation.Geoid

/**
 * A presented track: the points as they should be displayed, and where each of their altitudes came
 * from, index by index.
 *
 * The two travel together because a corrected altitude is only as meaningful as its provenance:
 * [com.personaltrack.stats.elevation.AscentDescent] picks a 2 m hysteresis for a DEM or barometric
 * value and an 8 m one for a GNSS fix, so handing a summary the altitudes without the sources
 * silently under-reports the ascent of every smoothed track by applying the GPS noise floor to data
 * that no longer has it.
 */
data class PresentedTrack(
    val points: List<TrackPointEntity>,
    val sources: List<ElevationSource>,
) {
    init {
        require(points.size == sources.size) { "points (${points.size}) and sources (${sources.size}) must be parallel" }
    }

    companion object {
        /** [points] standing in for their own presentation: every altitude is the stored GNSS one. */
        fun raw(points: List<TrackPointEntity>): PresentedTrack = PresentedTrack(points, List(points.size) { ElevationSource.GPS_MSL })
    }
}

/**
 * The single choke point every read of a stored track goes through before it is drawn, summarized
 * or exported. Raw fixes stay authoritative in Room: nothing here writes, and every correction is
 * re-derived on each read, so improving [TrackSmoother] or [ElevationPipeline] improves trips that
 * were recorded years ago.
 *
 * **Why one class rather than a call to each engine at every call site.** Six read-side consumers
 * (trip detail, merge preview, GPX export, the global map, the record screen, the Stats session
 * card) need exactly the same transformation, and getting it subtly different in one of them is how
 * two screens end up disagreeing about the same trip's altitude. The toggle's two modes are also not
 * "engine on / engine off": the geoid correction belongs to *both*, and only a shared implementation
 * makes that hard to get wrong.
 *
 * **The two modes.**
 * - `smoothed = false`: raw `lat`/`lon`, and `altitude` converted from the WGS84 ellipsoid height
 *   the GNSS chipset reported to a height above mean sea level. That conversion is a systematic
 *   bias fix (about +45 m over France), not a smoothing choice — a raw track whose altitudes read
 *   45 m too high is simply wrong — so it applies in both modes and the toggle never restores it.
 * - `smoothed = true`: `lat`/`lon` through [TrackSmoother] (Kalman + RTS), and `altitude` through
 *   the full [ElevationPipeline] — geoid, DEM where one is downloaded and credible, barometer where
 *   pressure was recorded.
 *
 * The DEM is sampled at the *smoothed* position, which is the better estimate of where the user
 * actually was; sampling terrain at a jittery fix is how a track picks up elevation noise the DEM
 * exists to remove.
 *
 * Pure and O(n): no Android, no database, no coroutines. Callers are expected to run it off the
 * main thread ([kotlinx.coroutines.Dispatchers.Default]) — the global map hands it tens of
 * thousands of points.
 *
 * Read side only. [com.personaltrack.data.trips.TripMetrics], [com.personaltrack.data.trips.TripOperations]
 * and the whole `recording/` package deliberately keep working on raw points: they write stored
 * metrics, and a display preference must never change what is persisted.
 */
class TrackPresenter(
    private val geoid: Geoid? = null,
    dem: DemSampler? = null,
) {
    private val pipeline = ElevationPipeline(geoid, dem)

    /**
     * [points] as they should be displayed, with the provenance of each altitude: same size, same
     * order, same `id`/`ts`/`tripId`/`segment` and same every other field — only `lat`/`lon` (when
     * [smoothed]) and `altitude` are replaced.
     *
     * Expects **one trip's** points, ts-ascending, as every `TripDao` query returns them: both
     * engines model a continuous track (the smoother's constant-velocity link, the pipeline's
     * barometric level), and running them across a trip boundary would let one trip's last fix pull
     * the next trip's first. Use [presentByTrip] for a list that mixes trips.
     */
    fun present(
        points: List<TrackPointEntity>,
        smoothed: Boolean,
    ): PresentedTrack {
        if (points.isEmpty()) return PresentedTrack(points, emptyList())
        return if (smoothed) smoothedPresentation(points) else geoidOnlyPresentation(points)
    }

    /**
     * [present] applied per trip over a list that mixes several of them (the global map's whole-history
     * reads, the merge preview), input order preserved so the caller's own grouping and downsampling
     * see exactly the list they used to see.
     */
    fun presentByTrip(
        points: List<TrackPointEntity>,
        smoothed: Boolean,
    ): PresentedTrack {
        if (points.isEmpty()) return PresentedTrack(points, emptyList())
        val indicesByTrip = LinkedHashMap<Long, MutableList<Int>>()
        points.forEachIndexed { index, point -> indicesByTrip.getOrPut(point.tripId) { ArrayList() }.add(index) }
        if (indicesByTrip.size == 1) return present(points, smoothed)
        val resultPoints = ArrayList(points)
        val resultSources = MutableList(points.size) { ElevationSource.NONE }
        for (indices in indicesByTrip.values) {
            val presented = present(indices.map { points[it] }, smoothed)
            indices.forEachIndexed { position, index ->
                resultPoints[index] = presented.points[position]
                resultSources[index] = presented.sources[position]
            }
        }
        return PresentedTrack(resultPoints, resultSources)
    }

    /**
     * Toggle off: geometry untouched, altitude taken from the ellipsoid to MSL and nothing else — no
     * DEM (which would replace the measurement rather than correct it) and no barometer. With no
     * geoid available the points come back as the very same instances.
     */
    private fun geoidOnlyPresentation(points: List<TrackPointEntity>): PresentedTrack {
        val sources = points.map { if (it.altitude == null) ElevationSource.NONE else ElevationSource.GPS_MSL }
        val geoid = geoid ?: return PresentedTrack(points, sources)
        val corrected =
            points.map { point ->
                val ellipsoidMeters = point.altitude
                if (ellipsoidMeters == null) {
                    point
                } else {
                    point.copy(altitude = geoid.mslFromEllipsoid(ellipsoidMeters, point.lat, point.lon))
                }
            }
        return PresentedTrack(corrected, sources)
    }

    /** Toggle on: [TrackSmoother] for the geometry, then [ElevationPipeline] over the smoothed positions. */
    private fun smoothedPresentation(points: List<TrackPointEntity>): PresentedTrack {
        val smoothed = TrackSmoother.smooth(points)
        val corrected = pipeline.correct(smoothed.map(::elevationSample))
        val presented =
            smoothed.mapIndexed { index, point ->
                val altitude = corrected.altitudesMeters[index]
                if (altitude == point.altitude) point else point.copy(altitude = altitude)
            }
        return PresentedTrack(presented, corrected.sources)
    }

    private fun elevationSample(point: TrackPointEntity): ElevationSample =
        ElevationSample(
            lat = point.lat,
            lon = point.lon,
            timestampMillis = point.ts,
            gpsAltitudeEllipsoidMeters = point.altitude,
            verticalAccuracyMeters = point.verticalAccuracyMeters,
            pressureHpa = point.pressureHpa,
        )
}
