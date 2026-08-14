package com.personaltrack.ui.map

import com.personaltrack.data.db.WaypointEntity
import com.personaltrack.ui.theme.SlateSurfaceDark
import com.personaltrack.ui.theme.SlateSurfaceLight
import com.personaltrack.ui.theme.toMapLibreHex
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.Property.NONE
import org.maplibre.android.style.layers.Property.VISIBLE
import org.maplibre.android.style.layers.PropertyFactory.circleColor
import org.maplibre.android.style.layers.PropertyFactory.circleRadius
import org.maplibre.android.style.layers.PropertyFactory.circleStrokeColor
import org.maplibre.android.style.layers.PropertyFactory.circleStrokeWidth
import org.maplibre.android.style.layers.PropertyFactory.visibility
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point

/**
 * Small toggleable waypoint markers on the global map (must-have #8: "waypoints affichables,
 * toggle"). Kept separate from [com.personaltrack.map.TrackRenderer] (outside this screen's zone):
 * simple circle dots, no custom icon needed.
 */
object WaypointMarkerRenderer {
    private const val SOURCE_ID = "global-map-waypoints-source"
    const val LAYER_ID = "global-map-waypoints-layer"
    const val WAYPOINT_ID_PROP = "waypointId"

    private const val MARKER_RADIUS_DP = 5f

    // Theme-owned tokens (see Theme.kt) rather than independent hex literals: the stroke color is
    // the same value as SlateSurfaceDark by design, so it is derived instead of duplicated. A single
    // scheme is kept (not threaded per dark/light map style) — it already contrasts correctly against
    // both OpenFreeMap styles, matching the marker's previous fixed appearance.
    private val MARKER_COLOR = SlateSurfaceLight.toMapLibreHex()
    private val MARKER_STROKE_COLOR = SlateSurfaceDark.toMapLibreHex()
    private const val MARKER_STROKE_WIDTH_DP = 1.5f

    fun addOrUpdate(
        style: Style,
        waypoints: List<WaypointEntity>,
        visible: Boolean,
    ) {
        val featureCollection = FeatureCollection.fromFeatures(waypoints.map { it.toFeature() })
        val existingSource = style.getSourceAs<GeoJsonSource>(SOURCE_ID)
        if (existingSource != null) {
            existingSource.setGeoJson(featureCollection)
        } else {
            style.addSource(GeoJsonSource(SOURCE_ID, featureCollection))
        }
        val layer = style.getLayer(LAYER_ID) as? CircleLayer
        if (layer != null) {
            layer.setProperties(visibility(if (visible) VISIBLE else NONE))
        } else {
            style.addLayer(
                CircleLayer(LAYER_ID, SOURCE_ID).withProperties(
                    circleRadius(MARKER_RADIUS_DP),
                    circleColor(MARKER_COLOR),
                    circleStrokeColor(MARKER_STROKE_COLOR),
                    circleStrokeWidth(MARKER_STROKE_WIDTH_DP),
                    visibility(if (visible) VISIBLE else NONE),
                ),
            )
        }
    }

    /**
     * Flips the layer's `visibility` property only, without touching the GeoJSON source. Cheap
     * path for a pure show/hide toggle — [addOrUpdate] rebuilds the whole [FeatureCollection], which
     * is wasteful when the waypoint list itself hasn't changed. No-op if the layer doesn't exist yet
     * (nothing to show/hide before the first [addOrUpdate] call).
     */
    fun setVisible(
        style: Style,
        visible: Boolean,
    ) {
        val layer = style.getLayer(LAYER_ID) as? CircleLayer ?: return
        layer.setProperties(visibility(if (visible) VISIBLE else NONE))
    }

    fun remove(style: Style) {
        style.removeLayer(LAYER_ID)
        style.removeSource(SOURCE_ID)
    }

    private fun WaypointEntity.toFeature(): Feature =
        Feature.fromGeometry(Point.fromLngLat(lon, lat)).also { it.addNumberProperty(WAYPOINT_ID_PROP, id) }
}
