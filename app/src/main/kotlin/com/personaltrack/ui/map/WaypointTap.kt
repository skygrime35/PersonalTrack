package com.personaltrack.ui.map

import android.graphics.RectF
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap

/**
 * Hit-testing for taps on waypoint markers ([WaypointMarkerRenderer]'s `SymbolLayer`). The pure
 * geometry ([hitBoxAround]) is JVM-testable in isolation; the MapLibre-dependent lookup
 * ([findWaypointId]) is exercised on-device only.
 */
object WaypointTap {
    /** Tap tolerance around the marker's screen location, in dp — converted to px by the caller. */
    const val TAP_TOLERANCE_DP = 24f

    /** A screen-space box, in pixels. */
    data class HitBox(
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float,
    )

    /** Square box of side `2 * tolerancePx`, centered on `(x, y)`. */
    fun hitBoxAround(
        x: Float,
        y: Float,
        tolerancePx: Float,
    ): HitBox =
        HitBox(
            left = x - tolerancePx,
            top = y - tolerancePx,
            right = x + tolerancePx,
            bottom = y + tolerancePx,
        )

    /**
     * Normalizes raw, possibly-null waypoint ids read off queried features into a stable id list:
     * drops nulls, de-duplicates, and sorts ascending by id (creation order) so a stack of
     * waypoints at the same spot navigates Previous/Next predictably.
     */
    fun featureIds(rawIds: List<Long?>): List<Long> = rawIds.filterNotNull().distinct().sorted()

    /**
     * Resolves the id of the waypoint (if any) whose marker sits under `latLng`, within
     * `tolerancePx` on screen. `queryRenderedFeatures` is a method of the [MapLibreMap], not of a
     * cached [org.maplibre.android.maps.Style] reference, so it always resolves against the
     * CURRENT style at the moment of the tap — safe against style-cycling (lesson from 0.5.0,
     * see [com.personaltrack.ui.map.WaypointMarkerRenderer]'s callers).
     */
    fun findWaypointId(
        map: MapLibreMap,
        latLng: LatLng,
        tolerancePx: Float,
    ): Long? = findWaypointIds(map, latLng, tolerancePx).firstOrNull()

    /**
     * Resolves the ids of ALL waypoints whose markers sit under `latLng`, within `tolerancePx` on
     * screen — several waypoints can be stacked at the same spot (photos taken at the same place).
     * Same hit-testing mechanics as [findWaypointId], but returns the whole stack, sorted ascending
     * by id, so the detail sheet can navigate Previous/Next across it.
     */
    fun findWaypointIds(
        map: MapLibreMap,
        latLng: LatLng,
        tolerancePx: Float,
    ): List<Long> {
        val point = map.projection.toScreenLocation(latLng)
        val box = hitBoxAround(point.x, point.y, tolerancePx)
        val rect = RectF(box.left, box.top, box.right, box.bottom)
        val features = map.queryRenderedFeatures(rect, WaypointMarkerRenderer.LAYER_ID)
        val rawIds =
            features.map { feature ->
                runCatching { feature.getNumberProperty(WaypointMarkerRenderer.WAYPOINT_ID_PROP)?.toLong() }.getOrNull()
            }
        return featureIds(rawIds)
    }
}
