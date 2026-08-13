package com.personaltrack.map

import kotlin.math.ceil
import kotlin.math.round

/**
 * Builds the GeoJSON `FeatureCollection` payload fed to the true-3D terrain screen (MapLibre GL JS
 * inside a WebView, see `ui/terrain3d`). Pure Kotlin/JVM — no Android/MapLibre-SDK dependency —
 * so it is plain-JUnit testable, following the same split as [com.personaltrack.data.gpx.GpxWriter].
 *
 * Coordinates are always 2D (lon, lat), never carry altitude: GL JS drapes the LineString on its
 * own terrain DEM, and the device's GPS altitude would drift from that DEM, producing a track that
 * floats above or sinks below the rendered ground. Letting the renderer derive height from the DEM
 * keeps the line glued to the terrain it is drawn over — the altitude coloring below is purely a
 * paint-time signal, carried as a per-feature `alt` property, never as Z geometry.
 *
 * When the trip(s) carry enough altitude spread ([AltitudeColorScale.bounds] is non-null), the
 * collection is split into one 2-point LineString feature per consecutive pair (never crossing a
 * segment or trip boundary) so each pair can carry its own `alt` (average of its two endpoints,
 * rounded to 0.1 m), and a top-level `altScale` foreign member (RFC 7946 §6.1 — ignored by
 * MapLibre) advertises the ramp bounds/stops for `app.js` to build a paint expression and legend
 * from. Otherwise (flat track, too few points, or no altitude data at all) the output is the
 * legacy one-feature-per-segment shape, byte-for-byte.
 */
object TerrainGeoJson {
    /**
     * Beyond this many consecutive-pair segments, thin further before building features: coloring
     * doubles the geometry of the legacy one-feature-per-segment shape for the same point count
     * (one LineString per pair instead of per segment), so it needs its own cap — mirrors
     * [SpeedTrackCalculator.PAIR_THRESHOLD]'s rationale. Lowered from 20_000: the WebView terrain
     * screen was slow to load/parse the untrimmed GeoJSON on mobile hardware once trips got long
     * (the 2-point-per-pair shape can reach several MB above the old threshold).
     */
    const val TERRAIN_PAIR_THRESHOLD = 8_000

    fun featureCollection(
        tracksByTrip: Map<Long, List<TrackRenderer.TrackPoint>>,
        pairThreshold: Int = TERRAIN_PAIR_THRESHOLD,
    ): String {
        val out = StringBuilder()
        featureCollection(tracksByTrip, out, pairThreshold)
        return out.toString()
    }

    fun featureCollection(
        tracksByTrip: Map<Long, List<TrackRenderer.TrackPoint>>,
        out: Appendable,
        pairThreshold: Int = TERRAIN_PAIR_THRESHOLD,
    ) {
        val altitudes = tracksByTrip.values.asSequence().flatten().mapNotNull { it.altitude }.toList()
        val bounds = AltitudeColorScale.bounds(altitudes)
        if (bounds == null) {
            writeLegacy(tracksByTrip, out)
        } else {
            writeColored(tracksByTrip, bounds, pairThreshold, out)
        }
    }

    // ---- Legacy shape: one LineString feature per contiguous same-segment run, no altitude data. ----

    private fun writeLegacy(
        tracksByTrip: Map<Long, List<TrackRenderer.TrackPoint>>,
        out: Appendable,
    ) {
        out.append("{\"type\":\"FeatureCollection\",\"features\":[")
        var wroteFeature = false
        tracksByTrip.forEach { (tripId, points) ->
            groupConsecutiveBySegment(points).forEach { segmentPoints ->
                if (segmentPoints.size < 2) return@forEach
                if (wroteFeature) out.append(",")
                wroteFeature = true
                writeLineStringFeature(tripId, segmentPoints.first().segment, segmentPoints, null, out)
            }
        }
        out.append("]}")
    }

    // ---- Colored shape: altScale foreign member + one 2-point LineString feature per consecutive pair. ----

    private fun writeColored(
        tracksByTrip: Map<Long, List<TrackRenderer.TrackPoint>>,
        bounds: AltitudeColorScale.Bounds,
        pairThreshold: Int,
        out: Appendable,
    ) {
        val groupsByTrip =
            tracksByTrip.mapValues { (_, points) -> groupConsecutiveBySegment(points) }
        val rawPairCount = groupsByTrip.values.sumOf { groups -> groups.sumOf { (it.size - 1).coerceAtLeast(0) } }
        val stride =
            if (rawPairCount > pairThreshold) {
                ceil(rawPairCount.toDouble() / pairThreshold).toInt().coerceAtLeast(2)
            } else {
                1
            }

        out.append("{\"type\":\"FeatureCollection\",\"altScale\":")
        writeAltScale(bounds, out)
        out.append(",\"features\":[")
        var wroteFeature = false
        tracksByTrip.forEach { (tripId, points) ->
            val thinned = if (stride > 1) TrackThinning.thin(points, stride) else points
            groupConsecutiveBySegment(thinned).forEach { segmentPoints ->
                for (i in 1 until segmentPoints.size) {
                    val prev = segmentPoints[i - 1]
                    val curr = segmentPoints[i]
                    if (wroteFeature) out.append(",")
                    wroteFeature = true
                    writeLineStringFeature(tripId, prev.segment, listOf(prev, curr), averageAltitude(prev, curr), out)
                }
            }
        }
        out.append("]}")
    }

    private fun writeAltScale(
        bounds: AltitudeColorScale.Bounds,
        out: Appendable,
    ) {
        out.append("{\"min\":").append(bounds.minM.toString())
            .append(",\"max\":").append(bounds.maxM.toString())
            .append(",\"stops\":[")
        AltitudeColorScale.STOPS.forEachIndexed { index, stop ->
            if (index > 0) out.append(",")
            out.append("[").append(stop.fraction.toString()).append(",\"").append(stop.colorHex).append("\"]")
        }
        out.append("]}")
    }

    private fun averageAltitude(
        prev: TrackRenderer.TrackPoint,
        curr: TrackRenderer.TrackPoint,
    ): Double? {
        val values = listOfNotNull(prev.altitude, curr.altitude)
        if (values.isEmpty()) return null
        val mean = values.sum() / values.size
        return round(mean * 10.0) / 10.0
    }

    private fun writeLineStringFeature(
        tripId: Long,
        segment: Int,
        points: List<TrackRenderer.TrackPoint>,
        alt: Double?,
        out: Appendable,
    ) {
        out.append("{\"type\":\"Feature\",\"properties\":{\"trip\":")
            .append(tripId.toString())
            .append(",\"segment\":")
            .append(segment.toString())
        if (alt != null) {
            out.append(",\"alt\":").append(alt.toString())
        }
        out.append("},\"geometry\":{\"type\":\"LineString\",\"coordinates\":[")
        points.forEachIndexed { index, point ->
            if (index > 0) out.append(",")
            out.append("[").append(point.lon.toString()).append(",").append(point.lat.toString()).append("]")
        }
        out.append("]}}")
    }

    /** One group per contiguous run of equal `segment` — matches [com.personaltrack.data.gpx.GpxWriter]. */
    private fun groupConsecutiveBySegment(points: List<TrackRenderer.TrackPoint>): List<List<TrackRenderer.TrackPoint>> {
        val groups = mutableListOf<MutableList<TrackRenderer.TrackPoint>>()
        for (point in points) {
            val current = groups.lastOrNull()
            if (current != null && current.last().segment == point.segment) {
                current.add(point)
            } else {
                groups.add(mutableListOf(point))
            }
        }
        return groups
    }
}
