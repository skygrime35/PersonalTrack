package com.personaltrack.map

import org.maplibre.android.maps.Style

/**
 * Draws the global map's ALTITUDE heatmap mode: one mini-LineString per consecutive point pair,
 * colored by elevation. Same split as [SpeedTrackRenderer]: the actual Source/Layer tuning
 * (tolerance, buffer, maxzoom, coordinate rounding, cooked-in ramp) lives once in
 * [GradientTrackRenderer], this object is a thin facade owning only this mode's ids/property key.
 * Deliberately takes [stops]/[boundsMin]/[boundsMax] as primitives rather than referencing an
 * altitude color-scale type directly, so this facade has no compile-time dependency on whichever
 * object computes that ramp (created separately) — the caller (global map screen) wires the two
 * together. Equally exempt from JVM unit tests as [TrackRenderer]/[SpeedTrackRenderer] (see
 * [TrackRenderer]'s class doc).
 */
object AltitudeTrackRenderer {
    private const val ALTITUDE_SOURCE_ID = "track-altitude-source"
    private const val ALTITUDE_LAYER_ID = "track-altitude-layer"
    private const val ALTITUDE_PROPERTY = "altitude"

    /**
     * Adds or incrementally refreshes the ALTITUDE source (called as the active trip grows); adds
     * it first if missing. [stops] are value/color pairs already resolved onto [boundsMin]/
     * [boundsMax] by the caller — this facade never interprets fractions itself, matching
     * [GradientTrackRenderer.Spec.stops]'s absolute-value contract.
     */
    fun update(
        style: Style,
        segments: List<GradientTrackRenderer.Segment>,
        stops: List<Pair<Float, String>>,
        boundsMin: Double,
        boundsMax: Double,
        aboveRoads: Boolean = true,
    ) {
        GradientTrackRenderer.update(style, spec(stops), segments, aboveRoads)
    }

    fun remove(style: Style) {
        GradientTrackRenderer.remove(style, spec(emptyList()))
    }

    /** [stops] is already fully resolved by the caller — wrapped rather than mapped again lazily. */
    private fun spec(stops: List<Pair<Float, String>>): GradientTrackRenderer.Spec =
        GradientTrackRenderer.Spec(
            sourceId = ALTITUDE_SOURCE_ID,
            layerId = ALTITUDE_LAYER_ID,
            propertyKey = ALTITUDE_PROPERTY,
            stops = { stops },
        )
}

/** One ALTITUDE pair as the gradient renderer draws it, a long join dashed ([DashedJoins]). */
fun AltitudeTrackCalculator.AltitudeSegment.toGradientSegment(): GradientTrackRenderer.Segment =
    GradientTrackRenderer.Segment(fromLat, fromLon, toLat, toLon, altitudeM, dashedJoin, via)
