package com.personaltrack.fieldlab

import java.io.File

/**
 * The preprod default uncaught-exception handler ([install], by [FieldLab]): on a crash it first [flush]es the
 * recording's field log (its buffer holds up to 30 s of fixes a process death would lose), then appends one `crash`
 * record ([record]) to [file] (`fieldlog/exits.ndjson`, in both export archives) and hands the exception to the handler
 * it replaced, which kills the process as before. A failure of its own (full disk, a flush racing the main thread) is
 * swallowed: the previous handler always runs. The file stops growing at [maxBytes], like [ExitReasonCapture].
 */
class CrashCapture(
    private val file: File,
    private val build: FieldLogRecords.BuildInfo,
    private val flush: () -> Unit = {},
    private val clock: () -> Long = System::currentTimeMillis,
    private val maxBytes: Long = ExitReasonCapture.MAX_BYTES,
) : Thread.UncaughtExceptionHandler {
    private var previous: Thread.UncaughtExceptionHandler? = null

    /** Becomes the default handler, chaining to the one in place. */
    fun install() {
        previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler(this)
    }

    override fun uncaughtException(
        thread: Thread,
        throwable: Throwable,
    ) {
        try {
            runCatching(flush)
            val line = record(clock(), thread.name, throwable, build) + "\n"
            synchronized(this) {
                if (file.length() + line.length <= maxBytes) {
                    file.parentFile?.mkdirs()
                    file.appendText(line, Charsets.US_ASCII)
                }
            }
        } catch (ignored: Throwable) {
            // A diagnostic: never stands between the crash and the previous handler.
        } finally {
            previous?.uncaughtException(thread, throwable)
        }
    }

    companion object {
        /** Longest stack kept: the deepest frames (the cause chain's tail) are the ones dropped. */
        const val MAX_STACK_CHARS = 8 * 1024

        /** The `crash` record of [throwable] on thread [threadName] ([FieldLogRecords] documents the fields). */
        fun record(
            w: Long,
            threadName: String,
            throwable: Throwable,
            build: FieldLogRecords.BuildInfo,
        ): String {
            val stack = throwable.stackTraceToString()
            return FieldLogJson.line(
                "t" to "crash",
                "w" to w,
                "thread" to threadName,
                "exc" to throwable.javaClass.name,
                "msg" to throwable.message?.take(MAX_MESSAGE_CHARS),
                "version" to build.versionName,
                "code" to build.versionCode,
                "sha" to build.sha,
                "stack" to stack.take(MAX_STACK_CHARS),
                "truncated" to (stack.length > MAX_STACK_CHARS).takeIf { it },
            )
        }

        private const val MAX_MESSAGE_CHARS = 512
    }
}
