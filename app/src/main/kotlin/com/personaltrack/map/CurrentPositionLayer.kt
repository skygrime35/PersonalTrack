package com.personaltrack.map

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
 * Small dot marking the current GPS fix. Shared by the Record screen (continuous, from
 * [com.personaltrack.recording.RecordingController]) and the Global Map screen (a one-shot fix
 * while idle, live from the recording controller while a trip is active).
 */
object CurrentPositionLayer {
    private const val SOURCE_ID = "current-position-source"
    private const val LAYER_ID = "current-position-layer"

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
