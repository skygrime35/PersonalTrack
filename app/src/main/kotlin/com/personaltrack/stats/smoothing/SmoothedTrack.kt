package com.personaltrack.stats.smoothing

import com.personaltrack.data.db.TrackPointEntity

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
) {
    val size: Int get() = lat.size

    /**
     * The points this track covers (from [fromIndex] on) with `lat`/`lon` replaced by the smoothed
     * geometry, every other field untouched. [points] must be the list this track was computed from. A point
     * the smoother left exactly where it was comes back as the same instance.
     */
    fun applyTo(points: List<TrackPointEntity>): List<TrackPointEntity> {
        require(points.size == fromIndex + size) { "expected ${fromIndex + size} points, got ${points.size}" }
        return List(size) { i ->
            val point = points[fromIndex + i]
            if (point.lat == lat[i] && point.lon == lon[i]) point else point.copy(lat = lat[i], lon = lon[i])
        }
    }
}
