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
import kotlin.math.roundToLong
import android.graphics.Color as AndroidColor

/**
 * Generic "per-segment gradient" renderer: draws one mini-LineString per consecutive point pair (its
 * curve vertices included when the pair bends, see [TrackCurves.between]),
 * colored by a single numeric property via a cooked-in `interpolate(linear, get(propertyKey), ...)`
 * ramp. Extracted from the original SPEED-only renderer so the hard-won tuning below (tolerance,
 * buffer, maxzoom, coordinate rounding) lives at exactly one place, shared by every gradient mode
 * (SPEED, ALTITUDE, ...) instead of being re-derived per mode. Callers are thin per-mode facades —
 * see [SpeedTrackRenderer] and `AltitudeTrackRenderer` — that own their own ids/property key/ramp
 * and translate their own segment types into [Segment]/[Spec] here. Like [TrackRenderer], this
 * allocates real MapLibre native objects and is exercised by emulator E2E, not JVM unit tests.
 */
object GradientTrackRenderer {
    private const val LINE_WIDTH_DP = 4f

    /**
     * Tile-buffer size in pixels, drastically below the GeoJsonSource default of 128px. That
     * default exists so large continuous features (roads, admin polygons) render seamlessly across
     * a tile boundary; every feature here is instead an isolated 2-point LineString [LINE_WIDTH_DP]
     * (4dp) wide with a round line cap that overshoots the segment end by roughly half the line
     * width (~2px) — 16px covers that overshoot plus anti-aliasing margin with room to spare. The
     * buffer directly controls how often a feature near a tile edge gets duplicated into the
     * neighboring tile (duplication rate is roughly proportional to buffer/extent, extent being the
     * fixed 4096-unit tile grid): shrinking it from 128 to 16 cuts that duplication rate ~8x, at
     * every one of [SOURCE_MAX_ZOOM]'s zoom levels.
     */
    private const val SOURCE_BUFFER_PX = 16

    /**
     * Tiling maxzoom, down from the GeoJsonSource default of 18. Beyond this, MapLibre keeps
     * rendering by over-zooming the z14 tile (GPU-scaling its already-exact geometry) instead of
     * generating new, more-subdivided tiles — free for line data, since `withTolerance(0f)` (below)
     * already means no simplification is lost at the capped zoom. A geographic area's tile count
     * roughly quadruples per zoom level, so z15-18 alone would otherwise account for the large
     * majority of tiles generated across the whole 0-18 pyramid; capping at 14 removes that tail
     * entirely instead of only shrinking it.
     */
    private const val SOURCE_MAX_ZOOM = 14

    /**
     * Coordinates are rounded to 6 decimal places (~11cm at the equator) before being handed to
     * MapLibre's Gson-backed [FeatureCollection.toJson] — comfortably below any smartphone's GPS
     * horizontal accuracy (typically 3-5m), so this never changes what's visible, only how many
     * digits the JSON serializer/native parser have to churn through across tens of thousands of
     * features.
     */
    private const val COORDINATE_ROUNDING_FACTOR = 1_000_000.0

    /**
     * One mode's identity: source/layer ids, the GeoJSON property carrying the gradient value, and
     * its color ramp. [stops] is a supplier rather than a plain list: [colorExpression] is the only
     * reader, and it only runs on the `add` path (a brand-new layer, or one whose source survived
     * but whose layer didn't) — [update]'s far more common "just refresh the GeoJson" path never
     * touches it, so a caller that recomputes its stops from scratch on every call (see
     * [SpeedTrackRenderer]) does that work only when it will actually be used.
     */
    data class Spec(
        val sourceId: String,
        val layerId: String,
        val propertyKey: String,
        val stops: () -> List<Pair<Float, String>>,
    )

    /** A single rendered mini-segment: two endpoints plus the numeric value driving [Spec.stops]. */
    data class Segment(
        val fromLat: Double,
        val fromLon: Double,
        val toLat: Double,
        val toLon: Double,
        val value: Double,
        /** Drawn by the dashed-join twin layer instead ([DashedJoinLayers]). */
        val dashedJoin: Boolean = false,
        /** Vertices between the two ends when the pair is drawn as a curve ([TrackCurves.between]). */
        val via: List<TrackRenderer.TrackPoint> = emptyList(),
    )

    /**
     * Adds or incrementally refreshes [spec]'s source (called as the active trip grows); creates
     * source+layer with the cooked-in ramp on first call, then only calls `setGeoJson` afterwards.
     */
    fun update(
        style: Style,
        spec: Spec,
        segments: List<Segment>,
        aboveRoads: Boolean = true,
    ) {
        val existing = style.getSourceAs<GeoJsonSource>(spec.sourceId)
        if (existing != null) {
            existing.setGeoJson(featureCollection(spec, segments))
        } else {
            add(style, spec, segments, aboveRoads)
        }
    }

    fun remove(
        style: Style,
        spec: Spec,
    ) {
        style.removeLayer(DashedJoinLayers.idOf(spec.layerId))
        style.removeLayer(spec.layerId)
        style.removeSource(spec.sourceId)
    }

    private fun add(
        style: Style,
        spec: Spec,
        segments: List<Segment>,
        aboveRoads: Boolean,
    ) {
        val options =
            GeoJsonOptions()
                // Tolerance 0: the default per-tile simplification (0.375) collapses these tiny
                // two-point features at low zoom levels, making the whole gradient track vanish when
                // zooming out.
                .withTolerance(0f)
                .withBuffer(SOURCE_BUFFER_PX)
                .withMaxZoom(SOURCE_MAX_ZOOM)
        val source = GeoJsonSource(spec.sourceId, featureCollection(spec, segments), options)
        style.addSource(source)
        val layer =
            LineLayer(spec.layerId, spec.sourceId).withProperties(
                lineColor(colorExpression(spec)),
                lineWidth(LINE_WIDTH_DP),
                lineCap(LINE_CAP_ROUND),
                lineJoin(LINE_JOIN_ROUND),
            ).withFilter(DashedJoinLayers.solidFilter())
        TrackRenderer.addAnchored(style, layer, aboveRoads)
        val join = DashedJoinLayers.twin(spec.layerId, spec.sourceId, lineColor(colorExpression(spec)), lineWidth(LINE_WIDTH_DP))
        TrackRenderer.addAnchored(style, join, aboveRoads)
    }

    private fun featureCollection(
        spec: Spec,
        segments: List<Segment>,
    ): FeatureCollection {
        val features =
            segments.map { segment ->
                val (fromLon, fromLat) = round6(segment.fromLon) to round6(segment.fromLat)
                val (toLon, toLat) = round6(segment.toLon) to round6(segment.toLat)
                val line =
                    if (segment.dashedJoin) {
                        DashedJoins.dashesOf(fromLon, fromLat, toLon, toLat)
                    } else {
                        val inner = segment.via.map { Point.fromLngLat(round6(it.lon), round6(it.lat)) }
                        LineString.fromLngLats(listOf(Point.fromLngLat(fromLon, fromLat)) + inner + Point.fromLngLat(toLon, toLat))
                    }
                Feature.fromGeometry(line).also {
                    it.addNumberProperty(spec.propertyKey, segment.value)
                    it.addBooleanProperty(DashedJoins.PROPERTY, segment.dashedJoin)
                }
            }
        return FeatureCollection.fromFeatures(features)
    }

    private fun round6(value: Double): Double = (value * COORDINATE_ROUNDING_FACTOR).roundToLong() / COORDINATE_ROUNDING_FACTOR

    /** Builds the `interpolate(linear, get(propertyKey), ...)` ramp from [Spec.stops]. */
    private fun colorExpression(spec: Spec) =
        interpolate(
            linear(),
            get(spec.propertyKey),
            *spec.stops()
                .map { (value, colorHex) -> stop(value, color(AndroidColor.parseColor(colorHex))) }
                .toTypedArray(),
        )
}
