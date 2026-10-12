package com.personaltrack.map

import com.personaltrack.core.LocalPlane
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Curves instead of chords between consecutive drawn points: a cubic Hermite arc whose end tangents
 * follow each point's heading ([TrackRenderer.TrackPoint.bearingDeg]), sampled into extra vertices.
 * Display only: the stored fixes, the smoothed positions, distances and every index-aligned list stay
 * untouched; only the line handed to MapLibre gains vertices between two points.
 *
 * **Why.** At the default 7 s interval a car's fixes are 100-200 m apart, and a straight line between
 * two of them cuts every corner and ramp they straddle (9-16 m deep on the bench's freeway traces).
 * Both ends carry the direction of travel (the smoother's velocity, Doppler-aided), so the arc that
 * leaves one point along its heading and reaches the next along its own is the path the fixes imply.
 *
 * **Shape.** Tangent length `chord / cos^2(turn / 4)`, `turn` the angle between the two headings: with
 * symmetric headings this is exactly the cubic that best fits a circular arc, so a constant-radius bend
 * comes out round, neither flattened nor bulged.
 *
 * **Guards** (each falls back to the plain chord):
 * - either point has no heading (stopped, slow, or no velocity known), or the two points are in
 *   different segments more than [MAX_BREAK_MILLIS] apart (a hole: the straight join of
 *   [continuousLineOf] is the honest drawing there). A shorter break (a 1 s recording whose delivery
 *   paused a few seconds) is inside one smoothing run, so both headings come from one continuous
 *   estimate and the curve between them is as well founded as inside a segment;
 * - a chord under [MIN_CHORD_METERS] (dense sampling: the line already follows the points);
 * - a heading more than [MAX_TANGENT_DEVIATION_DEG] off the chord: the heading and the positions
 *   disagree (a U-turn between fixes, a heading glitch), and a curve would invent a loop;
 * - a turn so slight that the arc would get no extra vertex ([DEGREES_PER_VERTEX]).
 */
internal object TrackCurves {
    const val MIN_CHORD_METERS = 2.0

    /** A `segment` break this short is curved across like any pair: the smoother's own run horizon
     *  (`SmoothingModel.MAX_GAP_MILLIS`), within which it does not cut a run at a segment change. */
    const val MAX_BREAK_MILLIS = 15_000L

    /** At least one end this fast (Doppler speed): at walking pace a heading is too noisy against the
     *  positions' own scatter, and arcs between walking fixes only add wiggle length. The other end
     *  only needs a heading, so a vehicle turning out of a near-stop still curves. */
    const val MIN_SPEED_MPS = 2.5
    const val MAX_TANGENT_DEVIATION_DEG = 75.0

    /** One vertex per this many degrees of heading change against the chord, at most [MAX_STEPS]
     *  sub-chords per pair: enough for the arc to read round at any zoom a trip is viewed at. */
    const val DEGREES_PER_VERTEX = 10.0
    const val MAX_STEPS = 8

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
        val headingA = a.bearingDeg ?: return null
        val headingB = b.bearingDeg ?: return null
        if (a.segment != b.segment && !isShortBreak(a, b)) return null
        if (!((a.speedMps ?: 0f) >= MIN_SPEED_MPS || (b.speedMps ?: 0f) >= MIN_SPEED_MPS)) return null
        val metersPerLon = LocalPlane.METERS_PER_LAT_DEGREE * cos(Math.toRadians(a.lat)).coerceAtLeast(LocalPlane.MIN_COS_LATITUDE)
        val dx = (b.lon - a.lon) * metersPerLon
        val dy = (b.lat - a.lat) * LocalPlane.METERS_PER_LAT_DEGREE
        val chord = hypot(dx, dy)
        if (chord < MIN_CHORD_METERS) return null
        val chordHeading = Math.toDegrees(atan2(dx, dy))
        val signedA = angleDelta(chordHeading, headingA.toDouble())
        val signedB = angleDelta(chordHeading, headingB.toDouble())
        // A bend leaves on one side of the chord and arrives from the other; same-side headings
        // would draw an S, which between two fixes is heading noise, not a chicane.
        if (signedA * signedB > 0.0) return null
        val deviationA = abs(signedA)
        val deviationB = abs(signedB)
        if (deviationA > MAX_TANGENT_DEVIATION_DEG || deviationB > MAX_TANGENT_DEVIATION_DEG) return null
        val steps = ceil((deviationA + deviationB) / DEGREES_PER_VERTEX).toInt().coerceAtMost(MAX_STEPS)
        if (steps < 2) return null
        val turn = Math.toRadians(abs(angleDelta(headingA.toDouble(), headingB.toDouble())))
        val quarterCos = cos(turn / 4.0)
        val tangent = chord / (quarterCos * quarterCos)
        val radA = Math.toRadians(headingA.toDouble())
        val radB = Math.toRadians(headingB.toDouble())
        return List(steps - 1) { index ->
            val s = (index + 1).toDouble() / steps
            val s2 = s * s
            val s3 = s2 * s
            val h10 = s3 - 2 * s2 + s
            val h01 = -2 * s3 + 3 * s2
            val h11 = s3 - s2
            val east = h10 * tangent * sin(radA) + h01 * dx + h11 * tangent * sin(radB)
            val north = h10 * tangent * cos(radA) + h01 * dy + h11 * tangent * cos(radB)
            TrackRenderer.TrackPoint(
                lat = a.lat + north / LocalPlane.METERS_PER_LAT_DEGREE,
                lon = a.lon + east / metersPerLon,
                segment = a.segment,
                ts = interpolate(a.ts?.toDouble(), b.ts?.toDouble(), s)?.toLong(),
                speedMps = interpolate(a.speedMps?.toDouble(), b.speedMps?.toDouble(), s)?.toFloat(),
                altitude = interpolate(a.altitude, b.altitude, s),
                bearingDeg = null,
            )
        }
    }

    private fun isShortBreak(
        a: TrackRenderer.TrackPoint,
        b: TrackRenderer.TrackPoint,
    ): Boolean {
        val from = a.ts ?: return false
        val to = b.ts ?: return false
        return to - from in 1..MAX_BREAK_MILLIS
    }

    private fun interpolate(
        a: Double?,
        b: Double?,
        s: Double,
    ): Double? = if (a == null || b == null) null else a + s * (b - a)

    /** Signed smallest rotation from [from] to [to], degrees in (-180, 180]. */
    private fun angleDelta(
        from: Double,
        to: Double,
    ): Double {
        var delta = (to - from) % 360.0
        if (delta > 180.0) delta -= 360.0
        if (delta <= -180.0) delta += 360.0
        return delta
    }
}
