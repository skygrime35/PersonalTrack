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
 * Draws the global map's SPEED heatmap mode: one mini-LineString per consecutive point pair,
 * colored green (slow) to red (fast) via [SpeedColorScale]. Pure math lives in
 * [SpeedTrackCalculator]; this object only turns that into MapLibre Source/Layer objects — same
 * split as [TrackRenderer] vs [LayerAnchor], and equally exempt from JVM unit tests (see
 * [TrackRenderer]'s class doc). Callers pass already-computed [SpeedTrackCalculator.SpeedSegment]s
 * rather than raw tracks so a caller that also needs the segments for something else (the global
 * map's on-screen legend bounds) isn't forced to pay [SpeedTrackCalculator.speedSegments]'s O(n)
 * walk a second time here.
 */
object SpeedTrackRenderer {
    private const val SPEED_SOURCE_ID = "track-speed-source"
    private const val SPEED_LAYER_ID = "track-speed-layer"
    private const val SPEED_PROPERTY = "speed"
    private const val SPEED_LINE_WIDTH_DP = 4f

    /**
     * Tile-buffer size in pixels for [SPEED_SOURCE_ID], drastically below the GeoJsonSource default
     * of 128px. That default exists so large continuous features (roads, admin polygons) render
     * seamlessly across a tile boundary; every feature here is instead an isolated 2-point
     * LineString [SPEED_LINE_WIDTH_DP] (4dp) wide with a round line cap that overshoots the segment
     * end by roughly half the line width (~2px) — 16px covers that overshoot plus anti-aliasing
     * margin with room to spare. The buffer directly controls how often a feature near a tile edge
     * gets duplicated into the neighboring tile (duplication rate is roughly proportional to
     * buffer/extent, extent being the fixed 4096-unit tile grid): shrinking it from 128 to 16 cuts
     * that duplication rate ~8x, at every one of [SPEED_SOURCE_MAX_ZOOM]'s zoom levels.
     */
    private const val SPEED_SOURCE_BUFFER_PX = 16

    /**
     * Tiling maxzoom for [SPEED_SOURCE_ID], down from the GeoJsonSource default of 18. Beyond this,
     * MapLibre keeps rendering by over-zooming the z14 tile (GPU-scaling its already-exact
     * geometry) instead of generating new, more-subdivided tiles — free for line data, since
     * `withTolerance(0f)` (below) already means no simplification is lost at the capped zoom. A
     * geographic area's tile count roughly quadruples per zoom level, so z15-18 alone would
     * otherwise account for the large majority of tiles generated across the whole 0-18 pyramid;
     * capping at 14 removes that tail entirely instead of only shrinking it.
     */
    private const val SPEED_SOURCE_MAX_ZOOM = 14

    /**
     * Coordinates are rounded to 6 decimal places (~11cm at the equator) before being handed to
     * MapLibre's Gson-backed [FeatureCollection.toJson] — comfortably below any smartphone's GPS
     * horizontal accuracy (typically 3-5m), so this never changes what's visible, only how many
     * digits the JSON serializer/native parser have to churn through across tens of thousands of
     * features.
     */
    private const val COORDINATE_ROUNDING_FACTOR = 1_000_000.0

    /**
     * Adds the SPEED track layer. [bounds] must be the same value handed to the on-screen legend
     * (see [SpeedColorScale.bounds]) — the ramp and the legend share one source of truth so a
     * given color always means the same speed in both places.
     */
    fun addSpeedTracks(
        style: Style,
        segments: List<SpeedTrackCalculator.SpeedSegment>,
        bounds: SpeedColorScale.Bounds,
        aboveRoads: Boolean = true,
    ) {
        val options =
            GeoJsonOptions()
                // Tolerance 0: the default per-tile simplification (0.375) collapses these tiny
                // two-point features at low zoom levels, making the whole speed track vanish when
                // zooming out.
                .withTolerance(0f)
                .withBuffer(SPEED_SOURCE_BUFFER_PX)
                .withMaxZoom(SPEED_SOURCE_MAX_ZOOM)
        val source = GeoJsonSource(SPEED_SOURCE_ID, speedFeatureCollection(segments), options)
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
        segments: List<SpeedTrackCalculator.SpeedSegment>,
        bounds: SpeedColorScale.Bounds,
        aboveRoads: Boolean = true,
    ) {
        val existing = style.getSourceAs<GeoJsonSource>(SPEED_SOURCE_ID)
        if (existing != null) {
            existing.setGeoJson(speedFeatureCollection(segments))
        } else {
            addSpeedTracks(style, segments, bounds, aboveRoads)
        }
    }

    fun remove(style: Style) {
        style.removeLayer(SPEED_LAYER_ID)
        style.removeSource(SPEED_SOURCE_ID)
    }

    private fun speedFeatureCollection(segments: List<SpeedTrackCalculator.SpeedSegment>): FeatureCollection {
        val features =
            segments.map { segment ->
                val line =
                    LineString.fromLngLats(
                        listOf(
                            Point.fromLngLat(round6(segment.fromLon), round6(segment.fromLat)),
                            Point.fromLngLat(round6(segment.toLon), round6(segment.toLat)),
                        ),
                    )
                Feature.fromGeometry(line).also { it.addNumberProperty(SPEED_PROPERTY, segment.speedMps) }
            }
        return FeatureCollection.fromFeatures(features)
    }

    private fun round6(value: Double): Double = (value * COORDINATE_ROUNDING_FACTOR).roundToLong() / COORDINATE_ROUNDING_FACTOR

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
