package com.personaltrack.eval

import com.personaltrack.data.db.TrackPointEntity
import java.io.File
import java.util.zip.ZipFile

/**
 * A preprod field log (`fieldlog.ndjson`, format in `FieldLogRecords`), alone or inside the trip archive of the preprod
 * export (`trip.gpx` + `fieldlog.ndjson` + `manifest.json`), read for the owner-trip replay ([OwnerTripReplay]):
 *
 * - [delivered]: every fix the phone delivered to the recorder, in delivery order, with what the app decided for it
 *   ([Fix.result]) and the interval it ran under ([Fix.intervalMillis]); not only the stored ones a GPX holds;
 * - [schedule]: the settings timeline as logged (each `settings` record, from the first fix delivered after it), instead
 *   of [OwnerTripScheduleInference];
 * - [gpx]: the archive's GPX (what the app stored and kept, purges applied), null for a bare log.
 */
internal class FieldLogTrip(
    val delivered: List<Fix>,
    val settings: List<Settings>,
    val counts: Map<String, Int>,
    val gpx: OwnerTripGpx.Trip?,
) {
    data class Fix(
        val point: TrackPointEntity,
        val receivedAt: Long,
        val intervalMillis: Long,
        val result: String,
        val released: Int,
    )

    data class Settings(
        val at: Long,
        val source: String,
        val intervalSeconds: Int,
        val ultra: Boolean,
        val autoPause: Boolean,
    )

    /** The logged settings, each in force from the first fix delivered at or after it (the earliest also before). */
    fun schedule(): OwnerTripSchedule {
        require(delivered.isNotEmpty()) { "no fix in the field log" }
        require(settings.isNotEmpty()) { "no settings record in the field log" }
        val entries = ArrayList<OwnerTripSchedule.Entry>()
        for (s in settings.sortedBy { it.at }) {
            var from = delivered.firstOrNull { it.receivedAt >= s.at }?.point?.ts ?: continue
            val last = entries.lastOrNull()
            // A later record before the same fix wins; a fix time going backwards stays on the last entry's time.
            if (last != null && from <= last.fromTs) {
                from = last.fromTs
                entries.removeAt(entries.lastIndex)
            }
            val entry = OwnerTripSchedule.Entry(from, s.intervalSeconds, s.autoPause, s.ultra)
            if (entries.lastOrNull()?.let { sameSettings(it, entry) } != true) entries += entry
        }
        if (entries.isEmpty()) {
            val s = settings.last()
            entries += OwnerTripSchedule.Entry(delivered.first().point.ts, s.intervalSeconds, s.autoPause, s.ultra)
        }
        return OwnerTripSchedule(entries, "fieldlog")
    }

    /** Delivered fixes whose logged interval disagrees with [schedule] (zero when the log is consistent). */
    fun intervalMismatches(schedule: OwnerTripSchedule): Int =
        delivered.count { schedule.at(it.point.ts).effectiveIntervalMillis != it.intervalMillis }

    companion object {
        /** Reads a trip archive (`.zip`) or a bare log (`.ndjson`). */
        fun read(file: File): FieldLogTrip =
            if (file.name.endsWith(".zip")) {
                ZipFile(file).use { zip ->
                    val log = zip.getEntry("fieldlog.ndjson") ?: error("no fieldlog.ndjson in $file")
                    val gpx = zip.getEntry("trip.gpx")?.let { e -> zip.getInputStream(e).buffered().use { OwnerTripGpx.parse(it) } }
                    zip.getInputStream(log).bufferedReader().useLines { parse(it, gpx) }
                }
            } else {
                file.bufferedReader().useLines { parse(it, null) }
            }

        fun parse(
            lines: Sequence<String>,
            gpx: OwnerTripGpx.Trip?,
        ): FieldLogTrip {
            val fixes = ArrayList<Fix>()
            val settings = ArrayList<Settings>()
            val counts = HashMap<String, Int>()
            for (line in lines) {
                if (line.isBlank()) continue
                @Suppress("UNCHECKED_CAST")
                val r = BenchJson.parse(line) as Map<String, Any?>
                val type = r["t"] as String
                counts.merge(type, 1, Int::plus)
                if (type == "service" && r["sticky"] == true) counts.merge("sticky_restart", 1, Int::plus)
                when (type) {
                    "fix" -> fixes += fix(r)
                    "settings" -> settings += settings(r)
                }
            }
            return FieldLogTrip(fixes, settings, counts, gpx)
        }

        private fun fix(r: Map<String, Any?>): Fix =
            Fix(
                point =
                    TrackPointEntity(
                        tripId = 1L,
                        ts = r.long("time"),
                        lat = r["lat"] as Double,
                        lon = r["lon"] as Double,
                        altitude = r["alt"] as Double?,
                        accuracyMeters = r.float("acc"),
                        speedMps = r.float("spd"),
                        segment = 0,
                        verticalAccuracyMeters = r.float("vacc"),
                        speedAccuracyMps = r.float("sacc"),
                        bearingDeg = r.float("brg"),
                        provider = r["prov"] as String?,
                    ),
                receivedAt = r.long("w"),
                intervalMillis = r.long("int"),
                result = r["res"] as String,
                released = (r["rel"] as Double?)?.toInt() ?: 0,
            )

        private fun settings(r: Map<String, Any?>) =
            Settings(r.long("w"), r["src"] as String, r.long("interval").toInt(), r["ultra"] == true, r["autopause"] == true)

        private fun Map<String, Any?>.long(key: String): Long = (this[key] as Double).toLong()

        private fun Map<String, Any?>.float(key: String): Float? = (this[key] as Double?)?.toFloat()

        private fun sameSettings(
            a: OwnerTripSchedule.Entry,
            b: OwnerTripSchedule.Entry,
        ) = a.intervalSeconds == b.intervalSeconds && a.autoPause == b.autoPause && a.ultra == b.ultra
    }
}
