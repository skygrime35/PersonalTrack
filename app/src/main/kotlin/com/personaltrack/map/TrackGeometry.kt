package com.personaltrack.map

import org.maplibre.geojson.LineString
import org.maplibre.geojson.MultiLineString
import org.maplibre.geojson.Point

/**
 * Pure geometry building behind [TrackRenderer]'s `*FeatureCollection` helpers: groups consecutive
 * same-`segment` points into their own [LineString] so a GPS/auto-pause gap never draws a straight
 * line across it. Split out from [TrackRenderer] itself so this part — everything but the actual
 * MapLibre `Source`/`Layer` allocation — is unit-testable on the JVM (the `org.maplibre.geojson`
 * types are plain data classes, no native engine involved).
 *
 * A run of exactly one point (a segment holding a single stored fix, e.g. one fix received right
 * before auto-pause) still needs to draw: a correctly recorded position must never be invisible.
 * It is emitted as a degenerate two-point [LineString] over the same coincident coordinate, which
 * every caller's `lineCap(LINE_CAP_ROUND)` renders as a dot. This reuses the line layer/source
 * already in place instead of adding a dedicated point/circle layer to every `add*`/`update*`
 * function in [TrackRenderer] — the smaller change, and it avoids the alternative of merging the
 * lone point into a neighboring run, which would draw a real line across what the segment boundary
 * exists to mark as a gap.
 */
internal fun multiLineStringOf(points: List<TrackRenderer.TrackPoint>): MultiLineString? {
    if (points.isEmpty()) return null
    val lineStrings = mutableListOf<LineString>()
    var currentSegment = points.first().segment
    var buffer = mutableListOf(points.first())
    for (p in points.drop(1)) {
        if (p.segment != currentSegment) {
            lineStrings += runToLineString(buffer)
            buffer = mutableListOf(p)
            currentSegment = p.segment
        } else {
            buffer.add(p)
        }
    }
    lineStrings += runToLineString(buffer)
    return if (lineStrings.isEmpty()) null else MultiLineString.fromLineStrings(lineStrings)
}

private fun runToLineString(run: List<TrackRenderer.TrackPoint>): LineString {
    val coords = if (run.size == 1) run + run else run
    return LineString.fromLngLats(coords.map { Point.fromLngLat(it.lon, it.lat) })
}
