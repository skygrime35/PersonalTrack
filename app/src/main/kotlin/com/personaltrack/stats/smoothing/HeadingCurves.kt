package com.personaltrack.stats.smoothing

import com.personaltrack.core.LocalPlane
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * The curve between two consecutive drawn points that both carry a direction of travel: a cubic
 * Hermite arc leaving one point along its heading and reaching the next along its own, sampled into
 * vertices. One definition for what the map draws (`map/TrackCurves`) and what the distance measures
 * ([SmoothedTotals]): the trace and the figure next to it follow the same line.
 *
 * **Why.** At the default 7 s interval a car's fixes are 100-200 m apart, and a straight line between
 * two of them cuts every corner and ramp they straddle (9-16 m deep on the bench's freeway traces), and
 * measures short through a tight urban turn (-5 % on the synthetic urban drive at 7 s). Both ends carry
 * the smoothed velocity (Doppler-aided), so the arc between them is the path the fixes imply.
 *
 * **Shape.** Tangent length `chord / cos^2(turn / 4)`, `turn` the angle between the two headings: with
 * symmetric headings this is exactly the cubic that best fits a circular arc, so a constant-radius bend
 * comes out round, neither flattened nor bulged.
 *
 * **Guards** (each falls back to the plain chord, see [interior]):
 * - either point has no heading (stopped, slow, or no velocity known), or the two points are in
 *   different segments more than [MAX_BREAK_MILLIS] apart (a hole: the straight join is the honest
 *   drawing there). A shorter break (a 1 s recording whose delivery paused a few seconds) is inside one
 *   smoothing run, so both headings come from one continuous estimate;
 * - neither end at [MIN_SPEED_MPS] or more;
 * - a chord under [MIN_CHORD_METERS] (dense sampling: the line already follows the points);
 * - headings on the same side of the chord: an S between two fixes is heading noise, not a chicane;
 * - a heading more than [MAX_TANGENT_DEVIATION_DEG] off the chord: the heading and the positions
 *   disagree (a U-turn between fixes, a heading glitch), and a curve would invent a loop;
 * - a turn so slight that the arc would get no extra vertex ([DEGREES_PER_VERTEX]).
 */
object HeadingCurves {
    const val MIN_CHORD_METERS = 2.0

    /** A `segment` break this short is curved across like any pair: the smoother's own run horizon
     *  ([SmoothingModel.MAX_GAP_MILLIS]), within which it does not cut a run at a segment change. */
    const val MAX_BREAK_MILLIS = SmoothingModel.MAX_GAP_MILLIS

    /** At least one end this fast (Doppler speed): at walking pace a heading is too noisy against the
     *  positions' own scatter, and arcs between walking fixes only add wiggle length. The other end
     *  only needs a heading, so a vehicle turning out of a near-stop still curves. */
    const val MIN_SPEED_MPS = 2.5
    const val MAX_TANGENT_DEVIATION_DEG = 75.0

    /** One vertex per this many degrees of heading change against the chord, at most [MAX_STEPS]
     *  sub-chords per pair: enough for the arc to read round at any zoom a trip is viewed at. */
    const val DEGREES_PER_VERTEX = 10.0
    const val MAX_STEPS = 8

    /** One end of a pair: position, heading (degrees from north), Doppler speed, segment, time. */
    class End(
        val lat: Double,
        val lon: Double,
        val headingDeg: Float?,
        val speedMps: Float?,
        val segment: Int,
        val ts: Long?,
    )

    /** The vertices strictly between the two ends: [fraction] of the way along the curve's parameter,
     *  at ([lat], [lon]). */
    class Interior(
        val fraction: DoubleArray,
        val lat: DoubleArray,
        val lon: DoubleArray,
    ) {
        val size: Int get() = fraction.size
    }

    /** The curve's inner vertices from [a] to [b], or null for a plain chord (see the guards). */
    fun interior(
        a: End,
        b: End,
    ): Interior? {
        val headingA = a.headingDeg ?: return null
        val headingB = b.headingDeg ?: return null
        if (a.segment != b.segment && !isShortBreak(a.ts, b.ts)) return null
        if (!((a.speedMps ?: 0f) >= MIN_SPEED_MPS || (b.speedMps ?: 0f) >= MIN_SPEED_MPS)) return null
        val metersPerLon = LocalPlane.METERS_PER_LAT_DEGREE * cos(Math.toRadians(a.lat)).coerceAtLeast(LocalPlane.MIN_COS_LATITUDE)
        val dx = (b.lon - a.lon) * metersPerLon
        val dy = (b.lat - a.lat) * LocalPlane.METERS_PER_LAT_DEGREE
        val chord = hypot(dx, dy)
        if (chord < MIN_CHORD_METERS) return null
        val chordHeading = Math.toDegrees(atan2(dx, dy))
        val signedA = angleDelta(chordHeading, headingA.toDouble())
        val signedB = angleDelta(chordHeading, headingB.toDouble())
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
        val fraction = DoubleArray(steps - 1)
        val lat = DoubleArray(steps - 1)
        val lon = DoubleArray(steps - 1)
        for (index in 0 until steps - 1) {
            val s = (index + 1).toDouble() / steps
            val s2 = s * s
            val s3 = s2 * s
            val h10 = s3 - 2 * s2 + s
            val h01 = -2 * s3 + 3 * s2
            val h11 = s3 - s2
            val east = h10 * tangent * sin(radA) + h01 * dx + h11 * tangent * sin(radB)
            val north = h10 * tangent * cos(radA) + h01 * dy + h11 * tangent * cos(radB)
            fraction[index] = s
            lat[index] = a.lat + north / LocalPlane.METERS_PER_LAT_DEGREE
            lon[index] = a.lon + east / metersPerLon
        }
        return Interior(fraction, lat, lon)
    }

    /**
     * Length of the drawn curve from [a] to [b] over the length of their chord: 1 for a plain chord,
     * slightly above 1 in a bend. Measured in the same local plane as [interior].
     */
    fun lengthRatio(
        a: End,
        b: End,
    ): Double {
        val inner = interior(a, b) ?: return 1.0
        val metersPerLon = LocalPlane.METERS_PER_LAT_DEGREE * cos(Math.toRadians(a.lat)).coerceAtLeast(LocalPlane.MIN_COS_LATITUDE)

        fun step(
            fromLat: Double,
            fromLon: Double,
            toLat: Double,
            toLon: Double,
        ) = hypot((toLon - fromLon) * metersPerLon, (toLat - fromLat) * LocalPlane.METERS_PER_LAT_DEGREE)
        var length = 0.0
        var lat = a.lat
        var lon = a.lon
        for (k in 0 until inner.size) {
            length += step(lat, lon, inner.lat[k], inner.lon[k])
            lat = inner.lat[k]
            lon = inner.lon[k]
        }
        length += step(lat, lon, b.lat, b.lon)
        return length / step(a.lat, a.lon, b.lat, b.lon)
    }

    private fun isShortBreak(
        from: Long?,
        to: Long?,
    ): Boolean = from != null && to != null && to - from in 1..MAX_BREAK_MILLIS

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
