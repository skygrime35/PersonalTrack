package com.personaltrack.ui.map

import android.content.Context
import com.personaltrack.data.db.WaypointEntity
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression.get
import org.maplibre.android.style.layers.Property.NONE
import org.maplibre.android.style.layers.Property.VISIBLE
import org.maplibre.android.style.layers.PropertyFactory.iconAllowOverlap
import org.maplibre.android.style.layers.PropertyFactory.iconIgnorePlacement
import org.maplibre.android.style.layers.PropertyFactory.iconImage
import org.maplibre.android.style.layers.PropertyFactory.visibility
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point

/**
 * Small toggleable waypoint markers on the global map (must-have #8: "waypoints affichables,
 * toggle"). Kept separate from [com.personaltrack.map.TrackRenderer] (outside this screen's zone).
 *
 * Rendered as a `SymbolLayer` of bitmap icons ([WaypointPinBitmaps]), not a `CircleLayer`: a
 * waypoint can carry a custom color/shape OR an emoji, and MapLibre's bundled fonts don't have
 * emoji glyphs — only a locally-rasterized bitmap (Android `Canvas`/`Paint.drawText`) can draw one.
 * An unstyled waypoint (no colorHex/emoji, default CIRCLE shape) renders visually equivalent to the
 * previous CircleLayer dot: [WaypointPinBitmaps] reuses the exact same radius/stroke/color constants.
 */
object WaypointMarkerRenderer {
    private const val SOURCE_ID = "global-map-waypoints-source"
    const val LAYER_ID = "global-map-waypoints-layer"
    const val WAYPOINT_ID_PROP = "waypointId"

    /** Feature property carrying the [WaypointPinBitmaps.styleKey] of the waypoint's pin — doubles as the registered style image name. */
    const val PIN_ICON_PROP = "pinIcon"

    /**
     * Rebuilds the GeoJSON source and (re-)registers one style image per distinct pin style
     * present in [waypoints]. Images are registered by [WaypointPinBitmaps.styleKey] and left
     * registered across calls — `style.getImage` is checked first so an unchanged style key isn't
     * re-rasterized on every recomposition; on a brand-new [Style] (map-mode/theme cycle) the cache
     * starts empty again, so every key is (cheaply) re-registered, same as the source/layer below.
     *
     * Guarded by [Style.isFullyLoaded] like [com.personaltrack.map.DirectionRenderer]: any Style
     * mutation/query call throws once a newer style has superseded this reference (lesson from
     * 0.5.0 — style-cycling can invalidate a `style` a caller still holds mid-effect).
     */
    fun addOrUpdate(
        context: Context,
        style: Style,
        waypoints: List<WaypointEntity>,
        visible: Boolean,
    ) {
        if (!style.isFullyLoaded) return
        registerPinImages(context, style, waypoints)
        val featureCollection = FeatureCollection.fromFeatures(waypoints.map { it.toFeature() })
        val existingSource = style.getSourceAs<GeoJsonSource>(SOURCE_ID)
        if (existingSource != null) {
            existingSource.setGeoJson(featureCollection)
        } else {
            style.addSource(GeoJsonSource(SOURCE_ID, featureCollection))
        }
        val layer = style.getLayer(LAYER_ID) as? SymbolLayer
        if (layer != null) {
            layer.setProperties(visibility(if (visible) VISIBLE else NONE))
        } else {
            style.addLayer(
                SymbolLayer(LAYER_ID, SOURCE_ID).withProperties(
                    iconImage(get(PIN_ICON_PROP)),
                    iconAllowOverlap(true),
                    iconIgnorePlacement(true),
                    visibility(if (visible) VISIBLE else NONE),
                ),
            )
        }
        // Track/chevron/hillshade layers can be (re-)added by other renderers after this layer
        // was first created — always re-assert "on top" here too, not just from those renderers'
        // own call to bringToFront, so a waypoint list refresh alone is enough to fix an order a
        // previous, unrelated layer change may have disturbed.
        bringToFront(style)
    }

    private fun registerPinImages(
        context: Context,
        style: Style,
        waypoints: List<WaypointEntity>,
    ) {
        val byKey = waypoints.associateBy { WaypointPinBitmaps.styleKey(it.colorHex, it.shape, it.emoji) }
        byKey.forEach { (key, waypoint) ->
            if (style.getImage(key) == null) {
                style.addImage(key, WaypointPinBitmaps.render(context, waypoint.colorHex, waypoint.shape, waypoint.emoji))
            }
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
        if (!style.isFullyLoaded) return
        val layer = style.getLayer(LAYER_ID) as? SymbolLayer ?: return
        layer.setProperties(visibility(if (visible) VISIBLE else NONE))
    }

    fun remove(style: Style) {
        if (!style.isFullyLoaded) return
        style.removeLayer(LAYER_ID)
        style.removeSource(SOURCE_ID)
    }

    /**
     * Re-inserts the waypoint layer at the very top of the style's layer stack, above whatever a
     * track/chevron/hillshade renderer last added there. MapLibre has no "moveLayer" call — the
     * only way to reorder an existing layer is to remove it and add it back — so this captures the
     * live [style]'s `getLayer(LAYER_ID)` reference *before* removing it and re-adds that exact
     * instance rather than building a new [SymbolLayer], preserving every property already set on
     * it (icon image, `iconAllowOverlap`/`iconIgnorePlacement`, visibility) untouched.
     *
     * This is the invariant's enforcement point: called from [addOrUpdate] itself and from
     * [com.personaltrack.map.TrackRenderer.afterTrackLayersChanged] — the single spot every
     * track/chevron/hillshade layer addition funnels through — so pins end up back on top no
     * matter which side (waypoints or map layers) changed last. No-op if the style isn't loaded or
     * the layer doesn't exist yet (nothing to reorder before the first [addOrUpdate] call).
     */
    fun bringToFront(style: Style) {
        if (!style.isFullyLoaded) return
        val layer = style.getLayer(LAYER_ID) ?: return
        style.removeLayer(LAYER_ID)
        style.addLayer(layer)
    }

    private fun WaypointEntity.toFeature(): Feature =
        Feature.fromGeometry(Point.fromLngLat(lon, lat)).also {
            it.addNumberProperty(WAYPOINT_ID_PROP, id)
            it.addStringProperty(PIN_ICON_PROP, WaypointPinBitmaps.styleKey(colorHex, shape, emoji))
        }
}
