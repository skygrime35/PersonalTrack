package com.personaltrack.map

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.view.animation.LinearInterpolator
import com.personaltrack.data.settings.DirectionDisplay
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.Layer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property.ICON_ROTATION_ALIGNMENT_MAP
import org.maplibre.android.style.layers.Property.LINE_CAP_BUTT
import org.maplibre.android.style.layers.Property.SYMBOL_PLACEMENT_LINE
import org.maplibre.android.style.layers.PropertyFactory.iconAllowOverlap
import org.maplibre.android.style.layers.PropertyFactory.iconIgnorePlacement
import org.maplibre.android.style.layers.PropertyFactory.iconImage
import org.maplibre.android.style.layers.PropertyFactory.iconRotationAlignment
import org.maplibre.android.style.layers.PropertyFactory.iconSize
import org.maplibre.android.style.layers.PropertyFactory.lineCap
import org.maplibre.android.style.layers.PropertyFactory.lineColor
import org.maplibre.android.style.layers.PropertyFactory.lineDasharray
import org.maplibre.android.style.layers.PropertyFactory.lineOpacity
import org.maplibre.android.style.layers.PropertyFactory.lineWidth
import org.maplibre.android.style.layers.PropertyFactory.symbolPlacement
import org.maplibre.android.style.layers.PropertyFactory.symbolSpacing
import org.maplibre.android.style.layers.SymbolLayer
import android.provider.Settings as SystemSettings

/**
 * Direction-of-travel overlay (chevrons and/or an animated dash "flow") drawn on top of the trip
 * line [TrackRenderer] already added — reads [TrackRenderer.TRIP_SOURCE_ID] directly rather than
 * keeping its own copy of the geometry, so it never needs syncing when the live trip grows.
 *
 * Like [TrackRenderer], every function here allocates real MapLibre native objects, so it's
 * exercised by the emulator E2E pass, not JVM unit tests — the pure phase/mode math it calls into
 * lives in [DirectionAnimation] instead.
 */
object DirectionRenderer {
    private const val CHEVRON_LAYER_ID = "track-direction-chevron-layer"
    private const val CHEVRON_ICON_ID = "track-direction-chevron-icon"
    private const val ANIMATED_LAYER_ID = "track-direction-animated-layer"

    private const val CHEVRON_SPACING_PX = 90f
    private const val CHEVRON_SIZE_DP = 14f
    private const val ANIMATED_LINE_WIDTH_DP = 2f
    private const val ANIMATED_LINE_OPACITY = 0.85f
    private const val DASH_LENGTH = 1.5f
    private const val GAP_LENGTH = 1.5f
    private const val ANIMATION_PHASE_STEPS = 6
    private const val ANIMATION_DURATION_MS = 1_500L

    /**
     * Adds whichever layers [mode] calls for, anchored like [TrackRenderer]'s trip line (same
     * [aboveRoads]). Returns the running flow [ValueAnimator] so the caller can pause/resume it
     * with the screen's lifecycle and cancel it on disposal — null when there's nothing animating
     * (OFF, CHEVRONS-only, or the system's reduced-animations setting is on).
     */
    fun apply(
        context: Context,
        style: Style,
        mode: DirectionDisplay,
        accentColorHex: String,
        aboveRoads: Boolean = true,
    ): ValueAnimator? {
        // MapLibre constraint (lesson 0.5.0): Style.setStyle() invalidates the OLD Style instance
        // synchronously, on the map's own thread — strictly before Compose has a chance to run the
        // onDispose/effect-cleanup of any DisposableEffect still holding that instance (a map-mode
        // switch race, not something TrackMap's onStyleLoading null-out can close: it flips a
        // *different* mutableStateOf that Compose only observes on its own schedule). Every
        // Style mutation/query method (removeLayer, addLayer, getSource, addImage, ...) calls a
        // private validateState() that throws IllegalStateException("Calling %s when a newer style
        // is loading/has loaded.") whenever the style has been superseded — isFullyLoaded() returns
        // the exact same backing flag validateState() checks (confirmed by decompiling Style.class
        // from the cached org.maplibre.gl:android-sdk-opengl:13.4.1 AAR), so this guard is a
        // reliable way to detect "already invalidated" without triggering the throw.
        if (!style.isFullyLoaded) return null
        clear(style)
        if (mode == DirectionDisplay.OFF) return null
        // The trip source may not exist yet (track layers are added from a coroutine that can run
        // after this synchronous effect) — a layer bound to a missing source stays dead forever.
        if (style.getSource(TrackRenderer.TRIP_SOURCE_ID) == null) return null
        if (DirectionAnimation.showsChevrons(mode)) addChevronLayer(context, style, accentColorHex, aboveRoads)
        if (DirectionAnimation.showsAnimatedLayer(mode)) return addAnimatedLayer(context, style, mode, accentColorHex, aboveRoads)
        return null
    }

    /** Removes every layer this object may have added; the chevron icon stays registered (cheap, re-added idempotently). */
    fun clear(style: Style) {
        // Same MapLibre constraint as apply() above (lesson 0.5.0) — this is the guard that matters
        // most in practice: called from every call site's DisposableEffect onDispose (RecordScreen,
        // GlobalMapScreen, TripDetailScreen), which can run AFTER setStyle() has already invalidated
        // this exact Style instance (e.g. a map-mode switch mid-recording). Without it, removeLayer
        // throws IllegalStateException("Calling removeLayer when a newer style is loading/has
        // loaded.") — reproduced 100% of the time by: start recording -> open the speed-dial -> tap
        // "Map: ...". A no-op here is safe: an invalidated style's layers are being discarded with
        // it, there is nothing left to actually clean up.
        if (!style.isFullyLoaded) return
        style.removeLayer(CHEVRON_LAYER_ID)
        style.removeLayer(ANIMATED_LAYER_ID)
    }

    private fun addChevronLayer(
        context: Context,
        style: Style,
        accentColorHex: String,
        aboveRoads: Boolean,
    ) {
        // Same idempotency guard as WaypointMarkerRenderer.registerPinImages: without it, every call
        // (e.g. each aboveRoads/directionDisplay/heatmapMode change re-running the DisposableEffect
        // above) re-rasterizes the chevron bitmap even though CHEVRON_ICON_ID's content never changes
        // across calls in this codebase (accentColorHex is always TrackRenderer.DEFAULT_OVERLAY_COLOR).
        if (style.getImage(CHEVRON_ICON_ID) == null) {
            style.addImage(CHEVRON_ICON_ID, buildChevronBitmap(context, accentColorHex))
        }
        val layer =
            SymbolLayer(CHEVRON_LAYER_ID, TrackRenderer.TRIP_SOURCE_ID).withProperties(
                iconImage(CHEVRON_ICON_ID),
                iconSize(1f),
                iconAllowOverlap(true),
                iconIgnorePlacement(true),
                symbolPlacement(SYMBOL_PLACEMENT_LINE),
                symbolSpacing(CHEVRON_SPACING_PX),
                iconRotationAlignment(ICON_ROTATION_ALIGNMENT_MAP),
            )
        addAnchored(style, layer, aboveRoads)
    }

    /** Adds the dashed flow layer and, unless reduced motion is on, starts the [ValueAnimator] scrolling its dasharray. */
    private fun addAnimatedLayer(
        context: Context,
        style: Style,
        mode: DirectionDisplay,
        accentColorHex: String,
        aboveRoads: Boolean,
    ): ValueAnimator? {
        val phases = DirectionAnimation.dashPhases(ANIMATION_PHASE_STEPS, DASH_LENGTH, GAP_LENGTH)
        val layer =
            LineLayer(ANIMATED_LAYER_ID, TrackRenderer.TRIP_SOURCE_ID).withProperties(
                // White flow over the accent-colored base line — same color would be invisible.
                lineColor("#FFFFFF"),
                lineWidth(ANIMATED_LINE_WIDTH_DP),
                lineOpacity(ANIMATED_LINE_OPACITY),
                lineCap(LINE_CAP_BUTT),
                lineDasharray(phases.first().toTypedArray()),
            )
        addAnchored(style, layer, aboveRoads)
        if (!DirectionAnimation.shouldAnimate(mode, isReducedMotion(context))) return null
        return ValueAnimator.ofInt(0, phases.size).apply {
            duration = ANIMATION_DURATION_MS
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener { animator ->
                val phase = phases[(animator.animatedValue as Int) % phases.size]
                layer.setProperties(lineDasharray(phase.toTypedArray()))
            }
            start()
        }
    }

    private fun isReducedMotion(context: Context): Boolean =
        runCatching {
            SystemSettings.Global.getFloat(context.contentResolver, SystemSettings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
        }.getOrDefault(false)

    /**
     * Draws a small "›" chevron pointing RIGHT: MapLibre's line placement aligns the icon's
     * X axis with the travel direction, so "right" in icon space means "forward" on the track.
     */
    private fun buildChevronBitmap(
        context: Context,
        accentColorHex: String,
    ): Bitmap {
        val size = (CHEVRON_SIZE_DP * context.resources.displayMetrics.density).toInt().coerceAtLeast(1)
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val strokeWidth = size * 0.14f
        val path =
            Path().apply {
                val left = size * 0.30f
                val right = size * 0.72f
                val midY = size / 2f
                val spread = size * 0.30f
                moveTo(left, midY - spread)
                lineTo(right, midY)
                lineTo(left, midY + spread)
            }
        // White glyph on a dark halo: the chevron sits ON the accent-colored line, so drawing it
        // in the accent color (as the API's accentColorHex suggests) makes it invisible.
        val halo =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                this.strokeWidth = strokeWidth * 1.8f
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
                color = Color.argb(110, 0, 0, 0)
            }
        val chevron =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                this.strokeWidth = strokeWidth
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
                color = Color.WHITE
            }
        canvas.drawPath(path, halo)
        canvas.drawPath(path, chevron)
        return bitmap
    }

    /**
     * Same anchor logic as [TrackRenderer]; duplicated locally since that helper is internal there
     * (same module, but kept as its own copy rather than reused, matching this file's existing
     * style). Also brings the waypoint pins back to front afterward, like
     * [TrackRenderer.addAnchored] — see [TrackRenderer.afterTrackLayersChanged]'s doc.
     */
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
        TrackRenderer.afterTrackLayersChanged(style)
    }
}
