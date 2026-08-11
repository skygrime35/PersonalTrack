package com.personaltrack.map

import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression.color
import org.maplibre.android.style.expressions.Expression.get
import org.maplibre.android.style.expressions.Expression.interpolate
import org.maplibre.android.style.expressions.Expression.linear
import org.maplibre.android.style.expressions.Expression.stop
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property.LINE_CAP_ROUND
import org.maplibre.android.style.layers.Property.LINE_JOIN_ROUND
import org.maplibre.android.style.layers.PropertyFactory.lineCap
import org.maplibre.android.style.layers.PropertyFactory.lineColor
import org.maplibre.android.style.layers.PropertyFactory.lineJoin
import org.maplibre.android.style.layers.PropertyFactory.lineWidth
import org.maplibre.android.style.sources.GeoJsonOptions
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point
import android.graphics.Color as AndroidColor

/**
 * Draws the global map's SPEED heatmap mode: one mini-LineString per consecutive point pair,
 * colored green (slow) to red (fast) via [SpeedColorScale]. Pure math lives in
 * [SpeedTrackCalculator]; this object only turns that into MapLibre Source/Layer objects — same
 * split as [TrackRenderer] vs [LayerAnchor], and equally exempt from JVM unit tests (see
 * [TrackRenderer]'s class doc).
 */
object SpeedTrackRenderer {
    private const val SPEED_SOURCE_ID = "track-speed-source"
    private const val SPEED_LAYER_ID = "track-speed-layer"
    private const val SPEED_PROPERTY = "speed"
    private const val SPEED_LINE_WIDTH_DP = 4f

    /**
     * Adds the SPEED track layer. [bounds] must be the same value handed to the on-screen legend
     * (see [SpeedColorScale.bounds]) — the ramp and the legend share one source of truth so a
     * given color always means the same speed in both places.
     */
    fun addSpeedTracks(
        style: Style,
        tracksByTrip: Map<Long, List<TrackRenderer.TrackPoint>>,
        bounds: SpeedColorScale.Bounds,
        aboveRoads: Boolean = true,
    ) {
        // Tolerance 0: the default per-tile simplification (0.375) collapses these tiny two-point
        // features at low zoom levels, making the whole speed track vanish when zooming out.
        val options = GeoJsonOptions().withTolerance(0f)
        val source = GeoJsonSource(SPEED_SOURCE_ID, speedFeatureCollection(tracksByTrip), options)
        style.addSource(source)
        val layer =
            LineLayer(SPEED_LAYER_ID, SPEED_SOURCE_ID).withProperties(
                lineColor(speedColorExpression(bounds)),
                lineWidth(SPEED_LINE_WIDTH_DP),
                lineCap(LINE_CAP_ROUND),
                lineJoin(LINE_JOIN_ROUND),
            )
        TrackRenderer.addAnchored(style, layer, aboveRoads)
    }

    /**
     * Incrementally refreshes the SPEED source (called as the active trip grows); adds it first if
     * missing. Same rationale as [TrackRenderer.updateAllTracksOverlay].
     */
    fun updateSpeedTracks(
        style: Style,
        tracksByTrip: Map<Long, List<TrackRenderer.TrackPoint>>,
        bounds: SpeedColorScale.Bounds,
        aboveRoads: Boolean = true,
    ) {
        val existing = style.getSourceAs<GeoJsonSource>(SPEED_SOURCE_ID)
        if (existing != null) {
            existing.setGeoJson(speedFeatureCollection(tracksByTrip))
        } else {
            addSpeedTracks(style, tracksByTrip, bounds, aboveRoads)
        }
    }

    fun remove(style: Style) {
        style.removeLayer(SPEED_LAYER_ID)
        style.removeSource(SPEED_SOURCE_ID)
    }

    private fun speedFeatureCollection(tracksByTrip: Map<Long, List<TrackRenderer.TrackPoint>>): FeatureCollection {
        val features =
            SpeedTrackCalculator.speedSegments(tracksByTrip).map { segment ->
                val line =
                    LineString.fromLngLats(
                        listOf(Point.fromLngLat(segment.fromLon, segment.fromLat), Point.fromLngLat(segment.toLon, segment.toLat)),
                    )
                Feature.fromGeometry(line).also { it.addNumberProperty(SPEED_PROPERTY, segment.speedMps) }
            }
        return FeatureCollection.fromFeatures(features)
    }

    /** Builds the `interpolate(linear, get("speed"), ...)` ramp from [SpeedColorScale.STOPS], mapped onto [bounds]. */
    private fun speedColorExpression(bounds: SpeedColorScale.Bounds) =
        interpolate(
            linear(),
            get(SPEED_PROPERTY),
            *SpeedColorScale.STOPS
                .map { stopSpec ->
                    val speedAtStop = bounds.minMps + stopSpec.fraction * (bounds.maxMps - bounds.minMps)
                    stop(speedAtStop, color(AndroidColor.parseColor(stopSpec.colorHex)))
                }.toTypedArray(),
        )
}
