package com.personaltrack.fieldlab

import com.personaltrack.BuildConfig
import com.personaltrack.data.settings.RecordingSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipInputStream

class FieldLabZipTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val build = FieldLogRecords.BuildInfo("0.25.11-preprod", 83, "abc1234", "preprod", "Google Pixel 8", 35, "15")

    private fun entries(bytes: ByteArray): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            generateSequence { zip.nextEntry }.forEach { out[it.name] = zip.readBytes().toString(Charsets.UTF_8) }
        }
        return out
    }

    private fun log(name: String): File =
        File(tmp.root, name).apply {
            writeText(
                FieldLogRecords.session(1, 42, build) + "\n" +
                    FieldLogRecords.settings(2, "start", RecordingSettings(7, false, true)) + "\n" +
                    FieldLogRecords.settings(3, "random", RecordingSettings(3, true, false)) + "\n",
            )
        }

    @Test
    fun `trip archive holds the GPX, the log and a manifest with the settings at start`() {
        val log = log("42.ndjson")
        val manifest = FieldLabZip.manifest(build, 99, RecordingSettings(3, true, false), 42, listOf(log))
        val bytes = ByteArrayOutputStream().also { out -> FieldLabZip.writeTrip(out, { it.write("<gpx/>".toByteArray()) }, log, manifest) }
        val entries = entries(bytes.toByteArray())
        assertEquals(listOf(FieldLabZip.ENTRY_GPX, FieldLabZip.ENTRY_LOG, FieldLabZip.ENTRY_MANIFEST), entries.keys.toList())
        assertEquals("<gpx/>", entries[FieldLabZip.ENTRY_GPX])
        assertEquals(log.readText(), entries[FieldLabZip.ENTRY_LOG])
        val m = entries.getValue(FieldLabZip.ENTRY_MANIFEST)
        assertTrue(m, m.contains("\"trip\":42"))
        assertTrue(m, m.contains("\"sha\":\"abc1234\""))
        assertTrue(m, m.contains("\"device\":\"Google Pixel 8\""))
        assertTrue(m, m.contains("\"android\":\"15\""))
        assertTrue(m, m.contains("\"settings_at_start\":{\"t\":\"settings\",\"w\":2,\"src\":\"start\",\"interval\":7"))
        assertTrue(m, m.contains("\"settings_now\":{\"t\":\"settings\",\"w\":99,\"src\":\"export\",\"interval\":3"))
    }

    @Test
    fun `trip archive adds the exit log when present and the all-logs archive carries it`() {
        val log = log("42.ndjson")
        val exits =
            File(
                tmp.root,
                "exits.ndjson",
            ).apply { writeText(ExitReasons.record(1, ExitInfo(2, 10, 0, 100, 1, 2, null, "p")) + "\n") }
        val manifest = FieldLabZip.manifest(build, 99, RecordingSettings(3, true, false), 42, listOf(log, exits))
        val trip = ByteArrayOutputStream().also { FieldLabZip.writeTrip(it, { out -> out.write(1) }, log, manifest, exits) }
        val entries = entries(trip.toByteArray())
        assertEquals(
            listOf(FieldLabZip.ENTRY_GPX, FieldLabZip.ENTRY_LOG, FieldLabZip.ENTRY_EXITS, FieldLabZip.ENTRY_MANIFEST),
            entries.keys.toList(),
        )
        assertEquals(exits.readText(), entries[FieldLabZip.ENTRY_EXITS])
        assertTrue(entries.getValue(FieldLabZip.ENTRY_MANIFEST).contains("\"file\":\"exits.ndjson\""))
        val all = ByteArrayOutputStream().also { FieldLabZip.writeAll(it, listOf(log, exits), manifest) }
        assertTrue(entries(all.toByteArray()).containsKey("fieldlog/exits.ndjson"))
    }

    @Test
    fun `trip archive without a log has no log entry`() {
        val manifest = FieldLabZip.manifest(build, 99, RecordingSettings(7, false, true), 5, emptyList())
        val bytes = ByteArrayOutputStream().also { out -> FieldLabZip.writeTrip(out, { it.write(1) }, null, manifest) }
        assertFalse(FieldLabZip.ENTRY_LOG in entries(bytes.toByteArray()))
    }

    @Test
    fun `all-logs archive holds every log under fieldlog`() {
        val logs = listOf(log("1.ndjson"), log("2.ndjson"))
        val manifest = FieldLabZip.manifest(build, 99, RecordingSettings(7, false, true), null, logs)
        val bytes = ByteArrayOutputStream().also { FieldLabZip.writeAll(it, logs, manifest) }
        val entries = entries(bytes.toByteArray())
        assertEquals(setOf("fieldlog/1.ndjson", "fieldlog/2.ndjson", FieldLabZip.ENTRY_MANIFEST), entries.keys)
        assertTrue(entries.getValue(FieldLabZip.ENTRY_MANIFEST).contains("\"file\":\"2.ndjson\""))
    }

    @Test
    fun `prune deletes the oldest logs first and never the kept one`() {
        val files = FieldLogFiles(tmp.root, maxTotalBytes = 250)
        files.dir.mkdirs()
        val logs =
            (1..4L).map { id ->
                files.forTrip(id).apply {
                    writeText("x".repeat(100))
                    setLastModified(id * 10_000)
                }
            }
        files.prune(keep = logs[0])
        assertEquals(listOf("1.ndjson", "4.ndjson"), files.all().map { it.name })
    }

    /** The feature flag: on in the preprod build type only (run under testReleaseUnitTest and testPreprodUnitTest too). */
    @Test
    fun `field lab is on in preprod only`() {
        assertEquals(BuildConfig.BUILD_TYPE == "preprod", BuildConfig.FIELD_LAB)
    }
}
