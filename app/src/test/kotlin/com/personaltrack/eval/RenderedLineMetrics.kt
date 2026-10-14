package com.personaltrack.eval

import com.personaltrack.data.db.TrackPointEntity
import com.personaltrack.map.TrackCurves
import com.personaltrack.map.TrackRenderer
import com.personaltrack.map.toTrackPoint
import com.personaltrack.ui.history.renderedForDetail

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
 *   truth path (+-60 s): the offset of what is drawn, between the vertices too.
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

    /** Distance to the truth path of [path] resampled every [CROSS_STEP_METERS], where the truth covers it. */
    private fun cross(
        path: DrawnPath,
        truth: Truth,
    ): List<Double> {
        val (e, n, t) = ShapeMetrics.resample(path, CROSS_STEP_METERS)
        return t.indices.filter { t[it] >= 0 && truth.covers(t[it]) }.map {
            truth.distanceToPath(e[it], n[it], t[it] - CROSS_WINDOW_MS, t[it] + CROSS_WINDOW_MS)
        }
    }

    private fun TrackRenderer.TrackPoint.toEntity() =
        TrackPointEntity(tripId = 1L, ts = requireNotNull(ts), lat = lat, lon = lon, segment = segment, speedMps = speedMps)
}
