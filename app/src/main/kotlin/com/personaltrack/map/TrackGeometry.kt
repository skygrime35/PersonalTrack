package com.personaltrack.map

import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point

/**
 * Pure geometry building behind [TrackRenderer]'s `*FeatureCollection` helpers: one trip's points
 * as a single continuous [LineString], `segment` changes included. Split out from [TrackRenderer]
 * itself so this part — everything but the actual MapLibre `Source`/`Layer` allocation — is
 * unit-testable on the JVM (the `org.maplibre.geojson` types are plain data classes, no native engine
 * involved).
 *
 * **Why segment breaks are joined.** A `segment` change marks where fixes stopped arriving (a tunnel,
 * a provider silence, a run of fixes past the accuracy ceiling), an auto-pause, or the resume or merge
 * of a trip. Until 0.21.0 each segment was its own line, so every such break left empty space in the
 * trace; the owner reads that as the app having stopped, which it had not. The trace of one trip is
 * therefore drawn continuous: across a break the line runs straight from the last fix before it to the
 * first fix after it, which is where the user went, whatever the path in between. Segments still mean
 * what they meant everywhere else (distance and moving time across a hole, smoother runs, GPX
 * `trkseg`). Different trips stay different features, never joined.
 *
 * Inside a segment, a pair whose two points both carry a heading is drawn as a curve rather than a
 * chord ([TrackCurves]); a break is always a straight join.
 *
 * A single point still needs to draw: a correctly recorded position must never be invisible. It is
 * emitted as a degenerate two-point [LineString] over the same coordinate, which every caller's
 * `lineCap(LINE_CAP_ROUND)` renders as a dot, reusing the line layer already in place.
 */
internal fun continuousLineOf(points: List<TrackRenderer.TrackPoint>): LineString? {
    if (points.isEmpty()) return null
    val coords = if (points.size == 1) points + points else TrackCurves.densify(points)
    return LineString.fromLngLats(coords.map { Point.fromLngLat(it.lon, it.lat) })
}
