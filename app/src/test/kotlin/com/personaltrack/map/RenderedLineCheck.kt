package com.personaltrack.map

import com.personaltrack.core.LocalPlane
import kotlin.math.sqrt

/** Test-side measures of a rendered line against the full curved line it was drawn from. */
internal object RenderedLineCheck {
    /**
     * Largest distance, metres, from a vertex of [full] to the segment of [rendered] that replaces it.
     * [rendered] must be a subsequence of [full] (same positions and times, in order): fails otherwise.
     */
    fun maxDeviation(
        full: List<TrackRenderer.TrackPoint>,
        rendered: List<TrackRenderer.TrackPoint>,
    ): Double {
        val plane = LocalPlane(full[0].lat, full[0].lon)
        val matched = IntArray(rendered.size)
        var i = 0
        rendered.forEachIndexed { j, r ->
            while (i < full.size && !(full[i].lat == r.lat && full[i].lon == r.lon && full[i].ts == r.ts)) i++
            check(i < full.size) { "rendered vertex $j is not a vertex of the full line" }
            matched[j] = i
        }
        var worst = 0.0
        for (j in 0 until rendered.size - 1) {
            val a = full[matched[j]]
            val b = full[matched[j + 1]]
            for (k in matched[j] + 1 until matched[j + 1]) {
                worst = maxOf(worst, distance(plane, full[k], a, b))
            }
        }
        return worst
    }

    /**
     * Distance, metres, from every vertex of [full] to the segment of [other] drawn at the same instant
     * (the one whose two ends' times bracket it), for lines that need not share vertices.
     */
    fun deviationsByTime(
        full: List<TrackRenderer.TrackPoint>,
        other: List<TrackRenderer.TrackPoint>,
    ): DoubleArray {
        val plane = LocalPlane(full[0].lat, full[0].lon)
        val ts = LongArray(other.size) { requireNotNull(other[it].ts) }
        return DoubleArray(full.size) { k ->
            val p = full[k]
            val t = requireNotNull(p.ts)
            var i = java.util.Arrays.binarySearch(ts, t)
            if (i < 0) i = -i - 2
            i = i.coerceIn(0, other.size - 2)
            val a = other[i]
            val b = other[i + 1]
            distance(plane, p, a, b)
        }
    }

    private fun distance(
        plane: LocalPlane,
        p: TrackRenderer.TrackPoint,
        a: TrackRenderer.TrackPoint,
        b: TrackRenderer.TrackPoint,
    ): Double {
        val px = plane.eastMeters(p.lon)
        val py = plane.northMeters(p.lat)
        val ax = plane.eastMeters(a.lon)
        val ay = plane.northMeters(a.lat)
        return sqrt(LineSimplifier.distanceToSegmentSq(px, py, ax, ay, plane.eastMeters(b.lon), plane.northMeters(b.lat)))
    }

    /** The trip detail's pre-0.24.1 render path: every Nth presented point above 3000, then the curves. */
    fun strideLine(points: List<TrackRenderer.TrackPoint>): List<TrackRenderer.TrackPoint> {
        if (points.size <= STRIDE_THRESHOLD) return TrackCurves.densify(points)
        val stride = ((points.size + STRIDE_THRESHOLD - 1) / STRIDE_THRESHOLD).coerceAtLeast(2)
        return TrackCurves.densify(SegmentThinning.thin(points, stride) { it.segment })
    }

    private const val STRIDE_THRESHOLD = 3000
}
