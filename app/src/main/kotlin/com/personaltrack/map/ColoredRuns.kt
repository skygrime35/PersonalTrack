package com.personaltrack.map

import com.personaltrack.core.LocalPlane
import kotlin.math.hypot

/**
 * One coloured piece of a SPEED or ALTITUDE line: from one end to the other through [via], drawn in
 * the colour of [value]. A consecutive pair of points, or several merged by [ColoredRuns].
 */
internal class ColoredPair(
    val fromLat: Double,
    val fromLon: Double,
    val toLat: Double,
    val toLon: Double,
    val value: Double,
    val dashed: Boolean,
    val via: List<TrackRenderer.TrackPoint>,
)

/**
 * Bounds the feature count of the per-pair colourings ([SpeedTrackCalculator],
 * [AltitudeTrackCalculator]) without cutting a corner. Each pair is its own MapLibre feature, which is
 * what costs (see [SpeedTrackCalculator.PAIR_THRESHOLD]); past the cap, consecutive pairs whose values
 * stay within a band merge into one piece drawn in their length-weighted mean (so every merged pair
 * keeps a colour within the band of its own), whose geometry is the pairs' own line, curves included,
 * simplified within [TOLERANCE_METERS] ([LineSimplifier]). The band doubles until the pieces fit the
 * cap ([MAX_RAISES] at most). Dashed joins and pairs that do not touch (a pair skipped in between)
 * never merge. Replaced a uniform stride over the points, which cut every bend the dropped points
 * carried (`AGENTS/errors/map/2026-10-14-stride-thinning-cut-corners.md`).
 */
internal object ColoredRuns {
    const val TOLERANCE_METERS = RenderedLine.DETAIL_TOLERANCE_METERS
    const val MAX_RAISES = 16

    /** [pairsByTrip] flattened, merged when their total exceeds [maxPairs], starting at [initialBand]. */
    fun bounded(
        pairsByTrip: List<List<ColoredPair>>,
        maxPairs: Int,
        initialBand: Double,
    ): List<ColoredPair> {
        if (pairsByTrip.sumOf { it.size } <= maxPairs) return pairsByTrip.flatten()
        var band = initialBand
        var merged = pairsByTrip.flatMap { merge(it, band) }
        var raises = 0
        while (merged.size > maxPairs && raises < MAX_RAISES) {
            band *= 2.0
            merged = pairsByTrip.flatMap { merge(it, band) }
            raises++
        }
        return merged
    }

    /** One trip's pairs, runs of touching solid pairs whose values span at most [band] merged. */
    fun merge(
        pairs: List<ColoredPair>,
        band: Double,
    ): List<ColoredPair> {
        val out = ArrayList<ColoredPair>()
        var start = 0
        while (start < pairs.size) {
            var end = start + 1
            if (!pairs[start].dashed) {
                var low = pairs[start].value
                var high = low
                while (end < pairs.size && joins(pairs[end - 1], pairs[end])) {
                    val value = pairs[end].value
                    if (maxOf(high, value) - minOf(low, value) > band) break
                    low = minOf(low, value)
                    high = maxOf(high, value)
                    end++
                }
            }
            out += if (end - start == 1) pairs[start] else run(pairs.subList(start, end))
            start = end
        }
        return out
    }

    private fun joins(
        a: ColoredPair,
        b: ColoredPair,
    ): Boolean = !b.dashed && a.toLat == b.fromLat && a.toLon == b.fromLon

    /** Touching solid pairs as one piece: their line simplified, their length-weighted mean value. */
    private fun run(pairs: List<ColoredPair>): ColoredPair {
        val vertices = ArrayList<TrackRenderer.TrackPoint>()
        vertices += TrackRenderer.TrackPoint(pairs[0].fromLat, pairs[0].fromLon)
        for (pair in pairs) {
            vertices += pair.via
            vertices += TrackRenderer.TrackPoint(pair.toLat, pair.toLon)
        }
        val plane = LocalPlane(vertices[0].lat, vertices[0].lon)
        val x = DoubleArray(vertices.size) { plane.eastMeters(vertices[it].lon) }
        val y = DoubleArray(vertices.size) { plane.northMeters(vertices[it].lat) }
        val keep = LineSimplifier.keep(x, y, TOLERANCE_METERS)
        var weighted = 0.0
        var length = 0.0
        for (pair in pairs) {
            val east = plane.eastMeters(pair.toLon) - plane.eastMeters(pair.fromLon)
            val chord = hypot(east, plane.northMeters(pair.toLat) - plane.northMeters(pair.fromLat))
            weighted += chord * pair.value
            length += chord
        }
        val value = if (length > 0.0) weighted / length else pairs.map { it.value }.average()
        val last = pairs.last()
        val via = (1 until vertices.size - 1).filter { keep[it] }.map { vertices[it] }
        return ColoredPair(pairs[0].fromLat, pairs[0].fromLon, last.toLat, last.toLon, value, dashed = false, via = via)
    }
}
