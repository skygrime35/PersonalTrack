package com.personaltrack.stats.elevation

import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.floor

/**
 * EGM96 geoid undulation lookup: converts a GNSS altitude (height above the WGS84 **ellipsoid**,
 * which is what `Location.altitude` reports) into a height above mean sea level (MSL), the number
 * every topographic map, Strava/Garmin profile and hiking sign uses.
 *
 * The two differ by the geoid undulation `N`, which is not a constant and has no closed form: it
 * ranges from about -107 m to +85 m worldwide and sits around +44 m (Paris) to +51 m (Alps) over
 * France. Ignoring it makes every stored altitude read tens of metres too high.
 *
 * Pure — the grid arrives as bytes, see `GeoidFactory` for the Android resource side. The grid is
 * the NGA EGM96 15-arc-minute dataset repacked by `scripts/gen_egm96_grid.py` (that script's
 * docstring is the format's normative description). Bilinear interpolation of that grid is what
 * GeographicLib measures at 0.040 m RMS / 1.152 m worst case against the underlying model, an
 * order of magnitude below GNSS vertical noise, so no higher-order interpolation is warranted.
 */
class Geoid internal constructor(
    private val rows: Int,
    private val cols: Int,
    private val lat0: Double,
    private val lon0: Double,
    private val latStep: Double,
    private val lonStep: Double,
    private val scaleMeters: Double,
    private val scaledUndulations: ShortArray,
) {
    /**
     * Geoid undulation `N` in metres at ([lat], [lon]) — positive where the ellipsoid sits above
     * the geoid, which is the case over all of Europe. Latitude is clamped to the poles and
     * longitude wrapped into `[-180, 180]`, so every input returns a value.
     */
    fun undulationMeters(
        lat: Double,
        lon: Double,
    ): Double {
        val row = (lat.coerceIn(MIN_LATITUDE, MAX_LATITUDE) - lat0) / latStep
        val col = (wrapLongitude(lon) - lon0) / lonStep
        // coerceIn to rows-2/cols-2 keeps the +1 neighbours in range at the far edge of the grid;
        // the grid carries a duplicated +180 column so no antimeridian wrap-around is needed here.
        val r0 = floor(row).toInt().coerceIn(0, rows - 2)
        val c0 = floor(col).toInt().coerceIn(0, cols - 2)
        val fr = (row - r0).coerceIn(0.0, 1.0)
        val fc = (col - c0).coerceIn(0.0, 1.0)
        val top = nodeMeters(r0, c0) * (1.0 - fc) + nodeMeters(r0, c0 + 1) * fc
        val bottom = nodeMeters(r0 + 1, c0) * (1.0 - fc) + nodeMeters(r0 + 1, c0 + 1) * fc
        return top * (1.0 - fr) + bottom * fr
    }

    /** [ellipsoidMeters] (raw GNSS altitude, WGS84 ellipsoid) as a height above mean sea level. */
    fun mslFromEllipsoid(
        ellipsoidMeters: Double,
        lat: Double,
        lon: Double,
    ): Double = ellipsoidMeters - undulationMeters(lat, lon)

    private fun nodeMeters(
        row: Int,
        col: Int,
    ): Double = scaledUndulations[row * cols + col] * scaleMeters

    private fun wrapLongitude(lon: Double): Double {
        val shifted = (lon + HALF_TURN_DEGREES) % FULL_TURN_DEGREES
        return (if (shifted < 0.0) shifted + FULL_TURN_DEGREES else shifted) - HALF_TURN_DEGREES
    }

    companion object {
        /** ASCII magic opening a grid produced by `scripts/gen_egm96_grid.py`. */
        private const val MAGIC = "EGMG"
        private const val HEADER_BYTES = 52
        private const val MIN_LATITUDE = -90.0
        private const val MAX_LATITUDE = 90.0
        private const val HALF_TURN_DEGREES = 180.0
        private const val FULL_TURN_DEGREES = 360.0

        /**
         * Parses a grid produced by `scripts/gen_egm96_grid.py`. Throws [IllegalArgumentException]
         * on anything that is not such a grid — the file is a bundled build artifact, so a failure
         * here is a packaging bug that must surface, not a runtime condition to degrade around.
         */
        fun fromBytes(bytes: ByteArray): Geoid {
            require(bytes.size > HEADER_BYTES) { "geoid grid too short: ${bytes.size} bytes" }
            val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val magic = String(bytes, 0, MAGIC.length, Charsets.US_ASCII)
            require(magic == MAGIC) { "not a geoid grid: magic '$magic'" }
            buffer.position(MAGIC.length)
            val rows = buffer.int
            val cols = buffer.int
            require(rows >= 2 && cols >= 2) { "degenerate geoid grid: ${rows}x$cols" }
            val lat0 = buffer.double
            val lon0 = buffer.double
            val latStep = buffer.double
            val lonStep = buffer.double
            val scale = buffer.double
            val expected = HEADER_BYTES + rows * cols * Short.SIZE_BYTES
            require(bytes.size == expected) { "geoid grid is ${bytes.size} bytes, expected $expected for ${rows}x$cols" }
            val values = ShortArray(rows * cols)
            buffer.asShortBuffer().get(values)
            return Geoid(rows, cols, lat0, lon0, latStep, lonStep, scale, values)
        }

        /** Reads [input] whole (about 2 MB) and parses it; the stream is closed. */
        fun fromStream(input: InputStream): Geoid = input.use { fromBytes(it.readBytes()) }
    }
}
