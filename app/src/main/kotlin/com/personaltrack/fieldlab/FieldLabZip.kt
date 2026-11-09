package com.personaltrack.fieldlab

import com.personaltrack.data.settings.RecordingSettings
import java.io.File
import java.io.FilterOutputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * The preprod export archives, pure JVM. A trip's: `trip.gpx` (the regular GPX export), `fieldlog.ndjson` (its field
 * log, absent when none was recorded) and `manifest.json`. All logs: `fieldlog/<name>.ndjson` for every log (`exits.ndjson` included) and
 * `manifest.json`. The manifest ([manifest]) carries the build, the device, the settings when the export ran and, per
 * trip, the first logged `settings` record (the settings at the start of its recording).
 */
object FieldLabZip {
    const val ENTRY_GPX = "trip.gpx"
    const val ENTRY_LOG = "fieldlog.ndjson"
    const val ENTRY_EXITS = "exits.ndjson"
    const val ENTRY_MANIFEST = "manifest.json"
    const val DIR_LOGS = "fieldlog/"

    fun writeTrip(
        out: OutputStream,
        writeGpx: (OutputStream) -> Unit,
        log: File?,
        manifest: String,
        exits: File? = null,
    ) {
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry(ENTRY_GPX))
            writeGpx(NonClosing(zip))
            zip.closeEntry()
            if (log != null && log.exists()) copy(zip, ENTRY_LOG, log)
            if (exits != null && exits.exists()) copy(zip, ENTRY_EXITS, exits)
            text(zip, ENTRY_MANIFEST, manifest)
        }
    }

    fun writeAll(
        out: OutputStream,
        logs: List<File>,
        manifest: String,
    ) {
        ZipOutputStream(out).use { zip ->
            logs.forEach { copy(zip, DIR_LOGS + it.name, it) }
            text(zip, ENTRY_MANIFEST, manifest)
        }
    }

    fun manifest(
        build: FieldLogRecords.BuildInfo,
        exportedAt: Long,
        current: RecordingSettings,
        tripId: Long?,
        logs: List<File>,
    ): String {
        val perLog =
            logs.joinToString(",", "[", "]") { f ->
                FieldLogJson.line(
                    "file" to f.name,
                    "bytes" to f.length(),
                    "settings_at_start" to firstSettingsRecord(f)?.let { FieldLogJson.RawJson(it) },
                )
            }
        return FieldLogJson.line(
            "format" to 1,
            "exported_at" to exportedAt,
            "trip" to tripId,
            "version" to build.versionName,
            "code" to build.versionCode,
            "sha" to build.sha,
            "build" to build.buildType,
            "device" to build.device,
            "android" to build.androidRelease,
            "sdk" to build.sdk,
            "settings_now" to FieldLogJson.RawJson(FieldLogRecords.settings(exportedAt, "export", current)),
            "logs" to FieldLogJson.RawJson(perLog),
        ) + "\n"
    }

    /** The first `settings` record of [log], verbatim, or null. */
    fun firstSettingsRecord(log: File): String? =
        if (!log.exists()) null else log.useLines { lines -> lines.firstOrNull { it.startsWith(SETTINGS_PREFIX) } }

    private fun copy(
        zip: ZipOutputStream,
        name: String,
        file: File,
    ) {
        zip.putNextEntry(ZipEntry(name))
        file.inputStream().use { it.copyTo(zip) }
        zip.closeEntry()
    }

    private fun text(
        zip: ZipOutputStream,
        name: String,
        content: String,
    ) {
        zip.putNextEntry(ZipEntry(name))
        zip.write(content.toByteArray(Charsets.UTF_8))
        zip.closeEntry()
    }

    private const val SETTINGS_PREFIX = "{\"t\":\"settings\""

    /** Lets a writer close what it was handed without closing the archive under it. */
    private class NonClosing(out: OutputStream) : FilterOutputStream(out) {
        override fun write(
            b: ByteArray,
            off: Int,
            len: Int,
        ) = out.write(b, off, len)

        override fun close() = flush()
    }
}
