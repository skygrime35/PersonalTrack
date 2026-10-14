package com.personaltrack.map

/**
 * Pure geometry+altitude math for the ALTITUDE heatmap mode: turns per-trip point lists into
 * per-pair segments carrying a plausible altitude, so a renderer only has to turn the result into
 * MapLibre features. Kept separate from any renderer (which allocates real MapLibre native
 * objects) so this is JVM-testable without a map engine, like [SpeedTrackCalculator].
 */
object AltitudeTrackCalculator {
    /** One consecutive-pair segment with its altitude (meters), ready to become a GeoJSON LineString. */
    data class AltitudeSegment(
        val fromLat: Double,
        val fromLon: Double,
        val toLat: Double,
        val toLon: Double,
        val altitudeM: Double,
        /** The pair is a long `segment` break, drawn dashed ([DashedJoins]). */
        val dashedJoin: Boolean = false,
        /** The curve's vertices between the two ends ([TrackCurves.between]), drawn in the same colour:
         *  empty for a straight pair. */
        val via: List<TrackRenderer.TrackPoint> = emptyList(),
    )

    /**
     * Builds altitude segments for every trip in [tracksByTrip], one per consecutive pair, a `segment`
     * break included so the trip draws continuous (see `continuousLineOf` in TrackGeometry.kt). A pair's value is the average of
     * its two endpoints' altitudes when both are known, the single known altitude when only one
     * is, and the pair is skipped entirely when neither endpoint carries one — unlike
     * [SpeedTrackCalculator], no timestamp is required. Bounded by SPEED mode's
     * [SpeedTrackCalculator.PAIR_THRESHOLD] across the combined set ([ColoredRuns.bounded], runs
     * within [ALTITUDE_BAND_METERS] at first).
     */
    fun altitudeSegments(
        tracksByTrip: Map<Long, List<TrackRenderer.TrackPoint>>,
        pairThreshold: Int = SpeedTrackCalculator.PAIR_THRESHOLD,
    ): List<AltitudeSegment> =
        ColoredRuns.bounded(tracksByTrip.values.map(::pairsForTrip), pairThreshold, ALTITUDE_BAND_METERS).map {
            AltitudeSegment(it.fromLat, it.fromLon, it.toLat, it.toLon, it.value, it.dashed, it.via)
        }

    /** Initial altitude band of a merged run past the pair cap ([ColoredRuns]). */
    const val ALTITUDE_BAND_METERS = 1.0

    private fun pairsForTrip(points: List<TrackRenderer.TrackPoint>): List<ColoredPair> {
        if (points.size < 2) return emptyList()
        val result = mutableListOf<ColoredPair>()
        for (i in 1 until points.size) {
            val prev = points[i - 1]
            val curr = points[i]
            val altitude = pairAltitude(prev.altitude, curr.altitude) ?: continue
            val dashed = DashedJoins.isDashed(prev, curr)
            val via = if (dashed) emptyList() else TrackCurves.between(prev, curr)
            result += ColoredPair(prev.lat, prev.lon, curr.lat, curr.lon, altitude, dashed, via)
        }
        return result
    }

    private fun pairAltitude(
        from: Double?,
        to: Double?,
    ): Double? =
        when {
            from != null && to != null -> (from + to) / 2.0
            from != null -> from
            to != null -> to
            else -> null
        }
}
