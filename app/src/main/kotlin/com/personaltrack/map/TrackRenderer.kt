package com.personaltrack.map

import com.personaltrack.data.db.TrackPointEntity
import com.personaltrack.ui.map.WaypointMarkerRenderer
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression.exponential
import org.maplibre.android.style.expressions.Expression.get
import org.maplibre.android.style.expressions.Expression.heatmapDensity
import org.maplibre.android.style.expressions.Expression.interpolate
import org.maplibre.android.style.expressions.Expression.linear
import org.maplibre.android.style.expressions.Expression.literal
import org.maplibre.android.style.expressions.Expression.rgba
import org.maplibre.android.style.expressions.Expression.stop
import org.maplibre.android.style.expressions.Expression.zoom
import org.maplibre.android.style.layers.HeatmapLayer
import org.maplibre.android.style.layers.Layer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property.LINE_CAP_ROUND
import org.maplibre.android.style.layers.Property.LINE_JOIN_ROUND
import org.maplibre.android.style.layers.PropertyFactory.heatmapColor
import org.maplibre.android.style.layers.PropertyFactory.heatmapIntensity
import org.maplibre.android.style.layers.PropertyFactory.heatmapRadius
import org.maplibre.android.style.layers.PropertyFactory.heatmapWeight
import org.maplibre.android.style.layers.PropertyFactory.lineCap
import org.maplibre.android.style.layers.PropertyFactory.lineColor
import org.maplibre.android.style.layers.PropertyFactory.lineJoin
import org.maplibre.android.style.layers.PropertyFactory.lineOpacity
import org.maplibre.android.style.layers.PropertyFactory.lineWidth
import org.maplibre.android.style.layers.PropertyValue
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point

/**
 * Draws track data on a loaded [Style]. Pure rendering: callers (record/history/global-map
 * screens) already know which trips/points/period to show — this object never touches Room.
 *
 * Every function here allocates real MapLibre native objects (Source/Layer), so — unlike
 * [OfflineAreaManager]'s pure math — none of it is unit-testable outside a real MapLibre engine;
 * it is exercised by the emulator E2E pass (wave 10), not by JVM unit tests.
 */
object TrackRenderer {
    /**
     * A single fix as the renderer needs it: no DB/entity coupling. [ts]/[speedMps] are optional —
     * only [SpeedTrackRenderer] (SPEED heatmap mode) needs them, to derive a per-pair speed via
     * [com.personaltrack.stats.SpeedEngine.plausibleSpeedBetween]; [altitude] is consumed by the
     * ALTITUDE heatmap mode (see `AltitudeTrackRenderer`/`AltitudeTrackCalculator`) and the
     * terrain-3D GeoJSON serializer; every other mode ignores all three. [bearingDeg] is the direction
     * of travel at the point (the smoothed heading on a smoothed track): when both ends of a pair carry
     * one, [continuousLineOf] draws a curve between them instead of a chord ([TrackCurves]).
     */
    data class TrackPoint(
        val lat: Double,
        val lon: Double,
        val segment: Int = 0,
        val ts: Long? = null,
        val speedMps: Float? = null,
        val altitude: Double? = null,
        val bearingDeg: Float? = null,
    )

    /** Shared with [DirectionRenderer], which draws chevrons/flow on this same source — never its own geometry. */
    const val TRIP_SOURCE_ID = "track-trip-source"
    private const val TRIP_LAYER_ID = "track-trip-layer"
    private const val OVERLAY_SOURCE_ID = "track-overlay-source"
    private const val OVERLAY_LAYER_ID = "track-overlay-layer"
    private const val HEATMAP_SOURCE_ID = "track-heatmap-source"
    private const val HEATMAP_LAYER_ID = "track-heatmap-layer"
    private const val COLORED_SOURCE_ID = "track-colored-source"
    private const val COLORED_LAYER_ID = "track-colored-layer"

// Intensity compensates density pile-up when zooming out — ratios track the inverse ground-radius
// ratio between the radius stops; z16 stays at 1 so the zoomed-in look is unchanged.
    private const val HEATMAP_INTENSITY_Z0 = 0.03f
    private const val HEATMAP_INTENSITY_Z9 = 0.06f
    private const val HEATMAP_INTENSITY_Z13 = 0.35f
    private const val HEATMAP_INTENSITY_Z16 = 1f

    private const val TRIP_ID_PROPERTY = "tripId"
    private const val COLOR_PROPERTY = "color"
    private const val COLORED_LINE_WIDTH_DP = 4f

    /** Vivid, semi-transparent overlay color: repeated passes over the same street compound visually (Strava-style). */
    const val DEFAULT_OVERLAY_COLOR = "#FF6B00"

    /** CLASSIC heatmap mode: a plain, fully-opaque red line, no blending/shading. */
    const val CLASSIC_COLOR = "#E53935"
    private const val OVERLAY_LINE_OPACITY = 0.25f
    private const val TRIP_LINE_WIDTH_DP = 4f
    private const val OVERLAY_LINE_WIDTH_DP = 3f

    // --- single trip (live or history detail) ---

    /**
     * Adds the trip polyline: one continuous line, `segment` breaks joined (see [continuousLineOf]),
     * the long joins in a dashed twin layer ([DashedJoinLayers]). [opacity]/[widthDp] default to the
     * plain, fully-opaque look every pre-existing call site relied on.
     */
    fun addTripTrack(
        style: Style,
        points: List<TrackPoint>,
        accentColorHex: String,
        aboveRoads: Boolean = true,
        opacity: Float = 1f,
        widthDp: Float = TRIP_LINE_WIDTH_DP,
    ) {
        val source = GeoJsonSource(TRIP_SOURCE_ID, tripFeatureCollection(points))
        style.addSource(source)
        addAnchored(style, tripLayer(accentColorHex, opacity, widthDp), aboveRoads)
        addAnchored(style, DashedJoinLayers.twin(TRIP_LAYER_ID, TRIP_SOURCE_ID, *linePaint(accentColorHex, widthDp, opacity)), aboveRoads)
    }

    /**
     * Incrementally refreshes the live trip source (called as new fixes arrive), adding whichever of
     * the source/layer pair is missing. If both already exist, [accentColorHex]/[opacity]/[widthDp]
     * are re-applied to the existing layer via `setProperties` — but only when they actually changed
     * since the last call (see [updateTrackLayer]'s memoization).
     *
     * Presence is decided per object, not from the source alone: MapLibre refuses to remove a source
     * any layer still references, and [DirectionRenderer]'s chevron/flow layers bind to
     * [TRIP_SOURCE_ID] — so [clear] can leave a source behind whose line layer is gone. Treating
     * "source present" as "already drawn" made that half-state permanent: the trip line could then
     * only ever come back with a brand-new [Style].
     */
    fun updateTripTrack(
        style: Style,
        points: List<TrackPoint>,
        accentColorHex: String = DEFAULT_OVERLAY_COLOR,
        aboveRoads: Boolean = true,
        opacity: Float = 1f,
        widthDp: Float = TRIP_LINE_WIDTH_DP,
    ) {
        updateTrackLayer<LineLayer>(
            style = style,
            sourceId = TRIP_SOURCE_ID,
            layerId = TRIP_LAYER_ID,
            aboveRoads = aboveRoads,
            geoJson = { tripFeatureCollection(points) },
            addFresh = { addTripTrack(style, points, accentColorHex, aboveRoads, opacity, widthDp) },
            buildLayer = { tripLayer(accentColorHex, opacity, widthDp) },
            props = LineProps(accentColorHex, widthDp, opacity),
            joinLayer = { DashedJoinLayers.twin(TRIP_LAYER_ID, TRIP_SOURCE_ID, *linePaint(accentColorHex, widthDp, opacity)) },
        )
    }

    /**
     * Removes the trip line and its source. The source removal is best-effort by MapLibre's own
     * contract: it is refused while any layer still reads [TRIP_SOURCE_ID] (see
     * [DirectionRenderer]), which is exactly why [updateTripTrack] re-checks the layer rather than
     * trusting the source's absence.
     */
    fun removeTripTrack(style: Style) {
        style.removeLayer(DashedJoinLayers.idOf(TRIP_LAYER_ID))
        style.removeLayer(TRIP_LAYER_ID)
        style.removeSource(TRIP_SOURCE_ID)
    }

    private fun tripLayer(
        accentColorHex: String,
        opacity: Float,
        widthDp: Float,
    ): LineLayer =
        LineLayer(TRIP_LAYER_ID, TRIP_SOURCE_ID)
            .withProperties(*linePaint(accentColorHex, widthDp, opacity), lineCap(LINE_CAP_ROUND), lineJoin(LINE_JOIN_ROUND))
            .withFilter(DashedJoinLayers.solidFilter())

    /**
     * Fits the camera to every point, with [paddingPx] on all sides. No-op on an empty list.
     * [bearing]/[tilt] are only applied when both are non-null (the 3D mode entry case); leaving
     * either null keeps every existing call site's flat, unrotated behavior unchanged.
     */
    fun cameraToBounds(
        map: MapLibreMap,
        points: List<TrackPoint>,
        paddingPx: Int = 64,
        bearing: Double? = null,
        tilt: Double? = null,
    ) {
        if (points.isEmpty()) return
        if (points.size == 1) {
            val p = points.first()
            if (bearing != null && tilt != null) {
                val position =
                    CameraPosition.Builder()
                        .target(LatLng(p.lat, p.lon))
                        .zoom(DEFAULT_SINGLE_POINT_ZOOM)
                        .bearing(bearing)
                        .tilt(tilt)
                        .build()
                map.easeCamera(CameraUpdateFactory.newCameraPosition(position))
            } else {
                map.easeCamera(CameraUpdateFactory.newLatLngZoom(LatLng(p.lat, p.lon), DEFAULT_SINGLE_POINT_ZOOM))
            }
            return
        }
        val builder = LatLngBounds.Builder()
        points.forEach { builder.include(LatLng(it.lat, it.lon)) }
        val bounds = builder.build()
        val update =
            if (bearing != null && tilt != null) {
                CameraUpdateFactory.newLatLngBounds(bounds, bearing, tilt, paddingPx)
            } else {
                CameraUpdateFactory.newLatLngBounds(bounds, paddingPx)
            }
        map.easeCamera(update)
    }

    // --- global map: overlaid traces mode ---

    /**
     * Semi-transparent line per trip; overlapping trips visually reinforce each other (Strava "all
     * activities" look) at the default [opacity]. CLASSIC heatmap mode overrides [colorHex]/
     * [opacity]/[widthDp] (see [CLASSIC_COLOR]) to render a single plain, opaque line instead.
     */
    fun addAllTracksOverlay(
        style: Style,
        tracksByTrip: Map<Long, List<TrackPoint>>,
        aboveRoads: Boolean,
        colorHex: String = DEFAULT_OVERLAY_COLOR,
        opacity: Float = OVERLAY_LINE_OPACITY,
        widthDp: Float = OVERLAY_LINE_WIDTH_DP,
    ) {
        val source = GeoJsonSource(OVERLAY_SOURCE_ID, overlayFeatureCollection(tracksByTrip))
        style.addSource(source)
        addAnchored(style, overlayLayer(colorHex, opacity, widthDp), aboveRoads)
        addAnchored(style, DashedJoinLayers.twin(OVERLAY_LAYER_ID, OVERLAY_SOURCE_ID, *linePaint(colorHex, widthDp, opacity)), aboveRoads)
    }

    /**
     * Incrementally refreshes the traces overlay (called as the active trip grows, or the period
     * filter/completed trips change); adds it first if missing. Avoids the clear+rebuild every
     * screen using this data would otherwise pay on every live fix. Adds back whichever of the
     * source/layer pair is missing (same per-object presence check as [updateTripTrack], see its
     * doc); when both exist, [colorHex]/[opacity]/[widthDp] are re-applied to the existing layer via
     * `setProperties` only when they changed since the last call (see [updateTrackLayer]).
     */
    fun updateAllTracksOverlay(
        style: Style,
        tracksByTrip: Map<Long, List<TrackPoint>>,
        aboveRoads: Boolean,
        colorHex: String = DEFAULT_OVERLAY_COLOR,
        opacity: Float = OVERLAY_LINE_OPACITY,
        widthDp: Float = OVERLAY_LINE_WIDTH_DP,
    ) {
        updateTrackLayer<LineLayer>(
            style = style,
            sourceId = OVERLAY_SOURCE_ID,
            layerId = OVERLAY_LAYER_ID,
            aboveRoads = aboveRoads,
            geoJson = { overlayFeatureCollection(tracksByTrip) },
            addFresh = { addAllTracksOverlay(style, tracksByTrip, aboveRoads, colorHex, opacity, widthDp) },
            buildLayer = { overlayLayer(colorHex, opacity, widthDp) },
            props = LineProps(colorHex, widthDp, opacity),
            joinLayer = { DashedJoinLayers.twin(OVERLAY_LAYER_ID, OVERLAY_SOURCE_ID, *linePaint(colorHex, widthDp, opacity)) },
        )
    }

    fun removeAllTracksOverlay(style: Style) {
        style.removeLayer(DashedJoinLayers.idOf(OVERLAY_LAYER_ID))
        style.removeLayer(OVERLAY_LAYER_ID)
        style.removeSource(OVERLAY_SOURCE_ID)
    }

    private fun overlayLayer(
        colorHex: String,
        opacity: Float,
        widthDp: Float,
    ): LineLayer =
        LineLayer(OVERLAY_LAYER_ID, OVERLAY_SOURCE_ID)
            .withProperties(*linePaint(colorHex, widthDp, opacity), lineCap(LINE_CAP_ROUND), lineJoin(LINE_JOIN_ROUND))
            .withFilter(DashedJoinLayers.solidFilter())

    // --- multi-trip preview: one distinct color per trip ---

    /**
     * One LineString per trip, each carrying its own [colors] entry as a `color` GeoJSON property
     * consumed by the layer's `lineColor(get("color"))` expression — unlike [addAllTracksOverlay],
     * which paints every trip the same [colorHex][addAllTracksOverlay]. Built for
     * [com.personaltrack.ui.history.MergePreviewScreen]'s selection preview, where each candidate
     * trip needs to stay visually distinguishable before the merge is confirmed. A trip missing
     * from [colors] falls back to [DEFAULT_OVERLAY_COLOR].
     */
    fun addColoredTracks(
        style: Style,
        tracks: Map<Long, List<TrackPoint>>,
        colors: Map<Long, String>,
        aboveRoads: Boolean = true,
        widthDp: Float = COLORED_LINE_WIDTH_DP,
    ) {
        val source = GeoJsonSource(COLORED_SOURCE_ID, coloredFeatureCollection(tracks, colors))
        style.addSource(source)
        addAnchored(style, coloredLayer(widthDp), aboveRoads)
        addAnchored(
            style,
            DashedJoinLayers.twin(COLORED_LAYER_ID, COLORED_SOURCE_ID, lineColor(get(COLOR_PROPERTY)), lineWidth(widthDp)),
            aboveRoads,
        )
    }

    fun removeColoredTracks(style: Style) {
        style.removeLayer(DashedJoinLayers.idOf(COLORED_LAYER_ID))
        style.removeLayer(COLORED_LAYER_ID)
        style.removeSource(COLORED_SOURCE_ID)
    }

    private fun coloredLayer(widthDp: Float): LineLayer =
        LineLayer(COLORED_LAYER_ID, COLORED_SOURCE_ID)
            .withProperties(lineColor(get(COLOR_PROPERTY)), lineWidth(widthDp), lineCap(LINE_CAP_ROUND), lineJoin(LINE_JOIN_ROUND))
            .withFilter(DashedJoinLayers.solidFilter())

    private fun coloredFeatureCollection(
        tracks: Map<Long, List<TrackPoint>>,
        colors: Map<Long, String>,
    ): FeatureCollection =
        tripsFeatureCollection(tracks) { feature, tripId ->
            feature.addStringProperty(COLOR_PROPERTY, colors[tripId] ?: DEFAULT_OVERLAY_COLOR)
        }

    // --- global map: heatmap halo mode ---

    /**
     * Density halo over every recorded fix. Weight is left uniform per point on purpose: density
     * already comes from how many fixes overlap in an area (frequently visited streets accumulate
     * more points than a passed-through-once alley), which is exactly what a heatmap layer sums.
     */
    fun addHeatmapHalo(
        style: Style,
        allPoints: List<TrackPoint>,
        aboveRoads: Boolean = true,
    ) {
        val source = GeoJsonSource(HEATMAP_SOURCE_ID, heatmapFeatureCollection(allPoints))
        style.addSource(source)
        addAnchored(style, heatmapLayer(), aboveRoads)
    }

    private fun heatmapLayer(): HeatmapLayer =
        HeatmapLayer(HEATMAP_LAYER_ID, HEATMAP_SOURCE_ID).withProperties(
            heatmapWeight(literal(1f)),
            heatmapRadius(
                interpolate(
                    exponential(1.5f),
                    zoom(),
                    stop(0, literal(2f)),
                    stop(9, literal(4f)),
                    stop(13, literal(12f)),
                    stop(16, literal(24f)),
                ),
            ),
            // rgba()'s alpha is 0..1 (not 0..255): an out-of-range 'a' makes the native side
            // reject the whole heatmap-color property silently (logcat-only Mbgl error) and
            // fall back to MapLibre's default ramp — which is what shipped until this fix.
            heatmapColor(
                interpolate(
                    linear(),
                    heatmapDensity(),
                    stop(0.0, rgba(0, 0, 255, 0f)),
                    stop(0.25, rgba(0, 0, 255, 0.78f)),
                    stop(0.5, rgba(0, 220, 0, 0.78f)),
                    stop(0.75, rgba(255, 220, 0, 0.86f)),
                    stop(1.0, rgba(255, 0, 0, 1f)),
                ),
            ),
            // Intensity compensates density pile-up when zooming out — ratios track the inverse
            // ground-radius ratio between the radius stops; z16 stays at 1 so the zoomed-in look
            // is unchanged.
            heatmapIntensity(
                interpolate(
                    exponential(1.5f),
                    zoom(),
                    stop(0, literal(HEATMAP_INTENSITY_Z0)),
                    stop(9, literal(HEATMAP_INTENSITY_Z9)),
                    stop(13, literal(HEATMAP_INTENSITY_Z13)),
                    stop(16, literal(HEATMAP_INTENSITY_Z16)),
                ),
            ),
        )

    /**
     * Incrementally refreshes the heatmap source (called as the active trip grows), adding back
     * whichever of the source/layer pair is missing. Same rationale as [updateAllTracksOverlay]. The
     * heatmap layer has no per-call mutable paint props (its look is entirely zoom-driven, baked in
     * at [heatmapLayer]), so unlike the trip/overlay lines this never calls `setProperties` again
     * once added — the reference case [updateTrackLayer]'s memoization is modeled on.
     */
    fun updateHeatmapHalo(
        style: Style,
        allPoints: List<TrackPoint>,
        aboveRoads: Boolean = true,
    ) {
        updateTrackLayer<HeatmapLayer>(
            style = style,
            sourceId = HEATMAP_SOURCE_ID,
            layerId = HEATMAP_LAYER_ID,
            aboveRoads = aboveRoads,
            geoJson = { heatmapFeatureCollection(allPoints) },
            addFresh = { addHeatmapHalo(style, allPoints, aboveRoads) },
            buildLayer = { heatmapLayer() },
        )
    }

    fun removeHeatmapHalo(style: Style) {
        style.removeLayer(HEATMAP_LAYER_ID)
        style.removeSource(HEATMAP_SOURCE_ID)
    }

    /** Removes every layer/source this object may have added, regardless of which modes were active. */
    fun clear(style: Style) {
        removeTripTrack(style)
        removeAllTracksOverlay(style)
        removeHeatmapHalo(style)
        removeColoredTracks(style)
        SpeedTrackRenderer.remove(style)
        AltitudeTrackRenderer.remove(style)
    }

    // --- shared helpers ---

    /** A line layer's mutable per-call paint props (trip line and traces overlay both carry these). */
    private data class LineProps(val colorHex: String, val widthDp: Float, val opacity: Float)

    /** The last [LineProps] applied per source id, so an unchanged call skips `setProperties`. */
    private val lastAppliedLineProps = mutableMapOf<String, LineProps>()

    /**
     * Shared add-or-refresh cascade behind [updateTripTrack]/[updateAllTracksOverlay]/
     * [updateHeatmapHalo]: when [sourceId]'s source is missing, [addFresh] (one of this object's own
     * `add*` functions) rebuilds source and layer from scratch; when the source survives but
     * [layerId]'s layer doesn't — see [updateTripTrack]'s doc for why that split state exists — only
     * the layer is rebuilt via [buildLayer], through [addAnchored]; otherwise the source's GeoJson is
     * refreshed in place and, when [props] is given, it is re-applied to the layer and its dashed-join
     * twin only if it differs from the last value applied to [sourceId] (memoized in
     * [lastAppliedLineProps]). [props] stays null for [updateHeatmapHalo] (no mutable per-call paint
     * props to begin with), which is exactly that layer's original never-reapply behavior. A line layer
     * passes [joinLayer], its dashed-join twin ([DashedJoinLayers]), re-added whenever missing.
     */
    private inline fun <reified L : Layer> updateTrackLayer(
        style: Style,
        sourceId: String,
        layerId: String,
        aboveRoads: Boolean,
        geoJson: () -> FeatureCollection,
        addFresh: () -> Unit,
        buildLayer: () -> L,
        props: LineProps? = null,
        noinline joinLayer: (() -> LineLayer)? = null,
    ) {
        val source = style.getSourceAs<GeoJsonSource>(sourceId)
        if (source == null) {
            // A layer whose source is gone draws nothing, and would make addFresh's addLayer throw
            // on the duplicate id — drop it so the pair is rebuilt from scratch.
            style.removeLayer(layerId)
            addFresh()
            if (props != null) lastAppliedLineProps[sourceId] = props
            return
        }
        source.setGeoJson(geoJson())
        val joinLayerId = DashedJoinLayers.idOf(layerId)
        if (style.getLayerAs<L>(layerId) == null) {
            style.removeLayer(joinLayerId)
            addAnchored(style, buildLayer(), aboveRoads)
            if (props != null) lastAppliedLineProps[sourceId] = props
        } else if (props != null && lastAppliedLineProps[sourceId] != props) {
            style.getLayer(layerId)?.setProperties(*linePaint(props.colorHex, props.widthDp, props.opacity))
            style.getLayer(joinLayerId)?.setProperties(*linePaint(props.colorHex, props.widthDp, props.opacity))
            lastAppliedLineProps[sourceId] = props
        }
        if (joinLayer != null && style.getLayer(joinLayerId) == null) addAnchored(style, joinLayer(), aboveRoads)
    }

    private fun tripFeatureCollection(points: List<TrackPoint>): FeatureCollection = FeatureCollection.fromFeatures(tripFeaturesOf(points))

    private fun overlayFeatureCollection(tracksByTrip: Map<Long, List<TrackPoint>>): FeatureCollection =
        tripsFeatureCollection(tracksByTrip) { feature, tripId -> feature.addNumberProperty(TRIP_ID_PROPERTY, tripId) }

    /** Colour, width and opacity of a line layer, shared by its solid and dashed-join layers. */
    private fun linePaint(
        colorHex: String,
        widthDp: Float,
        opacity: Float,
    ): Array<PropertyValue<*>> = arrayOf(lineColor(colorHex), lineWidth(widthDp), lineOpacity(opacity))

    private fun heatmapFeatureCollection(allPoints: List<TrackPoint>): FeatureCollection =
        FeatureCollection.fromFeatures(allPoints.map { Feature.fromGeometry(Point.fromLngLat(it.lon, it.lat)) })

    /**
     * Inserts [layer] either at the very top of the style (above roads, buildings and labels — the
     * default) or below the road network entirely, per [aboveRoads]. See [LayerAnchor] for the pure
     * anchor-selection logic. Internal (not private): [GradientTrackRenderer] (and, through it,
     * [SpeedTrackRenderer]/`AltitudeTrackRenderer`) and [DirectionRenderer] reuse it for their own
     * layers. Always followed by [afterTrackLayersChanged] so a freshly (re-)added layer never
     * leaves the waypoint pins buried underneath it.
     */
    internal fun addAnchored(
        style: Style,
        layer: Layer,
        aboveRoads: Boolean,
    ) {
        val layerInfos = style.layers.map { it.id to it.kind() }
        when (val anchor = LayerAnchor.choose(layerInfos, aboveRoads)) {
            is LayerAnchor.Anchor.Below -> style.addLayerBelow(layer, anchor.layerId)
            LayerAnchor.Anchor.OnTop -> style.addLayer(layer)
        }
        afterTrackLayersChanged(style)
    }

    /**
     * The single point every place that adds or re-adds a track, direction-chevron or hillshade
     * layer must reach afterward, so waypoint pins ([WaypointMarkerRenderer]) always end up back on
     * top — of tracks (trip/overlay/heatmap/speed/altitude), direction chevrons, hillshade, and the
     * base style alike. Called from [addAnchored] itself (covers every [TrackRenderer] function
     * plus, through it, [GradientTrackRenderer] and [DirectionRenderer]'s own anchored layers) and
     * from [HillshadeRenderer.ensure], which anchors via [LayerAnchor.chooseBase] instead and so
     * doesn't go through [addAnchored]. A plain re-export of [WaypointMarkerRenderer.bringToFront]
     * kept here (rather than called directly from those call sites) so this invariant has exactly
     * one named, documented entry point instead of being an implicit side effect readers have to
     * discover independently at each call site.
     */
    fun afterTrackLayersChanged(style: Style) {
        WaypointMarkerRenderer.bringToFront(style)
    }

    private const val DEFAULT_SINGLE_POINT_ZOOM = 15.0
}

/**
 * Classifies [this] for [LayerAnchor]'s anchor-selection: shared by [TrackRenderer.addAnchored] and
 * [HillshadeRenderer.ensure] (which anchors via [LayerAnchor.chooseBase] instead, but needs the same
 * per-layer [LayerAnchor.Kind] mapping to build its candidate list) — the single definition behind
 * what used to be a private copy in each. Top-level rather than a member of [TrackRenderer] so both
 * can call it unqualified from this same `com.personaltrack.map` package.
 */
internal fun Layer.kind(): LayerAnchor.Kind =
    when (this) {
        is SymbolLayer -> LayerAnchor.Kind.SYMBOL
        is LineLayer -> LayerAnchor.Kind.LINE
        else -> LayerAnchor.Kind.OTHER
    }

/**
 * Bridges a persisted [TrackPointEntity] (Room) into a renderer-only [TrackRenderer.TrackPoint].
 * Shared by every screen that reads points from Room and hands them to this renderer — history
 * detail/merge preview and the global map — replacing three identical private copies each of them
 * used to keep. [ui/record/RecordScreen.kt]'s own copy is a separate, out-of-scope concern and keeps
 * its private version. [TrackPointEntity.ts]/[TrackPointEntity.speedMps]/[TrackPointEntity.altitude]
 * are only consumed by SPEED/ALTITUDE modes and 3D coloring — see [TrackRenderer.TrackPoint]'s own doc.
 */
fun TrackPointEntity.toTrackPoint(): TrackRenderer.TrackPoint =
    TrackRenderer.TrackPoint(
        lat,
        lon,
        segment,
        ts,
        speedMps,
        altitude,
        bearingDeg,
    )

/** [List] counterpart of [toTrackPoint], mapping every point in order. */
fun List<TrackPointEntity>.toTrackPoints(): List<TrackRenderer.TrackPoint> = map { it.toTrackPoint() }
