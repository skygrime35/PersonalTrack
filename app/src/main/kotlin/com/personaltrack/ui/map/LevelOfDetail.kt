package com.personaltrack.ui.map

import com.personaltrack.map.RenderedLine

/** The camera as the global map's level of detail reads it: zoom and the visible area. */
internal data class MapViewport(val zoom: Double, val box: GeoBox)

/**
 * Level of detail of the global map's lines (owner's design, 2026-11-12): few vertices zoomed out, more zooming in, the
 * trip detail's own line at street zooms, and only for the trips in view. Every trip keeps a [Band.COARSE] line, always
 * shown; the finer bands live in a bounded cache ([TripLevelsCache]) and are shown only for the trips crossing the
 * viewport, within [SHOWN_DETAIL_BUDGET] vertices. MapLibre stretches the current lines while a gesture runs; the
 * finer ones replace them when the camera comes to rest.
 *
 * Tolerances against the screen (one dp is 19.1 cos(latitude) m at zoom 12, 1.6 m at zoom 15 at 48 deg N): [Band.COARSE]
 * 10 m stays under one dp below zoom 12 at latitudes up to 60 deg, [Band.MID] 2 m is about one dp at zoom 15, and
 * [Band.FINE] 0.5 m is the trip detail's line, invisible at any zoom.
 */
internal object LevelOfDetail {
    enum class Band(val toleranceMeters: Double) {
        COARSE(10.0),
        MID(RenderedLine.OVERVIEW_TOLERANCE_METERS),
        FINE(RenderedLine.DETAIL_TOLERANCE_METERS),
    }

    const val MID_MIN_ZOOM = 12.0
    const val FINE_MIN_ZOOM = 15.0

    /** Per trip and band, as for the trip detail's line: past it the band's tolerance rises. */
    const val MAX_VERTICES_PER_TRIP = RenderedLine.DETAIL_MAX_VERTICES

    /** Vertices of finer lines shown at once: past it the trips in view step down a band. */
    const val SHOWN_DETAIL_BUDGET = 120_000

    /** The visible area is grown by this fraction on every side, so a short pan does not uncover coarse lines. */
    const val VIEWPORT_MARGIN = 0.5

    val TOLERANCES: List<Double> = Band.entries.map { it.toleranceMeters }

    fun bandAt(zoom: Double): Band =
        when {
            zoom >= FINE_MIN_ZOOM -> Band.FINE
            zoom >= MID_MIN_ZOOM -> Band.MID
            else -> Band.COARSE
        }

    /** The trips of [overviews] whose finer lines [viewport] may show: none zoomed out. */
    fun inView(
        overviews: List<TripOverview>,
        viewport: MapViewport?,
    ): List<TripOverview> {
        if (viewport == null || bandAt(viewport.zoom) == Band.COARSE) return emptyList()
        val area = viewport.box.expanded(VIEWPORT_MARGIN)
        return overviews.filter { it.bounds?.intersects(area) == true }
    }

    /**
     * The band each trip of [overviews] shows: [Band.COARSE] out of view, the band of the zoom for the trips whose
     * finer lines [details] holds, one band coarser while their total exceeds [budget].
     */
    fun plan(
        overviews: List<TripOverview>,
        viewport: MapViewport?,
        details: Map<Long, TripDetail>,
        budget: Int = SHOWN_DETAIL_BUDGET,
    ): Map<Long, Band> {
        var band = viewport?.let { bandAt(it.zoom) } ?: Band.COARSE
        while (band != Band.COARSE && details.values.sumOf { it.line(band).size } > budget) band = Band.entries[band.ordinal - 1]
        return overviews.associate { trip ->
            trip.span.tripId to if (band != Band.COARSE && trip.span.tripId in details) band else Band.COARSE
        }
    }
}
