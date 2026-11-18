package com.personaltrack.eval

import com.personaltrack.data.db.TrackPointEntity
import org.xml.sax.Attributes
import org.xml.sax.helpers.DefaultHandler
import java.io.InputStream
import java.time.Instant
import javax.xml.parsers.SAXParserFactory

/**
 * A PersonalTrack GPX export read back as the trip's stored points, for the owner-trip replay ([OwnerTripReplay]).
 *
 * Plain SAX, namespace-aware (no Android parser, so no Robolectric for a 20 MB file). Every `<trkseg>` of the file, across its
 * `<trk>` elements, is one `segment` (0, 1, ... in file order), as `GpxWriter` writes one per stored segment. Reads every
 * per-point field `GpxWriter` exports: `<ele>`, `<time>`, `gpxtpx:speed`, `gpxtpx:course` (the bearing), `pt:accuracy`,
 * `pt:verticalAccuracy`, `pt:speedAccuracy`, `pt:provider`. Elements are matched by their local names, whatever prefix
 * the file declares. A point without a parsable `<time>`, `lat` or `lon` is skipped and counted.
 */
internal object OwnerTripGpx {
    class Trip(
        val name: String?,
        /** ts-ascending as stored (the export's order), tripId 1. */
        val points: List<TrackPointEntity>,
        val segments: Int,
        val skippedPoints: Int,
    )

    fun parse(input: InputStream): Trip {
        val handler = Handler()
        SAXParserFactory.newInstance().apply { isNamespaceAware = true }.newSAXParser().parse(input, handler)
        return Trip(handler.name, handler.points, handler.segment + 1, handler.skipped)
    }

    private class Handler : DefaultHandler() {
        val points = ArrayList<TrackPointEntity>()
        var name: String? = null
        var segment = -1
        var skipped = 0
        private var inTrk = false
        private var inPoint = false
        private var lat: Double? = null
        private var lon: Double? = null
        private val fields = HashMap<String, String>()
        private val text = StringBuilder()

        override fun startElement(
            uri: String?,
            localName: String,
            qName: String?,
            attributes: Attributes,
        ) {
            text.setLength(0)
            when (localName) {
                "trk" -> inTrk = true
                "trkseg" -> segment++
                "trkpt" -> {
                    inPoint = true
                    fields.clear()
                    lat = attributes.getValue("lat")?.toDoubleOrNull()
                    lon = attributes.getValue("lon")?.toDoubleOrNull()
                }
            }
        }

        override fun characters(
            ch: CharArray,
            start: Int,
            length: Int,
        ) {
            text.append(ch, start, length)
        }

        override fun endElement(
            uri: String?,
            localName: String,
            qName: String?,
        ) {
            when {
                localName == "trkpt" -> {
                    inPoint = false
                    point()?.let { points += it } ?: skipped++
                }
                inPoint && localName in LEAVES -> fields[localName] = text.toString().trim()
                localName == "name" && inTrk && !inPoint && name == null -> name = text.toString().trim()
            }
        }

        private fun point(): TrackPointEntity? {
            val ts = fields["time"]?.let(::parseTime)
            val lat = lat ?: return null
            val lon = lon ?: return null
            ts ?: return null
            return TrackPointEntity(
                tripId = 1L,
                ts = ts,
                lat = lat,
                lon = lon,
                altitude = fields["ele"]?.toDoubleOrNull(),
                accuracyMeters = fields["accuracy"]?.toFloatOrNull(),
                speedMps = fields["speed"]?.toFloatOrNull(),
                segment = segment.coerceAtLeast(0),
                verticalAccuracyMeters = fields["verticalAccuracy"]?.toFloatOrNull(),
                speedAccuracyMps = fields["speedAccuracy"]?.toFloatOrNull(),
                bearingDeg = fields["course"]?.toFloatOrNull(),
                provider = fields["provider"]?.ifBlank { null },
            )
        }
    }

    private fun parseTime(raw: String): Long? = runCatching { Instant.parse(raw).toEpochMilli() }.getOrNull()

    /** Text-only children of a `<trkpt>` (at any depth: the gpxtpx ones sit inside `TrackPointExtension`). */
    private val LEAVES = setOf("ele", "time", "speed", "course", "accuracy", "verticalAccuracy", "speedAccuracy", "provider")
}
