package com.personaltrack.fieldlab

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import kotlinx.coroutines.flow.first
import java.io.File

/**
 * At process start, appends one `exit` record ([ExitReasons.record]) per process death the system reports since the last
 * run to [file] (`fieldlog/exits.ndjson`), then persists the newest timestamp in [store] so each death is logged once.
 * [read] is the platform call (API 30+; empty below), kept out so the logic stays JVM-testable. The file is tiny, never
 * pruned, and simply stops growing at [maxBytes].
 */
class ExitReasonCapture(
    private val store: DataStore<Preferences>,
    private val file: File,
    private val read: () -> List<ExitInfo>,
    private val clock: () -> Long = System::currentTimeMillis,
    private val maxBytes: Long = MAX_BYTES,
) {
    private val lastTs = longPreferencesKey("exit_reasons_last_ts")

    /** Returns the number of records written. */
    suspend fun capture(): Int {
        val fresh = ExitReasons.newer(read(), store.data.first()[lastTs])
        if (fresh.isEmpty()) return 0
        file.parentFile?.mkdirs()
        var written = 0
        for (info in fresh) {
            val line = ExitReasons.record(clock(), info) + "\n"
            if (file.length() + line.length > maxBytes) break
            file.appendText(line, Charsets.US_ASCII)
            written++
        }
        store.edit { it[lastTs] = fresh.last().timestamp }
        return written
    }

    companion object {
        const val MAX_BYTES = 1024L * 1024
    }
}
