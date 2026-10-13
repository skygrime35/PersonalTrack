package com.personaltrack.map

import com.personaltrack.core.Geo
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Geometry
import org.maplibre.geojson.LineString
import org.maplibre.geojson.MultiLineString
import org.maplibre.geojson.Point
import kotlin.math.roundToInt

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
 * Inside a segment, or across a break of at most [TrackCurves.MAX_BREAK_MILLIS], a pair whose two
 * points both carry a heading is drawn as a curve rather than a chord ([TrackCurves]); a longer break
 * is a straight join, drawn dashed when long ([DashedJoins], [tripFeaturesOf]).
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

/**
 * Where the continuous line crosses a gap long enough that the path in between is unknown, it is
 * drawn dashed: a `segment` break whose two ends are more than [MIN_GAP_MILLIS] apart in time or
 * [MIN_CHORD_METERS] apart on the ground (a long signal loss, an auto-pause, the resume or merge of a
 * trip). A shorter break (a tunnel, a delivery hiccup) stays a solid join: there the straight line is
 * where the user went to within the fixes' own noise. Never empty space: a dashed join still runs from
 * the last point before the break to the first after it. Owner decision (2026-10-12).
 */
internal object DashedJoins {
    const val MIN_GAP_MILLIS = 60_000L
    const val MIN_CHORD_METERS = 300.0

    /** GeoJSON property telling a dashed join (true) from a solid part of the line (false). */
    const val PROPERTY = "dashedJoin"

    /** True when the pair ([a], [b]), consecutive in one trip, is a join to draw dashed. A point
     *  without a timestamp is judged on the chord alone. */
    fun isDashed(
        a: TrackRenderer.TrackPoint,
        b: TrackRenderer.TrackPoint,
    ): Boolean {
        if (a.segment == b.segment) return false
        val from = a.ts
        val to = b.ts
        if (from != null && to != null && to - from > MIN_GAP_MILLIS) return true
        return Geo.haversineMeters(a.lat, a.lon, b.lat, b.lon) > MIN_CHORD_METERS
    }

    /** Ground length of one dash and the gap after it on a dashed join. */
    private const val DASH_PERIOD_METERS = 40.0

    /** Caps the dash count of a very long join (its dashes lengthen instead), bounding the geometry. */
    private const val MAX_DASHES = 60

    /** Dash and gap lengths, in fifths of a period. */
    private const val DASH_UNITS = 3
    private const val GAP_UNITS = 2

    /**
     * The dashed join from ([fromLon], [fromLat]) to ([toLon], [toLat]) as dash geometry: dashes
     * every [DASH_PERIOD_METERS] (at most [MAX_DASHES], at least one, which is then the whole join),
     * the first starting on the first end and the last ending on the other. Real geometry rather than
     * a `line-dasharray`, which MapLibre Native 13.4 did not draw at all on the emulator (empty space,
     * `AGENTS/errors/map/2026-10-12-dashed-join-not-drawn.md`).
     */
    fun dashesOf(
        fromLon: Double,
        fromLat: Double,
        toLon: Double,
        toLat: Double,
    ): MultiLineString {
        val chord = Geo.haversineMeters(fromLat, fromLon, toLat, toLon)
        val count = (chord / DASH_PERIOD_METERS).roundToInt().coerceIn(1, MAX_DASHES)
        val units = (count * (DASH_UNITS + GAP_UNITS) - GAP_UNITS).toDouble()

        fun at(unit: Int): Point {
            val t = unit / units
            return Point.fromLngLat(fromLon + (toLon - fromLon) * t, fromLat + (toLat - fromLat) * t)
        }
        val dashes =
            (0 until count).map { i ->
                val start = i * (DASH_UNITS + GAP_UNITS)
                LineString.fromLngLats(listOf(at(start), at(start + DASH_UNITS)))
            }
        return MultiLineString.fromLineStrings(dashes)
    }
}

/**
 * One trip's line as features, [DashedJoins.PROPERTY] set on each: every stretch between two dashed
 * joins drawn by [continuousLineOf] (its short joins solid, its bends curved), and every dashed join
 * as its own dashes ([DashedJoins.dashesOf]) from the last point before it to the first after it, so
 * the parts meet end to end. Empty for an empty trip.
 */
internal fun tripFeaturesOf(points: List<TrackRenderer.TrackPoint>): List<Feature> {
    val features = ArrayList<Feature>()
    var start = 0
    for (k in 1..points.size) {
        if (k < points.size && !DashedJoins.isDashed(points[k - 1], points[k])) continue
        continuousLineOf(points.subList(start, k))?.let { features += feature(it, dashed = false) }
        if (k < points.size) {
            val (a, b) = points[k - 1] to points[k]
            features += feature(DashedJoins.dashesOf(a.lon, a.lat, b.lon, b.lat), dashed = true)
        }
        start = k
    }
    return features
}

private fun feature(
    line: Geometry,
    dashed: Boolean,
): Feature = Feature.fromGeometry(line).also { it.addBooleanProperty(DashedJoins.PROPERTY, dashed) }

/** Every trip of [tracksByTrip] as [tripFeaturesOf] features in one collection, each tagged by [tag]
 *  with its trip id (a property the layer reads). Different trips are never joined. */
internal fun tripsFeatureCollection(
    tracksByTrip: Map<Long, List<TrackRenderer.TrackPoint>>,
    tag: (Feature, Long) -> Unit,
): FeatureCollection {
    val features = tracksByTrip.flatMap { (tripId, points) -> tripFeaturesOf(points).onEach { tag(it, tripId) } }
    return FeatureCollection.fromFeatures(features)
}
