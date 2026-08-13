package com.personaltrack.core

import com.personaltrack.map.GeoBounds
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

object Geo {
    private const val EARTH_RADIUS_M = 6_371_000.0

    /** Meters per degree of latitude (and of longitude at the equator) — standard WGS84 approximation. */
    private const val METERS_PER_DEGREE = 111_320.0

    /**
     * Square [GeoBounds] covering the disk of radius [radiusMeters] around ([lat], [lon]).
     * Meters-to-degrees padding: latitude degrees are constant everywhere
     * (`dLat = radiusMeters / 111_320.0`), longitude degrees shrink with `cos(lat)`
     * (`dLon = radiusMeters / (111_320.0 * cos(lat))`) since a degree of longitude covers less
     * ground away from the equator. The returned square over-covers the corners of the disk —
     * acceptable here, the extra area is marginal and deduplicated downstream by tile refcounting.
     *
     * Degrades near the poles: `cos(lat)` approaches zero as `|lat|` approaches 90°, which blows
     * `dLon` up towards infinity. Not guarded — no caller in this codebase operates near the poles
     * (GPS tracks), and [com.personaltrack.map.TileMath] already documents that it does not handle
     * antimeridian wrap-around, so a degenerate bbox this function might produce near ±180° behaves
     * the same way: a silently incomplete result, never a crash.
     */
    fun boundsAround(
        lat: Double,
        lon: Double,
        radiusMeters: Double,
    ): GeoBounds {
        val dLat = radiusMeters / METERS_PER_DEGREE
        val dLon = radiusMeters / (METERS_PER_DEGREE * cos(Math.toRadians(lat)))
        return GeoBounds(minLat = lat - dLat, minLon = lon - dLon, maxLat = lat + dLat, maxLon = lon + dLon)
    }

    fun haversineMeters(
        lat1: Double,
        lon1: Double,
        lat2: Double,
        lon2: Double,
    ): Double {
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a =
            sin(dLat / 2) * sin(dLat / 2) +
                cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) *
                sin(dLon / 2) * sin(dLon / 2)
        return EARTH_RADIUS_M * 2 * atan2(sqrt(a), sqrt(1 - a))
    }

    /** Total path length in meters over consecutive (lat, lon) pairs. */
    fun pathLengthMeters(points: List<Pair<Double, Double>>): Double =
        points.zipWithNext().sumOf { (a, b) -> haversineMeters(a.first, a.second, b.first, b.second) }
}
