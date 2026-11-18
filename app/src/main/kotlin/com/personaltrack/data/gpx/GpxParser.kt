package com.personaltrack.data.gpx

import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException
import java.io.IOException
import java.io.InputStream
import java.text.ParseException
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * One parsed GPX <trkpt> — `ts` is null when the file carried no <time>. `speedMps`, `course` (degrees),
 * `accuracyMeters`, `verticalAccuracyMeters`, `speedAccuracyMps` and `provider` come from the optional
 * extensions written by [GpxWriter]; null when absent.
 */
data class GpxPoint(
    val ts: Long?,
    val lat: Double,
    val lon: Double,
    val ele: Double?,
    val segment: Int,
    val speedMps: Float? = null,
    val course: Float? = null,
    val accuracyMeters: Float? = null,
    val verticalAccuracyMeters: Float? = null,
    val speedAccuracyMps: Float? = null,
    val provider: String? = null,
)

/** One parsed GPX <wpt>. */
data class GpxWaypoint(
    val ts: Long?,
    val lat: Double,
    val lon: Double,
    val name: String?,
    val note: String?,
)

/** One parsed GPX <trk> — name is null when the file carried no <name>. */
data class GpxTrip(
    val name: String?,
    val points: List<GpxPoint>,
)

data class GpxParseResult(
    val trips: List<GpxTrip>,
    val waypoints: List<GpxWaypoint>,
)

sealed interface GpxParseOutcome {
    data class Success(val result: GpxParseResult) : GpxParseOutcome

    data class Failure(val error: GpxParseError, val detail: String? = null) : GpxParseOutcome
}

/**
 * Parses GPX 1.0/1.1 files with [XmlPullParser]. Tolerant of missing <time>/<ele>/extensions; never throws.
 * Namespace processing is off, so the extension elements are matched by their qualified names
 * ([GpxWriter.SPEED_TAG] and friends), the prefixes [GpxWriter] declares.
 */
object GpxParser {
    private val TIME_PATTERNS =
        listOf(
            "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
            "yyyy-MM-dd'T'HH:mm:ss'Z'",
        )

    fun parse(input: InputStream): GpxParseOutcome =
        try {
            val parser = Xml.newPullParser()
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
            parser.setInput(input, null)
            parseDocument(parser)
        } catch (e: XmlPullParserException) {
            GpxParseOutcome.Failure(GpxParseError.NOT_XML, e.message)
        } catch (e: IOException) {
            GpxParseOutcome.Failure(GpxParseError.IO, e.message)
        } catch (e: IllegalStateException) {
            GpxParseOutcome.Failure(GpxParseError.NOT_GPX, e.message)
        }

    private fun parseDocument(parser: XmlPullParser): GpxParseOutcome {
        var event = parser.next()
        while (event != XmlPullParser.START_TAG) {
            if (event == XmlPullParser.END_DOCUMENT) return GpxParseOutcome.Failure(GpxParseError.EMPTY)
            event = parser.next()
        }
        if (parser.name != "gpx") {
            return GpxParseOutcome.Failure(GpxParseError.NOT_GPX, "root element is <${parser.name}>")
        }

        val trips = mutableListOf<GpxTrip>()
        val waypoints = mutableListOf<GpxWaypoint>()
        event = parser.next()
        while (!(event == XmlPullParser.END_TAG && parser.name == "gpx")) {
            if (event == XmlPullParser.END_DOCUMENT) break
            if (event == XmlPullParser.START_TAG) {
                when (parser.name) {
                    "trk" -> trips.add(parseTrack(parser))
                    "wpt" -> waypoints.add(parseWaypoint(parser))
                }
            }
            event = parser.next()
        }

        if (trips.isEmpty() && waypoints.isEmpty()) {
            return GpxParseOutcome.Failure(GpxParseError.NO_DATA)
        }
        return GpxParseOutcome.Success(GpxParseResult(trips, waypoints))
    }

    private fun parseTrack(parser: XmlPullParser): GpxTrip {
        require(parser.name == "trk")
        var name: String? = null
        val points = mutableListOf<GpxPoint>()
        var segmentIndex = -1
        var event = parser.next()
        while (!(event == XmlPullParser.END_TAG && parser.name == "trk")) {
            if (event == XmlPullParser.START_TAG) {
                when (parser.name) {
                    "name" -> name = readText(parser).ifBlank { null }
                    "trkseg" -> {
                        segmentIndex++
                        points.addAll(parseTrackSegment(parser, segmentIndex))
                    }
                }
            }
            event = parser.next()
        }
        return GpxTrip(name, points)
    }

    private fun parseTrackSegment(
        parser: XmlPullParser,
        segmentIndex: Int,
    ): List<GpxPoint> {
        require(parser.name == "trkseg")
        val points = mutableListOf<GpxPoint>()
        var event = parser.next()
        while (!(event == XmlPullParser.END_TAG && parser.name == "trkseg")) {
            if (event == XmlPullParser.START_TAG && parser.name == "trkpt") {
                parseTrkpt(parser, segmentIndex)?.let { points.add(it) }
            }
            event = parser.next()
        }
        return points
    }

    private fun parseTrkpt(
        parser: XmlPullParser,
        segmentIndex: Int,
    ): GpxPoint? {
        require(parser.name == "trkpt")
        val lat = parser.getAttributeValue(null, "lat")?.toDoubleOrNull()
        val lon = parser.getAttributeValue(null, "lon")?.toDoubleOrNull()
        var ele: Double? = null
        var ts: Long? = null
        var speed: Float? = null
        var course: Float? = null
        var accuracy: Float? = null
        var verticalAccuracy: Float? = null
        var speedAccuracy: Float? = null
        var provider: String? = null
        var event = parser.next()
        while (!(event == XmlPullParser.END_TAG && parser.name == "trkpt")) {
            if (event == XmlPullParser.START_TAG) {
                when (parser.name) {
                    "ele" -> ele = readText(parser).toDoubleOrNull()
                    "time" -> ts = parseIsoTimestamp(readText(parser))
                    GpxWriter.SPEED_TAG -> speed = readText(parser).toFloatOrNull()
                    GpxWriter.COURSE_TAG -> course = readText(parser).toFloatOrNull()
                    GpxWriter.ACCURACY_TAG -> accuracy = readText(parser).toFloatOrNull()
                    GpxWriter.VERTICAL_ACCURACY_TAG -> verticalAccuracy = readText(parser).toFloatOrNull()
                    GpxWriter.SPEED_ACCURACY_TAG -> speedAccuracy = readText(parser).toFloatOrNull()
                    GpxWriter.PROVIDER_TAG -> provider = readText(parser).ifBlank { null }
                }
            }
            event = parser.next()
        }
        if (lat == null || lon == null) return null
        return GpxPoint(ts, lat, lon, ele, segmentIndex, speed, course, accuracy, verticalAccuracy, speedAccuracy, provider)
    }

    private fun parseWaypoint(parser: XmlPullParser): GpxWaypoint {
        require(parser.name == "wpt")
        val lat = parser.getAttributeValue(null, "lat")?.toDoubleOrNull() ?: 0.0
        val lon = parser.getAttributeValue(null, "lon")?.toDoubleOrNull() ?: 0.0
        var name: String? = null
        var note: String? = null
        var ts: Long? = null
        var event = parser.next()
        while (!(event == XmlPullParser.END_TAG && parser.name == "wpt")) {
            if (event == XmlPullParser.START_TAG) {
                when (parser.name) {
                    "name" -> name = readText(parser).ifBlank { null }
                    "desc" -> note = readText(parser).ifBlank { null }
                    "time" -> ts = parseIsoTimestamp(readText(parser))
                }
            }
            event = parser.next()
        }
        return GpxWaypoint(ts, lat, lon, name, note)
    }

    /** Reads the text content of the element the parser is currently positioned on the START_TAG of. */
    private fun readText(parser: XmlPullParser): String {
        if (parser.next() != XmlPullParser.TEXT) return ""
        val text = parser.text ?: ""
        parser.next()
        return text.trim()
    }

    private fun parseIsoTimestamp(raw: String): Long? {
        if (raw.isBlank()) return null
        for (pattern in TIME_PATTERNS) {
            try {
                val format =
                    SimpleDateFormat(pattern, Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
                return format.parse(raw)?.time
            } catch (_: ParseException) {
                // try next pattern
            }
        }
        return null
    }
}
