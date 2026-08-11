package com.personaltrack.ui.record

import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.PropertyFactory.circleColor
import org.maplibre.android.style.layers.PropertyFactory.circleRadius
import org.maplibre.android.style.layers.PropertyFactory.circleStrokeColor
import org.maplibre.android.style.layers.PropertyFactory.circleStrokeWidth
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.Point

/**
 * Small dot marking the current GPS fix while recording. Kept local to ui/record (rather than
 * added to [com.personaltrack.map.TrackRenderer]) so that shared map-rendering object stays owned
 * by its own wave and free of screen-specific concerns.
 */
object CurrentPositionLayer {
    private const val SOURCE_ID = "record-current-position-source"
    private const val LAYER_ID = "record-current-position-layer"

    fun update(
        style: Style,
        lat: Double,
        lon: Double,
        colorHex: String,
        strokeColorHex: String,
    ) {
        val feature = Feature.fromGeometry(Point.fromLngLat(lon, lat))
        val existing = style.getSourceAs<GeoJsonSource>(SOURCE_ID)
        if (existing != null) {
            existing.setGeoJson(feature)
        } else {
            style.addSource(GeoJsonSource(SOURCE_ID, feature))
            style.addLayer(
                CircleLayer(LAYER_ID, SOURCE_ID).withProperties(
                    circleColor(colorHex),
                    circleRadius(7f),
                    circleStrokeColor(strokeColorHex),
                    circleStrokeWidth(2f),
                ),
            )
        }
    }

    fun clear(style: Style) {
        style.removeLayer(LAYER_ID)
        style.removeSource(SOURCE_ID)
    }
}
