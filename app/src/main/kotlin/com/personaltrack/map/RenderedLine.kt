package com.personaltrack.map

import com.personaltrack.core.LocalPlane

/**
 * What a map hands MapLibre for a trip line: the presented points with their curves
 * ([TrackCurves.densify]), then simplified within a tolerance in metres ([LineSimplifier]), so the
 * drawn line never strays further than that tolerance from the full curved line, however many points
 * the trip has. Replaced a uniform stride (every Nth presented point, then curves between the
 * survivors) that cut roundabouts and ramps by up to 29 m on a real 28k-point 1 Hz trip
 * (`AGENTS/errors/map/2026-10-14-stride-thinning-cut-corners.md`).
 *
 * Simplifying after the curves keeps them: a curve's vertices are line vertices like any other. The
 * returned points carry no heading ([TrackRenderer.TrackPoint.bearingDeg] null), so a renderer's own
 * [TrackCurves.densify] leaves them alone; every other field (segment, time, speed, altitude) is the
 * point's own, interpolated for a curve vertex.
 *
 * **Breaks and dashed joins.** Both ends of every `segment` change are kept, so every pair the
 * renderers judge ([DashedJoins.isDashed]) is either an original pair, judged the same, or a pair of
 * one segment (never dashed), or the last vertex of a curve across a short break and the point after
 * it: closer in time and in space (the arc's guards bound it inside the chord's reach) than the
 * original pair, which was not dashed since it was curved, so not dashed either.
 *
 * **Cap.** When the simplified line still has more than the cap's vertices, the tolerance is raised
 * by [RAISE_FACTOR] until it fits ([MAX_RAISES] at most): the cap bounds the rendering cost, the
 * tolerance the shape.
 */
internal object RenderedLine {
    /**
     * Trip detail and its split/crop preview: under a metre, a quarter of the 4 dp trip line's width
     * at zoom 17 and well under the fixes' own scatter (3-5 m), so the simplification is invisible
     * at any zoom the trip is read at.
     */
    const val DETAIL_TOLERANCE_METERS = 0.5

    /**
     * Rendering budget of the trip detail line (and of each half of its split/crop preview): one
     * GeoJSON line, cheap for MapLibre at this size. The stride it replaces drew up to 3000 presented
     * points plus up to [TrackCurves.MAX_STEPS] - 1 curve vertices after each. A straight collapses to
     * its two ends, so real trips sit far below it (the owner's 28k-point 1 Hz trip: 1074 vertices at
     * 0.5 m); the harsher synthetic noise of an 8 h drive (28k points) needs about 12500. Past it the
     * tolerance rises.
     */
    const val DETAIL_MAX_VERTICES = 16_000

    /**
     * Global map, its middle level of detail ([com.personaltrack.ui.map.LevelOfDetail]): 2 m is about one
     * screen dp at zoom 15 at mid latitudes (1.6 m/dp at 48 deg N), where the overview is a city or region view.
     */
    const val OVERVIEW_TOLERANCE_METERS = 2.0

    const val RAISE_FACTOR = 1.5
    const val MAX_RAISES = 16

    /** One trip's line as drawn: see the object doc. */
    fun of(
        points: List<TrackRenderer.TrackPoint>,
        toleranceMeters: Double = DETAIL_TOLERANCE_METERS,
        maxVertices: Int = DETAIL_MAX_VERTICES,
    ): List<TrackRenderer.TrackPoint> = ofTrips(mapOf(0L to points), toleranceMeters, maxVertices).getValue(0L)

    /** Every trip's line, the cap shared by all of them (one tolerance for the whole map). */
    fun ofTrips(
        tracksByTrip: Map<Long, List<TrackRenderer.TrackPoint>>,
        toleranceMeters: Double,
        maxVertices: Int,
    ): Map<Long, List<TrackRenderer.TrackPoint>> {
        val lines = tracksByTrip.mapValues { Projected(TrackCurves.densify(it.value)) }
        var tolerance = toleranceMeters
        var kept = lines.mapValues { it.value.keep(tolerance) }
        var raises = 0
        while (kept.values.sumOf { it.count { k -> k } } > maxVertices && raises < MAX_RAISES) {
            tolerance *= RAISE_FACTOR
            kept = lines.mapValues { it.value.keep(tolerance) }
            raises++
        }
        return lines.mapValues { (tripId, line) -> line.output(kept.getValue(tripId)) }
    }

    /**
     * One trip's line at each of [tolerancesMeters] (the global map's levels of detail), curved and projected once: the
     * same line [of] draws at each tolerance, each band bounded by [maxVertices] the way [of] is.
     */
    fun bands(
        points: List<TrackRenderer.TrackPoint>,
        tolerancesMeters: List<Double>,
        maxVertices: Int,
    ): List<List<TrackRenderer.TrackPoint>> {
        val line = Projected(TrackCurves.densify(points))
        return tolerancesMeters.map { tolerance ->
            var raised = tolerance
            var kept = line.keep(raised)
            var raises = 0
            while (kept.count { it } > maxVertices && raises < MAX_RAISES) {
                raised *= RAISE_FACTOR
                kept = line.keep(raised)
                raises++
            }
            line.output(kept)
        }
    }

    /** One curved line projected once, simplified at as many tolerances as the cap asks for. */
    private class Projected(val line: List<TrackRenderer.TrackPoint>) {
        private val x = DoubleArray(line.size)
        private val y = DoubleArray(line.size)
        private val forced = BooleanArray(line.size)

        init {
            if (line.isNotEmpty()) {
                val plane = LocalPlane(line[0].lat, line[0].lon)
                for (i in line.indices) {
                    x[i] = plane.eastMeters(line[i].lon)
                    y[i] = plane.northMeters(line[i].lat)
                    if (i > 0 && line[i].segment != line[i - 1].segment) {
                        forced[i - 1] = true
                        forced[i] = true
                    }
                }
            }
        }

        fun keep(toleranceMeters: Double): BooleanArray = LineSimplifier.keep(x, y, toleranceMeters, forced)

        fun output(keep: BooleanArray): List<TrackRenderer.TrackPoint> {
            val out = ArrayList<TrackRenderer.TrackPoint>(keep.count { it })
            for (i in line.indices) {
                if (!keep[i]) continue
                val point = line[i]
                out += if (point.bearingDeg == null) point else point.copy(bearingDeg = null)
            }
            return out
        }
    }
}
