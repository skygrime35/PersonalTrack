package com.personaltrack.ui.map

import android.graphics.RectF
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap

/**
 * Hit-testing for taps on waypoint markers ([WaypointMarkerRenderer]'s `CircleLayer`). The pure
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
    ): Long? {
        val point = map.projection.toScreenLocation(latLng)
        val box = hitBoxAround(point.x, point.y, tolerancePx)
        val rect = RectF(box.left, box.top, box.right, box.bottom)
        val features = map.queryRenderedFeatures(rect, WaypointMarkerRenderer.LAYER_ID)
        return features.firstNotNullOfOrNull { feature ->
            runCatching { feature.getNumberProperty(WaypointMarkerRenderer.WAYPOINT_ID_PROP)?.toLong() }.getOrNull()
        }
    }
}
