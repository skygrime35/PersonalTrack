package com.personaltrack.core

import kotlin.math.PI
import kotlin.math.cos

/**
 * Equirectangular projection of WGS84 degrees onto a local metric plane (east/north metres) anchored
 * on a fixed origin. Exists because the track smoother
 * ([com.personaltrack.stats.smoothing.RobustTrackSmoother]) needs to do *linear* arithmetic on
 * positions (its Kalman pass adds `velocity * dt` to a position, and its covariance is expressed in
 * metres squared) — arithmetic that is meaningless on raw degrees, where one degree of longitude is
 * worth ~111 km at the equator and ~0 m at the pole.
 *
 * Deliberately not a general-purpose projection:
 *  - **Fixed origin.** The longitude scale is frozen at `cos(originLat)` when the instance is built,
 *    so [eastMeters] / [lonFromEast] are exact inverses of each other. That is the property the
 *    smoother relies on: a fix projected in and immediately projected back out is bit-for-bit the
 *    input, so nothing is lost for a point the smoother chooses not to alter.
 *  - **Scale drifts away from the origin.** The east scale is off by `1 - cos(lat)/cos(originLat)`,
 *    i.e. ~0.9 % half a degree of latitude away from a mid-latitude origin. This affects only the
 *    *metric* reading of a displacement (velocities, covariances); it introduces **no** position
 *    error, since the inverse undoes it exactly. Callers keep the distortion irrelevant by
 *    re-anchoring the origin often (per smoothed run), never by projecting a whole country
 *    through one plane. Real distances still go through [Geo.haversineMeters].
 *
 * Cheap by construction: two multiplications per projection, no allocation beyond the instance
 * itself — [com.personaltrack.stats.smoothing.RobustTrackSmoother] builds one per smoothed run over
 * tens of thousands of points.
 */
class LocalPlane(
    val originLat: Double,
    val originLon: Double,
) {
    /** Frozen at construction (see the class doc): the whole point is that the scale never moves. */
    private val metersPerLonDegree = METERS_PER_LAT_DEGREE * maxOf(cos(originLat * PI / 180.0), MIN_COS_LATITUDE)

    fun eastMeters(lon: Double): Double = (lon - originLon) * metersPerLonDegree

    fun northMeters(lat: Double): Double = (lat - originLat) * METERS_PER_LAT_DEGREE

    fun lonFromEast(eastMeters: Double): Double = originLon + eastMeters / metersPerLonDegree

    fun latFromNorth(northMeters: Double): Double = originLat + northMeters / METERS_PER_LAT_DEGREE

    companion object {
        /** Spherical Earth, same radius [Geo] uses, so the two agree on short distances. */
        const val EARTH_RADIUS_METERS = 6_371_000.0

        const val METERS_PER_LAT_DEGREE = EARTH_RADIUS_METERS * PI / 180.0

        /** ~89 deg: floor on `cos(originLat)` so a polar origin cannot divide by zero in the inverse. */
        const val MIN_COS_LATITUDE = 0.0175
    }
}
