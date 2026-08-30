package com.personaltrack.map

import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.HillshadeLayer
import org.maplibre.android.style.layers.Layer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.PropertyFactory.hillshadeAccentColor
import org.maplibre.android.style.layers.PropertyFactory.hillshadeExaggeration
import org.maplibre.android.style.layers.PropertyFactory.hillshadeHighlightColor
import org.maplibre.android.style.layers.PropertyFactory.hillshadeShadowColor
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.RasterDemSource
import org.maplibre.android.style.sources.TileSet

/**
 * Adds/removes the DEM hillshade layer that gives the 3D mode its relief. Pure glue over
 * [Map3dSpec]'s constants: allocates real MapLibre Source/Layer objects, so — like
 * [TrackRenderer] — it is exercised by the emulator E2E pass, not by JVM unit tests (see
 * [TrackRenderer]'s class doc).
 */
object HillshadeRenderer {
    const val SOURCE_ID = "hillshade-dem-source"
    const val LAYER_ID = "hillshade-layer"

    /** Adds the DEM source and hillshade layer, themed via [darkTheme]. No-op if already present. */
    fun ensure(
        style: Style,
        darkTheme: Boolean,
    ) {
        if (style.getLayer(LAYER_ID) != null) return
        val tileSet =
            TileSet("2.1.0", Map3dSpec.TERRARIUM_TILE_URL).apply {
                encoding = Map3dSpec.ENCODING
                maxZoom = Map3dSpec.MAX_ZOOM
                attribution = Map3dSpec.ATTRIBUTION
            }
        val source = RasterDemSource(SOURCE_ID, tileSet, Map3dSpec.TILE_SIZE)
        style.addSource(source)
        val colors = Map3dSpec.colors(darkTheme)
        val layer =
            HillshadeLayer(LAYER_ID, SOURCE_ID).withProperties(
                hillshadeExaggeration(Map3dSpec.exaggeration(darkTheme)),
                // shadow/highlight take a color array (multiple light sources under the
                // `multidirectional` method) — a single-element array is the single-source case we use.
                hillshadeShadowColor(arrayOf(colors.shadowHex)),
                hillshadeHighlightColor(arrayOf(colors.highlightHex)),
                hillshadeAccentColor(colors.accentHex),
            )
        val layerInfos = style.layers.map { it.id to it.kind() }
        when (val anchor = LayerAnchor.chooseBase(layerInfos)) {
            is LayerAnchor.Anchor.Below -> style.addLayerBelow(layer, anchor.layerId)
            LayerAnchor.Anchor.OnTop -> style.addLayer(layer)
        }
        // Anchors via chooseBase rather than TrackRenderer.addAnchored, so it doesn't get that
        // function's automatic call for free — see TrackRenderer.afterTrackLayersChanged's doc.
        TrackRenderer.afterTrackLayersChanged(style)
    }

    /** Removes the hillshade layer and its DEM source — also stops the 2D DEM tile traffic. */
    fun remove(style: Style) {
        style.removeLayer(LAYER_ID)
        style.removeSource(SOURCE_ID)
    }

    /** Same classification as [TrackRenderer]'s private equivalent — kept local since that one isn't shared. */
    private fun Layer.kind(): LayerAnchor.Kind =
        when (this) {
            is SymbolLayer -> LayerAnchor.Kind.SYMBOL
            is LineLayer -> LayerAnchor.Kind.LINE
            else -> LayerAnchor.Kind.OTHER
        }
}
