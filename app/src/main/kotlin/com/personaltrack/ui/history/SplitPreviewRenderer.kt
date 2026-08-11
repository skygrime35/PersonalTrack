package com.personaltrack.ui.history

import com.personaltrack.map.LayerAnchor
import com.personaltrack.map.TrackRenderer
import com.personaltrack.ui.theme.TrailGreen
import com.personaltrack.ui.theme.toMapLibreHex
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.Layer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property.LINE_CAP_ROUND
import org.maplibre.android.style.layers.Property.LINE_JOIN_ROUND
import org.maplibre.android.style.layers.PropertyFactory.lineCap
import org.maplibre.android.style.layers.PropertyFactory.lineColor
import org.maplibre.android.style.layers.PropertyFactory.lineJoin
import org.maplibre.android.style.layers.PropertyFactory.lineWidth
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point

/**
 * Two-tone "before/after" (split) or "removed/kept" (crop) preview drawn while the user is
 * dragging the split/crop handles. Independent of [TrackRenderer]'s single-color trip source so
 * the normal detail view and the edit preview never fight over the same source/layer ids.
 */
object SplitPreviewRenderer {
    private const val REMOVED_SOURCE = "history-preview-removed-source"
    private const val REMOVED_LAYER = "history-preview-removed-layer"
    private const val KEPT_SOURCE = "history-preview-kept-source"
    private const val KEPT_LAYER = "history-preview-kept-layer"

    /**
     * Muted slate for the part that will disappear (dropped by crop, or left behind by split).
     * Intentionally a one-off literal: a neutral/muted tone with no equivalent brand token in
     * [com.personaltrack.ui.theme] worth introducing for this single use.
     */
    private const val REMOVED_COLOR = "#94A3B8"

    /** Trail green for the part that survives (kept by crop, or becomes the new trip on split). */
    private val KEPT_COLOR = TrailGreen.toMapLibreHex()
    private const val LINE_WIDTH_DP = 4f

    fun show(
        style: Style,
        removed: List<TrackRenderer.TrackPoint>,
        kept: List<TrackRenderer.TrackPoint>,
        aboveRoads: Boolean = true,
    ) {
        clear(style)
        addLine(style, REMOVED_SOURCE, REMOVED_LAYER, removed, REMOVED_COLOR, aboveRoads)
        addLine(style, KEPT_SOURCE, KEPT_LAYER, kept, KEPT_COLOR, aboveRoads)
    }

    /**
     * Incrementally refreshes the preview during a slider drag: updates each source's GeoJSON
     * data in place (or lazily creates it if the point count just crossed the 2-point minimum,
     * or removes it if it dropped below), instead of tearing down and rebuilding both
     * source+layer on every drag frame the way [show] does for the initial setup.
     */
    fun update(
        style: Style,
        removed: List<TrackRenderer.TrackPoint>,
        kept: List<TrackRenderer.TrackPoint>,
        aboveRoads: Boolean = true,
    ) {
        updateLine(style, REMOVED_SOURCE, REMOVED_LAYER, removed, REMOVED_COLOR, aboveRoads)
        updateLine(style, KEPT_SOURCE, KEPT_LAYER, kept, KEPT_COLOR, aboveRoads)
    }

    fun clear(style: Style) {
        style.removeLayer(REMOVED_LAYER)
        style.removeSource(REMOVED_SOURCE)
        style.removeLayer(KEPT_LAYER)
        style.removeSource(KEPT_SOURCE)
    }

    private fun updateLine(
        style: Style,
        sourceId: String,
        layerId: String,
        points: List<TrackRenderer.TrackPoint>,
        colorHex: String,
        aboveRoads: Boolean,
    ) {
        val existing = style.getSourceAs<GeoJsonSource>(sourceId)
        if (points.size < 2) {
            if (existing != null) {
                style.removeLayer(layerId)
                style.removeSource(sourceId)
            }
            return
        }
        if (existing != null) {
            existing.setGeoJson(LineString.fromLngLats(points.map { Point.fromLngLat(it.lon, it.lat) }))
        } else {
            addLine(style, sourceId, layerId, points, colorHex, aboveRoads)
        }
    }

    private fun addLine(
        style: Style,
        sourceId: String,
        layerId: String,
        points: List<TrackRenderer.TrackPoint>,
        colorHex: String,
        aboveRoads: Boolean,
    ) {
        if (points.size < 2) return
        val line = LineString.fromLngLats(points.map { Point.fromLngLat(it.lon, it.lat) })
        style.addSource(GeoJsonSource(sourceId, Feature.fromGeometry(line)))
        val layer =
            LineLayer(layerId, sourceId).withProperties(
                lineColor(colorHex),
                lineWidth(LINE_WIDTH_DP),
                lineCap(LINE_CAP_ROUND),
                lineJoin(LINE_JOIN_ROUND),
            )
        addAnchored(style, layer, aboveRoads)
    }

    /** Same anchor logic as [TrackRenderer]; duplicated locally since that helper is private there. */
    private fun addAnchored(
        style: Style,
        layer: Layer,
        aboveRoads: Boolean,
    ) {
        val layerInfos =
            style.layers.map {
                it.id to
                    when (it) {
                        is SymbolLayer -> LayerAnchor.Kind.SYMBOL
                        is LineLayer -> LayerAnchor.Kind.LINE
                        else -> LayerAnchor.Kind.OTHER
                    }
            }
        when (val anchor = LayerAnchor.choose(layerInfos, aboveRoads)) {
            is LayerAnchor.Anchor.Below -> style.addLayerBelow(layer, anchor.layerId)
            LayerAnchor.Anchor.OnTop -> style.addLayer(layer)
        }
    }
}
