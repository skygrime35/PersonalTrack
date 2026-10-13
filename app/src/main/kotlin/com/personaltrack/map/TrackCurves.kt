package com.personaltrack.map

import com.personaltrack.stats.smoothing.HeadingCurves

/**
 * Curves instead of chords between consecutive drawn points: the cubic Hermite arc of
 * [HeadingCurves] (shape, guards and their reasons are documented there), whose end tangents follow
 * each point's heading ([TrackRenderer.TrackPoint.bearingDeg]), sampled into extra vertices. Display
 * only: the stored fixes, the smoothed positions and every index-aligned list stay untouched; only the
 * line handed to MapLibre gains vertices between two points. The distance measures the same curve
 * ([com.personaltrack.stats.smoothing.SmoothedTotals]), so the figure follows the drawn line.
 */
internal object TrackCurves {
    const val MAX_BREAK_MILLIS = HeadingCurves.MAX_BREAK_MILLIS
    const val MAX_STEPS = HeadingCurves.MAX_STEPS

    fun densify(points: List<TrackRenderer.TrackPoint>): List<TrackRenderer.TrackPoint> {
        if (points.size < 2) return points
        var out: ArrayList<TrackRenderer.TrackPoint>? = null
        for (k in 1 until points.size) {
            val arc = arc(points[k - 1], points[k])
            if (arc == null) {
                out?.add(points[k])
                continue
            }
            val list = out ?: ArrayList<TrackRenderer.TrackPoint>(points.size * 2).also { it.addAll(points.subList(0, k)) }
            list.addAll(arc)
            list.add(points[k])
            out = list
        }
        return out ?: points
    }

    /** The vertices a curve inserts strictly between [a] and [b], consecutive points of one trip:
     *  empty for a plain chord. What the per-pair colourings (SPEED, ALTITUDE) draw a pair with, so a
     *  coloured line bends where the plain one does. */
    fun between(
        a: TrackRenderer.TrackPoint,
        b: TrackRenderer.TrackPoint,
    ): List<TrackRenderer.TrackPoint> = arc(a, b) ?: emptyList()

    /** The vertices strictly between [a] and [b], or null for a plain chord. */
    private fun arc(
        a: TrackRenderer.TrackPoint,
        b: TrackRenderer.TrackPoint,
    ): List<TrackRenderer.TrackPoint>? {
        val inner = HeadingCurves.interior(a.end(), b.end()) ?: return null
        return List(inner.size) { index ->
            val s = inner.fraction[index]
            TrackRenderer.TrackPoint(
                lat = inner.lat[index],
                lon = inner.lon[index],
                segment = a.segment,
                ts = interpolate(a.ts?.toDouble(), b.ts?.toDouble(), s)?.toLong(),
                speedMps = interpolate(a.speedMps?.toDouble(), b.speedMps?.toDouble(), s)?.toFloat(),
                altitude = interpolate(a.altitude, b.altitude, s),
                bearingDeg = null,
            )
        }
    }

    private fun TrackRenderer.TrackPoint.end() = HeadingCurves.End(lat, lon, bearingDeg, speedMps, segment, ts)

    private fun interpolate(
        a: Double?,
        b: Double?,
        s: Double,
    ): Double? = if (a == null || b == null) null else a + s * (b - a)
}
