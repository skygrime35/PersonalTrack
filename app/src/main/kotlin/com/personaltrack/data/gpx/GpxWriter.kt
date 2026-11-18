package com.personaltrack.data.gpx

import com.personaltrack.data.db.TrackPointEntity
import com.personaltrack.data.db.TripEntity
import com.personaltrack.data.db.WaypointEntity
import com.personaltrack.data.trips.TripNaming
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.math.BigDecimal
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Writes GPX 1.1 files. Pure Kotlin/JVM — no Android SDK dependency, plain-JUnit testable.
 * One <trk> per trip, one <trkseg> per value of [TrackPointEntity.segment] so GPS gaps stay gaps.
 *
 * Per trackpoint, when recorded, the speed and course go into the Garmin TrackPointExtension v2
 * (`gpxtpx:speed` m/s, `gpxtpx:course` degrees) and the horizontal accuracy into the PersonalTrack
 * element `pt:accuracy` (metres). Accuracy is not `<hdop>`: HDOP is unitless, the accuracy is a radius
 * in metres. The vertical accuracy (`pt:verticalAccuracy`, metres), speed accuracy (`pt:speedAccuracy`,
 * m/s) and location provider (`pt:provider`, escaped text) follow, each only when recorded. Extensions
 * come last in each `<trkpt>`, after `<ele>` and `<time>`.
 *
 * Serializes what it is handed and decides nothing: callers pass the recorded points run through
 * [com.personaltrack.stats.TrackPresenter.mslCorrected] (see
 * [com.personaltrack.ui.history.HistoryViewModel]'s export) — the recorded geometry, never the
 * smoothed one, with `<ele>` as a height above mean sea level rather than the raw ellipsoid height
 * stored in Room. Handing this writer raw points exports altitudes tens of metres too high.
 */
object GpxWriter {
    const val SPEED_TAG = "gpxtpx:speed"
    const val COURSE_TAG = "gpxtpx:course"
    const val ACCURACY_TAG = "pt:accuracy"
    const val VERTICAL_ACCURACY_TAG = "pt:verticalAccuracy"
    const val SPEED_ACCURACY_TAG = "pt:speedAccuracy"
    const val PROVIDER_TAG = "pt:provider"

    private const val GARMIN_TRACKPOINT_NS = "http://www.garmin.com/xmlschemas/TrackPointExtension/v2"
    private const val PERSONALTRACK_NS = "https://personaltrack.local/gpx/1"

    private val ISO_FORMAT =
        ThreadLocal.withInitial {
            SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }
        }

    fun writeTrip(
        trip: TripEntity,
        points: List<TrackPointEntity>,
        waypoints: List<WaypointEntity>,
        out: OutputStream,
    ) = writeAll(listOf(trip to points), waypoints, out)

    fun writeAll(
        trips: List<Pair<TripEntity, List<TrackPointEntity>>>,
        waypoints: List<WaypointEntity>,
        out: OutputStream,
    ) {
        val writer = OutputStreamWriter(out, Charsets.UTF_8)
        writeAll(trips, waypoints, writer)
        writer.flush()
    }

    fun writeAll(
        trips: List<Pair<TripEntity, List<TrackPointEntity>>>,
        waypoints: List<WaypointEntity>,
        out: Appendable,
    ) {
        out.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        out.append("<gpx version=\"1.1\" creator=\"PersonalTrack\" xmlns=\"http://www.topografix.com/GPX/1/1\"")
        out.append(" xmlns:gpxtpx=\"$GARMIN_TRACKPOINT_NS\" xmlns:pt=\"$PERSONALTRACK_NS\">\n")
        waypoints.forEach { waypoint -> writeWaypoint(waypoint, out) }
        trips.forEach { (trip, points) -> writeTrack(trip, points, out) }
        out.append("</gpx>\n")
    }

    /**
     * Writes `name`/`note`/`time` only. Attached media (photos/videos, their titles and
     * descriptions, in `waypoint_media`) are deliberately not exported — GPX has no standard
     * container for them, so a waypoint's media stays app-local and round-trips only via
     * [com.personaltrack.data.backup.BackupManager].
     */
    private fun writeWaypoint(
        waypoint: WaypointEntity,
        out: Appendable,
    ) {
        out.append("  <wpt lat=\"").append(waypoint.lat.toString()).append("\" lon=\"")
            .append(waypoint.lon.toString()).append("\">\n")
        if (waypoint.name.isNotBlank()) {
            out.append("    <name>").append(escape(waypoint.name)).append("</name>\n")
        }
        if (waypoint.note.isNotBlank()) {
            out.append("    <desc>").append(escape(waypoint.note)).append("</desc>\n")
        }
        out.append("    <time>").append(formatIso(waypoint.ts)).append("</time>\n")
        out.append("  </wpt>\n")
    }

    private fun writeTrack(
        trip: TripEntity,
        points: List<TrackPointEntity>,
        out: Appendable,
    ) {
        out.append("  <trk>\n")
        out.append("    <name>").append(escape(trip.name ?: TripNaming.defaultName(trip.startTs))).append("</name>\n")
        groupConsecutiveBySegment(points).forEach { segmentPoints ->
            out.append("    <trkseg>\n")
            segmentPoints.forEach { point -> writeTrkpt(point, out) }
            out.append("    </trkseg>\n")
        }
        out.append("  </trk>\n")
    }

    private fun writeTrkpt(
        point: TrackPointEntity,
        out: Appendable,
    ) {
        out.append("      <trkpt lat=\"").append(point.lat.toString()).append("\" lon=\"")
            .append(point.lon.toString()).append("\">\n")
        val ele = point.altitude
        if (ele != null && ele != 0.0) {
            out.append("        <ele>").append(ele.toString()).append("</ele>\n")
        }
        out.append("        <time>").append(formatIso(point.ts)).append("</time>\n")
        writeExtensions(point, out)
        out.append("      </trkpt>\n")
    }

    /** Emits `<extensions>` only when at least one per-point extension value is recorded. */
    private fun writeExtensions(
        point: TrackPointEntity,
        out: Appendable,
    ) {
        val speed = point.speedMps?.takeIf { it.isFinite() }
        val course = point.bearingDeg?.takeIf { it.isFinite() }
        val accuracy = point.accuracyMeters?.takeIf { it.isFinite() }
        val verticalAccuracy = point.verticalAccuracyMeters?.takeIf { it.isFinite() }
        val speedAccuracy = point.speedAccuracyMps?.takeIf { it.isFinite() }
        val provider = point.provider?.takeIf { it.isNotBlank() }
        if (listOf(speed, course, accuracy, verticalAccuracy, speedAccuracy, provider).all { it == null }) return
        out.append("        <extensions>\n")
        if (speed != null || course != null) {
            out.append("          <gpxtpx:TrackPointExtension>\n")
            speed?.let { out.append("            <$SPEED_TAG>").append(plain(it)).append("</$SPEED_TAG>\n") }
            course?.let { out.append("            <$COURSE_TAG>").append(plain(it)).append("</$COURSE_TAG>\n") }
            out.append("          </gpxtpx:TrackPointExtension>\n")
        }
        accuracy?.let { out.append("          <$ACCURACY_TAG>").append(plain(it)).append("</$ACCURACY_TAG>\n") }
        verticalAccuracy?.let {
            out.append("          <$VERTICAL_ACCURACY_TAG>").append(plain(it)).append("</$VERTICAL_ACCURACY_TAG>\n")
        }
        speedAccuracy?.let { out.append("          <$SPEED_ACCURACY_TAG>").append(plain(it)).append("</$SPEED_ACCURACY_TAG>\n") }
        provider?.let { out.append("          <$PROVIDER_TAG>").append(escape(it)).append("</$PROVIDER_TAG>\n") }
        out.append("        </extensions>\n")
    }

    /** One group per contiguous run of equal `segment` — matches how points are stored (ts ascending). */
    private fun groupConsecutiveBySegment(points: List<TrackPointEntity>): List<List<TrackPointEntity>> {
        val groups = mutableListOf<MutableList<TrackPointEntity>>()
        for (point in points) {
            val current = groups.lastOrNull()
            if (current != null && current.last().segment == point.segment) {
                current.add(point)
            } else {
                groups.add(mutableListOf(point))
            }
        }
        return groups
    }

    /** Plain decimal notation: xsd:decimal forbids the exponent form `Float.toString()` yields below 1e-3. */
    private fun plain(value: Float): String = BigDecimal(value.toString()).stripTrailingZeros().toPlainString()

    private fun formatIso(ts: Long): String = ISO_FORMAT.get()!!.format(Date(ts))

    private fun escape(text: String): String =
        text
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
            .replace("'", "&apos;")
}
