package com.personaltrack.eval

import com.personaltrack.data.db.TrackPointEntity
import com.personaltrack.map.TrackCurves
import com.personaltrack.map.TrackRenderer
import com.personaltrack.map.toTrackPoint
import com.personaltrack.ui.history.renderedForDetail
import kotlin.math.ceil
import kotlin.math.hypot

/**
 * Reported bench metrics (not part of the composite score) for the line the trip detail screen
 * actually hands MapLibre: the presented points through the production render path of that screen
 * ([tripDetailLine]), against the full curved line ("line" in the other metrics) and the truth.
 *
 * - `line_vertices`, `rendered_vertices`: vertex counts of the full line and of the rendered one;
 * - `rendered_dev_max_m`, `rendered_dev_p99_m`: distance from every full-line vertex to the rendered
 *   line around the same instant: what the rendering loses against what the smoother produced;
 * - `rendered_corner_mean_m`, `rendered_corner_p95_m`, `rendered_corner_max_m`: the corner metric
 *   ([ShapeMetrics.corners]) on the rendered line, to compare with `corner_*` on the full line;
 * - `rendered_cross_p95_m`, `rendered_cross_max_m` and `line_cross_p95_m`, `line_cross_max_m`: both
 *   lines resampled every [CROSS_STEP_METERS] along each segment, distance from each sample to the
 *   truth path around its drawn segment's time span: the offset of what is drawn, between vertices too.
 */
internal object RenderedLineMetrics {
    const val CROSS_STEP_METERS = 5.0
    private const val CROSS_WINDOW_MS = 60_000L
    private const val TIME_MARGIN_MS = 1L

    /** The trip detail's render path, as `TripDetailMapEffects` runs it, then the renderer's curves. */
    fun tripDetailLine(points: List<TrackRenderer.TrackPoint>): List<TrackRenderer.TrackPoint> =
        TrackCurves.densify(points.renderedForDetail())

    fun of(
        drawn: List<TrackPointEntity>,
        line: List<TrackPointEntity>,
        truth: Truth,
        marks: LongArray,
    ): Map<String, Any?> {
        val rendered = tripDetailLine(drawn.map { it.toTrackPoint() }).map { it.toEntity() }
        val full = DrawnPath(line, truth)
        val path = DrawnPath(rendered, truth)
        val deviations =
            (0 until full.size).map { k ->
                path.distanceTo(full.east[k], full.north[k], full.ts[k] - TIME_MARGIN_MS, full.ts[k] + TIME_MARGIN_MS)
            }.filter { !it.isNaN() }
        val corners = ShapeMetrics.corners(truth, marks, path).map { it.value }.filter { !it.isNaN() }
        val renderedCross = cross(path, truth)
        val lineCross = cross(full, truth)
        return linkedMapOf(
            "line_vertices" to line.size,
            "rendered_vertices" to rendered.size,
            "rendered_dev_max_m" to (deviations.maxOrNull() ?: Double.NaN),
            "rendered_dev_p99_m" to Stats.percentile(deviations, 0.99),
            "rendered_corner_mean_m" to (corners.average().takeIf { corners.isNotEmpty() } ?: Double.NaN),
            "rendered_corner_p95_m" to Stats.percentile(corners, 0.95),
            "rendered_corner_max_m" to (corners.maxOrNull() ?: Double.NaN),
            "rendered_cross_p95_m" to Stats.percentile(renderedCross, 0.95),
            "rendered_cross_max_m" to (renderedCross.maxOrNull() ?: Double.NaN),
            "line_cross_p95_m" to Stats.percentile(lineCross, 0.95),
            "line_cross_max_m" to (lineCross.maxOrNull() ?: Double.NaN),
        )
    }

    /**
     * Distance to the truth path of [path] resampled every [CROSS_STEP_METERS] inside each segment,
     * where the truth covers the segment's ends. Each sample is matched against the truth between its
     * drawn segment's two end times (+-60 s), not at a time interpolated along the segment: a simplified
     * segment can span a stop, and time along it is then no longer proportional to distance.
     */
    private fun cross(
        path: DrawnPath,
        truth: Truth,
    ): List<Double> {
        val out = ArrayList<Double>()
        for (k in 1 until path.size) {
            if (path.segment[k] != path.segment[k - 1]) continue
            val (t0, t1) = path.ts[k - 1] to path.ts[k]
            if (!truth.covers(t0) || !truth.covers(t1)) continue
            val de = path.east[k] - path.east[k - 1]
            val dn = path.north[k] - path.north[k - 1]
            val samples = ceil(hypot(de, dn) / CROSS_STEP_METERS).toInt().coerceAtLeast(1)
            for (j in 0 until samples) {
                val f = j.toDouble() / samples
                val e = path.east[k - 1] + f * de
                out += truth.distanceToPath(e, path.north[k - 1] + f * dn, t0 - CROSS_WINDOW_MS, t1 + CROSS_WINDOW_MS)
            }
        }
        return out
    }

    private fun TrackRenderer.TrackPoint.toEntity() =
        TrackPointEntity(tripId = 1L, ts = requireNotNull(ts), lat = lat, lon = lon, segment = segment, speedMps = speedMps)
}
