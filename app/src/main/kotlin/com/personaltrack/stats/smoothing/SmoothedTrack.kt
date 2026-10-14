package com.personaltrack.stats.smoothing

import com.personaltrack.data.db.TrackPointEntity
import kotlin.math.atan2
import kotlin.math.hypot

/**
 * Output of [RobustTrackSmoother]: parallel arrays, one entry per input point from [fromIndex] on,
 * in input order. Arrays rather than entity copies so that a caller needing only the geometry or the
 * speed (a distance, a live tail splice) allocates nothing per point.
 */
class SmoothedTrack internal constructor(
    /** Index, in the input list, of this track's first entry: 0 for a full smooth, the requested
     *  tail start for [RobustTrackSmoother.smoothTail]. */
    val fromIndex: Int,
    val lat: DoubleArray,
    val lon: DoubleArray,
    /** Smoothed ground speed, m/s. Points of a run too short to smooth carry their raw Doppler speed,
     *  or 0 when none was stored. */
    val speedMps: DoubleArray,
    /** Final robust weight of each fix's position: 1 = trusted as reported, near 0 = treated as an
     *  outlier. Never 0: no fix is ever dropped, only down-weighted. */
    val positionWeight: DoubleArray,
    /** Smoothed velocity, true east and north m/s (the raw Doppler vector, or 0, for a run too short
     *  to smooth). */
    val eastVelocityMps: DoubleArray,
    val northVelocityMps: DoubleArray,
    /** The step into entry [i] joins two points of one long stillness ([RunInputs.longStill]), which the
     *  smoother collapsed to one place: [SmoothedTotals] counts it as a resting pair. False for the first
     *  point of a run, and for every point of a run too short to smooth. */
    val longStillStep: BooleanArray,
) {
    val size: Int get() = lat.size

    /** Smoothed direction of travel at entry [i], degrees clockwise from north, or null below
     *  [HEADING_MIN_SPEED_MPS], where a direction is mostly noise. */
    fun headingDeg(i: Int): Float? {
        if (hypot(eastVelocityMps[i], northVelocityMps[i]) < HEADING_MIN_SPEED_MPS) return null
        val degrees = Math.toDegrees(atan2(eastVelocityMps[i], northVelocityMps[i]))
        return (if (degrees < 0.0) degrees + 360.0 else degrees).toFloat()
    }

    /**
     * The points this track covers (from [fromIndex] on) with `lat`/`lon` replaced by the smoothed
     * geometry and `bearingDeg` by the smoothed heading ([headingDeg]: what the map curves the line
     * with, see `map/TrackCurves`), every other field untouched. [points] must be the list this track
     * was computed from. A point the smoother left exactly as it was comes back as the same instance.
     */
    fun applyTo(points: List<TrackPointEntity>): List<TrackPointEntity> {
        require(points.size == fromIndex + size) { "expected ${fromIndex + size} points, got ${points.size}" }
        return List(size) { i ->
            val point = points[fromIndex + i]
            val heading = headingDeg(i)
            if (point.lat == lat[i] && point.lon == lon[i] && point.bearingDeg == heading) {
                point
            } else {
                point.copy(lat = lat[i], lon = lon[i], bearingDeg = heading)
            }
        }
    }

    companion object {
        /** Same threshold as the Doppler bearing the smoother accepts ([SmoothingModel.BEARING_MIN_SPEED_MPS]). */
        const val HEADING_MIN_SPEED_MPS = SmoothingModel.BEARING_MIN_SPEED_MPS
    }
}
