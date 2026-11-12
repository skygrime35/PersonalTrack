package com.personaltrack.ui.map

import com.personaltrack.data.db.TrackPointEntity
import com.personaltrack.map.TrackRenderer
import kotlin.math.roundToInt

/** A latitude/longitude box. The antimeridian is not handled: a box crossing it reads as spanning the whole world's width. */
internal data class GeoBox(val south: Double, val west: Double, val north: Double, val east: Double) {
    fun intersects(other: GeoBox): Boolean = west <= other.east && other.west <= east && south <= other.north && other.south <= north

    /** This box grown by [fraction] of its own size on every side. */
    fun expanded(fraction: Double): GeoBox {
        val dLat = (north - south) * fraction
        val dLon = (east - west) * fraction
        return GeoBox(south - dLat, west - dLon, north + dLat, east + dLon)
    }
}

/**
 * A drawn line in primitive arrays: about 36 bytes a vertex where a [TrackRenderer.TrackPoint] list costs about 100 (an
 * object and three boxes per vertex). What the global map keeps per trip and level of detail ([LevelOfDetail]), turned
 * back into points ([toTrackPoints]) only for the lines it shows. Carries no heading: the lines it packs come from
 * [com.personaltrack.map.RenderedLine], whose vertices have none.
 */
internal class PackedLine private constructor(
    private val lat: DoubleArray,
    private val lon: DoubleArray,
    private val segment: IntArray,
    private val ts: LongArray,
    private val speed: FloatArray,
    private val altitude: DoubleArray,
) {
    val size: Int get() = lat.size

    /** Heap held by the arrays, headers included. */
    val bytes: Long get() = size * BYTES_PER_VERTEX + 6 * ARRAY_HEADER_BYTES

    fun toTrackPoints(): List<TrackRenderer.TrackPoint> =
        List(size) { i ->
            TrackRenderer.TrackPoint(
                lat = lat[i],
                lon = lon[i],
                segment = segment[i],
                ts = ts[i].takeIf { it != NO_TS },
                speedMps = speed[i].takeIf { !it.isNaN() },
                altitude = altitude[i].takeIf { !it.isNaN() },
            )
        }

    /** Bounding box of the vertices; null for an empty line. */
    fun bounds(): GeoBox? = if (size == 0) null else GeoBox(lat.min(), lon.min(), lat.max(), lon.max())

    companion object {
        private const val NO_TS = Long.MIN_VALUE
        private const val BYTES_PER_VERTEX = 8L + 8L + 4L + 8L + 4L + 8L
        const val ARRAY_HEADER_BYTES = 16L

        fun of(points: List<TrackRenderer.TrackPoint>): PackedLine =
            PackedLine(
                lat = DoubleArray(points.size) { points[it].lat },
                lon = DoubleArray(points.size) { points[it].lon },
                segment = IntArray(points.size) { points[it].segment },
                ts = LongArray(points.size) { points[it].ts ?: NO_TS },
                speed = FloatArray(points.size) { points[it].speedMps ?: Float.NaN },
                altitude = DoubleArray(points.size) { points[it].altitude ?: Double.NaN },
            )
    }
}

/**
 * Every drawn position of one trip, 8 bytes each (degrees times 1e7 as integers, 1 cm), with its segment runs: what the
 * HALO heatmap thins ([thinned]) at whatever stride the whole display needs, without reloading the trip.
 */
internal class PackedPositions private constructor(
    private val latE7: IntArray,
    private val lonE7: IntArray,
    /** Index of the first position of each segment run, ascending, then the position count. */
    private val runBounds: IntArray,
    private val runSegments: IntArray,
) {
    val size: Int get() = latE7.size

    val bytes: Long get() = size * 8L + (runBounds.size + runSegments.size) * 4L + 4 * PackedLine.ARRAY_HEADER_BYTES

    /**
     * Per-segment stride thinning over these positions: within each segment run, its first and last position and every
     * [stride]-th one between them (a run of two or fewer kept whole). Stride 1 keeps them all.
     */
    fun thinned(stride: Int): List<TrackRenderer.TrackPoint> {
        val out = ArrayList<TrackRenderer.TrackPoint>(size / stride + runSegments.size * 2)
        for (run in runSegments.indices) {
            val start = runBounds[run]
            val end = runBounds[run + 1]
            for (i in start until end) {
                val k = i - start
                if (end - start <= 2 || k == 0 || i == end - 1 || k % stride == 0) out += pointAt(i, runSegments[run])
            }
        }
        return out
    }

    private fun pointAt(
        i: Int,
        segment: Int,
    ) = TrackRenderer.TrackPoint(latE7[i] / E7, lonE7[i] / E7, segment)

    companion object {
        private const val E7 = 1e7

        fun of(points: List<TrackPointEntity>): PackedPositions {
            val bounds = ArrayList<Int>()
            val segments = ArrayList<Int>()
            for (i in points.indices) {
                if (i == 0 || points[i].segment != points[i - 1].segment) {
                    bounds += i
                    segments += points[i].segment
                }
            }
            bounds += points.size
            return PackedPositions(
                latE7 = IntArray(points.size) { (points[it].lat * E7).roundToInt() },
                lonE7 = IntArray(points.size) { (points[it].lon * E7).roundToInt() },
                runBounds = bounds.toIntArray(),
                runSegments = segments.toIntArray(),
            )
        }
    }
}
