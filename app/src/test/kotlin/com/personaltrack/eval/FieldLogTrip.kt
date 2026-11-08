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
 * - [settingsPerFix]: the settings each delivered fix ran under, and [schedule] their timeline, instead of
 *   [OwnerTripScheduleInference];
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

    /**
     * The settings each delivered fix ran under, aligned with [delivered] (each entry's `fromTs` is that fix's time). A
     * logged change takes effect at the first fix delivered after its record whose logged interval is the new effective
     * one, or at the first fix after the record when the effective interval does not change: the service applies the
     * interval, auto-pause and ultra-precision from separate collectors, not in step with the field log's own, so one or
     * two fixes delivered after the record can still run under the old settings (0.26.0 field logs: 15 such fixes at 12
     * switches on one trip, a re-delivered fix time among them), and the interval logged with each fix says when the
     * change reached the recorder. Auto-pause is taken to change with the interval (the logs agree at every switch).
     */
    fun settingsPerFix(): List<OwnerTripSchedule.Entry> {
        require(delivered.isNotEmpty()) { "no fix in the field log" }
        require(settings.isNotEmpty()) { "no settings record in the field log" }
        val records = settings.sortedBy { it.at }
        var next = 0
        var current = records.first()
        var pending: Settings? = null
        return delivered.map { f ->
            while (next < records.size && records[next].at <= f.receivedAt) pending = records[next++]
            pending?.let { p ->
                if (effectiveMillis(p) == effectiveMillis(current) || f.intervalMillis == effectiveMillis(p)) {
                    current = p
                    pending = null
                }
            }
            OwnerTripSchedule.Entry(f.point.ts, current.intervalSeconds, current.autoPause, current.ultra)
        }
    }

    /** [settingsPerFix] as a timeline: one entry per run of fixes under the same settings, from the run's first fix. */
    fun schedule(): OwnerTripSchedule {
        val entries = ArrayList<OwnerTripSchedule.Entry>()
        for (e in settingsPerFix()) {
            val last = entries.lastOrNull()
            if (last == null || (!sameSettings(last, e) && e.fromTs > last.fromTs)) entries += e
        }
        return OwnerTripSchedule(entries, "fieldlog")
    }

    /** Delivered fixes whose logged interval disagrees with the settings they ran under, [settingsPerFix] (zero when the
     *  log is consistent: an interval change without a settings record would show here). */
    fun intervalMismatches(): Int = delivered.zip(settingsPerFix()).count { (f, e) -> e.effectiveIntervalMillis != f.intervalMillis }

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

        private fun effectiveMillis(s: Settings) =
            OwnerTripSchedule.Entry(0, s.intervalSeconds, s.autoPause, s.ultra).effectiveIntervalMillis

        private fun sameSettings(
            a: OwnerTripSchedule.Entry,
            b: OwnerTripSchedule.Entry,
        ) = a.intervalSeconds == b.intervalSeconds && a.autoPause == b.autoPause && a.ultra == b.ultra
    }
}
