package com.personaltrack.ui.map

import com.personaltrack.data.db.WaypointEntity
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
    private const val LAYER_ID = "global-map-waypoints-layer"

    private const val MARKER_RADIUS_DP = 5f
    private const val MARKER_COLOR = "#FFFFFF"
    private const val MARKER_STROKE_COLOR = "#1E293B"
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

    fun remove(style: Style) {
        style.removeLayer(LAYER_ID)
        style.removeSource(SOURCE_ID)
    }

    private fun WaypointEntity.toFeature(): Feature = Feature.fromGeometry(Point.fromLngLat(lon, lat))
}
