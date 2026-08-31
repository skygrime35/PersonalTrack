package com.personaltrack.map

import org.maplibre.android.maps.Style

/**
 * Draws the global map's SPEED heatmap mode: one mini-LineString per consecutive point pair,
 * colored green (slow) to red (fast) via [SpeedColorScale]. Pure math lives in
 * [SpeedTrackCalculator]; the actual Source/Layer tuning (tolerance, buffer, maxzoom, coordinate
 * rounding, cooked-in ramp) lives once in [GradientTrackRenderer] — this object is a thin facade
 * that translates [SpeedTrackCalculator.SpeedSegment]/[SpeedColorScale.Bounds] into
 * [GradientTrackRenderer.Segment]/[GradientTrackRenderer.Spec] and delegates. Same ids as before
 * this split, so every existing call site (see [com.personaltrack.ui.map.GlobalMapScreen]) is
 * unchanged. Equally exempt from JVM unit tests as [TrackRenderer] (see its class doc).
 */
object SpeedTrackRenderer {
    private const val SPEED_SOURCE_ID = "track-speed-source"
    private const val SPEED_LAYER_ID = "track-speed-layer"
    private const val SPEED_PROPERTY = "speed"

    /**
     * Adds or incrementally refreshes the SPEED source (called as the active trip grows); adds it
     * first if missing. Same rationale as [TrackRenderer.updateAllTracksOverlay]. [bounds] must be
     * the same value handed to the on-screen legend (see [SpeedColorScale.bounds]) — the ramp and
     * the legend share one source of truth so a given color always means the same speed in both
     * places.
     */
    fun updateSpeedTracks(
        style: Style,
        segments: List<SpeedTrackCalculator.SpeedSegment>,
        bounds: SpeedColorScale.Bounds,
        aboveRoads: Boolean = true,
    ) {
        GradientTrackRenderer.update(style, spec(bounds), segments.map { it.toGradientSegment() }, aboveRoads)
    }

    fun remove(style: Style) {
        GradientTrackRenderer.remove(style, spec { emptyList() })
    }

    private fun SpeedTrackCalculator.SpeedSegment.toGradientSegment() =
        GradientTrackRenderer.Segment(fromLat = fromLat, fromLon = fromLon, toLat = toLat, toLon = toLon, value = speedMps)

    /**
     * Builds the SPEED [GradientTrackRenderer.Spec], its stops mapped from [SpeedColorScale.STOPS]
     * onto [bounds] only when [GradientTrackRenderer.Spec.stops] is actually read (the `add` path;
     * see that property's doc) — [updateSpeedTracks] calls this on every refresh, most of which
     * never need the mapped stops at all.
     */
    private fun spec(bounds: SpeedColorScale.Bounds): GradientTrackRenderer.Spec =
        spec {
            SpeedColorScale.STOPS.map { stopSpec ->
                val speedAtStop = bounds.minMps + stopSpec.fraction * (bounds.maxMps - bounds.minMps)
                speedAtStop.toFloat() to stopSpec.colorHex
            }
        }

    private fun spec(stops: () -> List<Pair<Float, String>>): GradientTrackRenderer.Spec =
        GradientTrackRenderer.Spec(
            sourceId = SPEED_SOURCE_ID,
            layerId = SPEED_LAYER_ID,
            propertyKey = SPEED_PROPERTY,
            stops = stops,
        )
}
