package com.personaltrack.fieldlab

import java.io.File

/**
 * Where field logs live: `<root>/fieldlog/<tripId>.ndjson`, plus `service.ndjson` for a service session that never
 * adopted a trip and `exits.ndjson` for the process-exit reasons. On the phone [root] is `noBackupFilesDir`: app-private, and outside Android's cloud auto-backup (which
 * would otherwise upload them, and skip the whole app's backup once past its 25 MB quota). [prune] keeps the folder
 * under [maxTotalBytes] by deleting the least recently written logs first.
 */
class FieldLogFiles(
    root: File,
    private val maxTotalBytes: Long = DEFAULT_MAX_TOTAL_BYTES,
) {
    val dir = File(root, "fieldlog")

    fun forTrip(tripId: Long): File = File(dir, "$tripId.ndjson")

    val serviceLog: File get() = File(dir, "service.ndjson")

    /** Process-exit reasons of every run ([ExitReasonCapture]); global, tiny, never pruned. */
    val exitLog: File get() = File(dir, "exits.ndjson")

    fun all(): List<File> = dir.listFiles { f -> f.isFile && f.name.endsWith(".ndjson") }.orEmpty().sortedBy { it.name }

    /** Deletes the oldest logs (never [keep]) until the folder holds at most [maxTotalBytes]. */
    fun prune(keep: File? = null) {
        val files = all().sortedBy { it.lastModified() }
        var total = files.sumOf { it.length() }
        for (f in files) {
            if (total <= maxTotalBytes) return
            if (f == keep || f.name == exitLog.name) continue
            val size = f.length()
            if (f.delete()) total -= size
        }
    }

    companion object {
        /** About 35 ten-hour trips at 1 Hz. */
        const val DEFAULT_MAX_TOTAL_BYTES = 500L * 1024 * 1024
    }
}
