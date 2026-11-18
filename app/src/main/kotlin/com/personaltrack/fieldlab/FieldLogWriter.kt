package com.personaltrack.fieldlab

import java.io.BufferedWriter
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStreamWriter

/**
 * Append-only NDJSON file of one trip's field log ([FieldLogSession]). Writes go to a 64 KB buffer, flushed when
 * [flushEveryMillis] has passed since the last flush (checked on each append, so at most that much is lost to a
 * process kill), on [flush] (auto-pause, stop) and on [close].
 *
 * Bounded: once the file would pass [capBytes], one `{"t":"cap"}` record is written and every later fix record is
 * dropped; the rarer records (settings, auto-pause, lifecycle, battery) are kept up to [capBytes] plus
 * [ESSENTIAL_RESERVE_BYTES], so a capped log still tells what happened. A resumed trip appends to the same file and the
 * cap counts what it already holds. Lines are ASCII ([FieldLogJson]), so a char is a byte.
 */
class FieldLogWriter(
    private val file: File,
    private val capBytes: Long = DEFAULT_CAP_BYTES,
    private val flushEveryMillis: Long = DEFAULT_FLUSH_EVERY_MILLIS,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private var writer: BufferedWriter? = null
    private var written: Long = 0
    private var lastFlush: Long = 0

    /** True once fix records are being dropped. */
    var capped: Boolean = false
        private set

    /** Fix records dropped since the cap. */
    var droppedFixes: Long = 0
        private set

    /** Appends [line] (no trailing newline); [essential] records survive the fix cap. */
    fun append(
        line: String,
        essential: Boolean = true,
    ) {
        val out = open()
        val bytes = line.length + 1L
        if (!essential && (capped || written + bytes > capBytes)) {
            if (!capped) {
                capped = true
                write(out, FieldLogJson.line("t" to "cap", "w" to clock(), "cap_bytes" to capBytes))
            }
            droppedFixes++
            return
        }
        if (written + bytes > capBytes + ESSENTIAL_RESERVE_BYTES) return
        write(out, line)
        val now = clock()
        if (now - lastFlush >= flushEveryMillis) flush()
    }

    fun flush() {
        writer?.flush()
        lastFlush = clock()
    }

    fun close() {
        writer?.let {
            it.flush()
            it.close()
        }
        writer = null
    }

    private fun write(
        out: BufferedWriter,
        line: String,
    ) {
        out.write(line)
        out.write('\n'.code)
        written += line.length + 1L
    }

    private fun open(): BufferedWriter =
        writer ?: run {
            file.parentFile?.mkdirs()
            written = if (file.exists()) file.length() else 0L
            lastFlush = clock()
            BufferedWriter(OutputStreamWriter(FileOutputStream(file, true), Charsets.US_ASCII), BUFFER_CHARS).also { writer = it }
        }

    companion object {
        /** 10 h at 1 Hz is about 13 MB ([FieldLogWriterTest]); the cap only stops a runaway. */
        const val DEFAULT_CAP_BYTES = 50L * 1024 * 1024
        const val ESSENTIAL_RESERVE_BYTES = 1L * 1024 * 1024
        const val DEFAULT_FLUSH_EVERY_MILLIS = 30_000L
        private const val BUFFER_CHARS = 64 * 1024
    }
}
