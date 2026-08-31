package com.personaltrack.ui.map

import android.content.Context
import android.graphics.Bitmap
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
            style.addLayer(buildLayer(visible))
        }
        // Track/chevron/hillshade layers can be (re-)added by other renderers after this layer
        // was first created — always re-assert "on top" here too, not just from those renderers'
        // own call to bringToFront, so a waypoint list refresh alone is enough to fix an order a
        // previous, unrelated layer change may have disturbed.
        bringToFront(style)
    }

    /**
     * Process-level cache of already-rasterized pin bitmaps, keyed by the same
     * [WaypointPinBitmaps.styleKey] used as the per-[Style] image name below. Pins are
     * theme-invariant ([WaypointPinBitmaps] rasterizes fixed slate tones — see AGENTS.md's known
     * limitations), so a bitmap rasterized for one [Style] is exactly right for every other one; a
     * mode/theme cycle used to re-rasterize every pin from scratch on each new [Style] purely
     * because [Style.getImage] is itself scoped to that [Style] instance and starts empty again.
     * [Style.addImage] must still be called once per [Style] (its image registry stays per-Style),
     * so [registerPinImages] keeps that call — only the (comparatively expensive) [Canvas][android.graphics.Canvas]
     * rasterization is now shared.
     */
    private val bitmapCache = mutableMapOf<String, Bitmap>()

    private fun registerPinImages(
        context: Context,
        style: Style,
        waypoints: List<WaypointEntity>,
    ) {
        val byKey = waypoints.associateBy { WaypointPinBitmaps.styleKey(it.colorHex, it.shape, it.emoji) }
        byKey.forEach { (key, waypoint) ->
            if (style.getImage(key) == null) {
                val bitmap =
                    bitmapCache.getOrPut(key) {
                        WaypointPinBitmaps.render(context, waypoint.colorHex, waypoint.shape, waypoint.emoji)
                    }
                style.addImage(key, bitmap)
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
     * only way to reorder an existing layer is to remove it and add it back.
     *
     * Does NOT reuse the removed `Layer` instance, and does NOT call `Style.removeLayer(Layer)`
     * either — both would still be a use-after-free. Decompiling the cached
     * `org.maplibre.gl:android-sdk-opengl:13.4.1` AAR's `classes.jar` shows `Style.removeLayer`
     * (either the `String` or the `Layer` overload) bottoms out in
     * `NativeMapView.removeLayer(Layer)`, which resolves `layer.getNativePtr()` and calls
     * `nativeRemoveLayer(ptr)` — destroying the native peer that pointer addresses — while
     * `Layer.setDetached()` (native-invoked, unreachable from Java) flips the instance's
     * `detached` flag so any later `setProperties()` on it silently no-ops. Crucially,
     * `NativeMapView.addLayer(Layer)` has none of the defensive checks `removeLayer(Layer)` does
     * (no `isDetached()`/`nativePtr == 0` guard): it unconditionally calls
     * `nativeAddLayer(layer.getNativePtr(), null)`. Re-adding the very instance that was just
     * removed — via either overload — hands that call a pointer to freed native memory: a
     * use-after-free, not merely a stale reference. The only safe move is to hand `addLayer` a
     * *new* native peer, hence [buildLayer] here instead of reusing `layer`.
     *
     * No-op if the style isn't loaded, the layer doesn't exist yet (nothing to reorder before the
     * first [addOrUpdate] call), or the layer is already the topmost one — [Style.getLayers] is
     * returned in native (bottom-to-top) stack order, so `layers.last()` is what's on top; skipping
     * the rebuild in that case avoids flashing the pins layer out and back in on every call.
     *
     * This is the invariant's enforcement point: called from [addOrUpdate] itself and from
     * [com.personaltrack.map.TrackRenderer.afterTrackLayersChanged] — the single spot every
     * track/chevron/hillshade layer addition funnels through — so pins end up back on top no
     * matter which side (waypoints or map layers) changed last.
     */
    fun bringToFront(style: Style) {
        if (!style.isFullyLoaded) return
        val layer = style.getLayer(LAYER_ID) ?: return
        if (style.layers.lastOrNull()?.id == LAYER_ID) return
        val visible = layer.visibility.value != NONE
        style.removeLayer(LAYER_ID)
        style.addLayer(buildLayer(visible))
    }

    /**
     * Builds a fresh [SymbolLayer] with this renderer's fixed properties; see [bringToFront]'s doc
     * for why it's never reused across a remove/re-add.
     */
    private fun buildLayer(visible: Boolean): SymbolLayer =
        SymbolLayer(LAYER_ID, SOURCE_ID).withProperties(
            iconImage(get(PIN_ICON_PROP)),
            iconAllowOverlap(true),
            iconIgnorePlacement(true),
            visibility(if (visible) VISIBLE else NONE),
        )

    private fun WaypointEntity.toFeature(): Feature =
        Feature.fromGeometry(Point.fromLngLat(lon, lat)).also {
            it.addNumberProperty(WAYPOINT_ID_PROP, id)
            it.addStringProperty(PIN_ICON_PROP, WaypointPinBitmaps.styleKey(colorHex, shape, emoji))
        }
}
