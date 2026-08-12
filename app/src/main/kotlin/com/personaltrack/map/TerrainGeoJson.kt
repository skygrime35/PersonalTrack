package com.personaltrack.map

/**
 * Builds the GeoJSON `FeatureCollection` payload fed to the true-3D terrain screen (MapLibre GL JS
 * inside a WebView, see `ui/terrain3d`). Pure Kotlin/JVM — no Android/MapLibre-SDK dependency —
 * so it is plain-JUnit testable, following the same split as [com.personaltrack.data.gpx.GpxWriter].
 *
 * Coordinates deliberately carry no altitude: GL JS drapes the LineString on its own terrain DEM,
 * and the device's GPS altitude would drift from that DEM, producing a track that floats above or
 * sinks below the rendered ground. Letting the renderer derive height from the DEM keeps the line
 * glued to the terrain it is drawn over.
 */
object TerrainGeoJson {
    fun featureCollection(tracksByTrip: Map<Long, List<TrackRenderer.TrackPoint>>): String {
        val out = StringBuilder()
        featureCollection(tracksByTrip, out)
        return out.toString()
    }

    fun featureCollection(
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
                writeLineStringFeature(tripId, segmentPoints, out)
            }
        }
        out.append("]}")
    }

    private fun writeLineStringFeature(
        tripId: Long,
        points: List<TrackRenderer.TrackPoint>,
        out: Appendable,
    ) {
        out.append("{\"type\":\"Feature\",\"properties\":{\"trip\":")
            .append(tripId.toString())
            .append(",\"segment\":")
            .append(points.first().segment.toString())
            .append("},\"geometry\":{\"type\":\"LineString\",\"coordinates\":[")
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
