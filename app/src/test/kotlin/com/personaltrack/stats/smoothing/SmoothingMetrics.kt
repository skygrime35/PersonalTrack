package com.personaltrack.stats.smoothing

import com.personaltrack.core.Geo
import com.personaltrack.data.db.TrackPointEntity
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sqrt

/** Accuracy of one estimate of a [SyntheticTrack], against its truth at the fix times. */
internal class TrackMetrics(
    val rms: Double,
    val p95: Double,
    /** (estimated path length - truth length) / truth length, percent. */
    val lengthErrorPercent: Double,
    /** Summed path length of the estimate between consecutive fixes that were both stationary. */
    val stopDriftMeters: Double,
    /** Largest error at an inlier fix within a few seconds of a turn. */
    val turnMaxMeters: Double,
    /** Mean robust weight of the outlier fixes, when the estimator reports weights. */
    val outlierWeight: Double = Double.NaN,
)

internal fun measure(
    track: SyntheticTrack,
    lat: DoubleArray,
    lon: DoubleArray,
    weights: DoubleArray? = null,
): TrackMetrics {
    val n = track.fixes.size
    val errors = DoubleArray(n)
    var squares = 0.0
    var turnMax = 0.0
    for (k in 0 until n) {
        errors[k] = hypot(TEST_PLANE.eastMeters(lon[k]) - track.truthEast[k], TEST_PLANE.northMeters(lat[k]) - track.truthNorth[k])
        squares += errors[k] * errors[k]
        if (track.nearTurn[k] && !track.outlier[k]) turnMax = max(turnMax, errors[k])
    }
    var length = 0.0
    var drift = 0.0
    for (k in 1 until n) {
        val step = Geo.haversineMeters(lat[k - 1], lon[k - 1], lat[k], lon[k])
        length += step
        if (track.stationary[k] && track.stationary[k - 1]) drift += step
    }
    val sorted = errors.sortedArray()
    val outlierWeight =
        if (weights == null || track.outlier.none { it }) {
            Double.NaN
        } else {
            track.outlier.indices.filter { track.outlier[it] }.map { weights[it] }.average()
        }
    return TrackMetrics(
        rms = sqrt(squares / n),
        p95 = sorted[max(0, ceil(0.95 * n).toInt() - 1)],
        lengthErrorPercent = 100.0 * (length - track.truthLength) / track.truthLength,
        stopDriftMeters = drift,
        turnMaxMeters = turnMax,
        outlierWeight = outlierWeight,
    )
}

internal fun latitudes(points: List<TrackPointEntity>): DoubleArray = DoubleArray(points.size) { points[it].lat }

internal fun longitudes(points: List<TrackPointEntity>): DoubleArray = DoubleArray(points.size) { points[it].lon }

/** Shortest distance from (east, north) to the dense truth polyline of [track], metres. */
internal fun distanceToTruthPath(
    track: SyntheticTrack,
    east: Double,
    north: Double,
): Double {
    var best = Double.MAX_VALUE
    for (k in 1 until track.denseEast.size) {
        val d = distanceToSegment(east, north, track.denseEast[k - 1], track.denseNorth[k - 1], track.denseEast[k], track.denseNorth[k])
        if (d < best) best = d
    }
    return best
}

private fun distanceToSegment(
    px: Double,
    py: Double,
    ax: Double,
    ay: Double,
    bx: Double,
    by: Double,
): Double {
    val dx = bx - ax
    val dy = by - ay
    val lengthSquared = dx * dx + dy * dy
    val t = if (lengthSquared == 0.0) 0.0 else (((px - ax) * dx + (py - ay) * dy) / lengthSquared).coerceIn(0.0, 1.0)
    return hypot(px - (ax + t * dx), py - (ay + t * dy))
}
