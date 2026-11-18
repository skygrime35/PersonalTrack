package com.personaltrack.fieldlab

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class CrashCaptureTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val defaultHandler = Thread.getDefaultUncaughtExceptionHandler()

    @After
    fun restoreDefaultHandler() = Thread.setDefaultUncaughtExceptionHandler(defaultHandler)

    private val build = FieldLogRecords.BuildInfo("0.27.2-preprod", 87, "2cd4d49", "preprod", "Phone X", 36, "16")

    private fun exitLog() = File(tmp.root, "fieldlog/exits.ndjson")

    @Test
    fun `record carries the build, the thread, the exception and its whole stack`() {
        val error = IllegalArgumentException("Cannot round NaN value.", IllegalStateException("inner"))
        val line = CrashCapture.record(5, "main", error, build)
        assertTrue(
            line,
            line.startsWith(
                "{\"t\":\"crash\",\"w\":5,\"thread\":\"main\",\"exc\":\"java.lang.IllegalArgumentException\"," +
                    "\"msg\":\"Cannot round NaN value.\",\"version\":\"0.27.2-preprod\",\"code\":87,\"sha\":\"2cd4d49\"," +
                    "\"stack\":\"java.lang.IllegalArgumentException: Cannot round NaN value.\\n\\u0009at ",
            ),
        )
        assertTrue(line.contains("Caused by: java.lang.IllegalStateException: inner"))
        assertFalse(line.contains("\"truncated\""))
        assertFalse(line.contains('\n'))
    }

    @Test
    fun `a deep stack is cut at the cap and flagged, the message too`() {
        fun recurse(depth: Int): Nothing = if (depth == 0) throw IllegalStateException("x".repeat(2_000)) else recurse(depth - 1)
        val error = runCatching { recurse(400) }.exceptionOrNull()!!
        assertTrue(error.stackTraceToString().length > CrashCapture.MAX_STACK_CHARS)
        val line = CrashCapture.record(1, "worker", error, build)
        assertTrue(line.endsWith(",\"truncated\":true}"))
        assertTrue(line.contains("\"msg\":\"${"x".repeat(512)}\","))
        val stack = line.substringAfter("\"stack\":\"").substringBefore("\",\"truncated\"")
        assertEquals(CrashCapture.MAX_STACK_CHARS, stack.replace("\\n", "\n").replace("\\u0009", "\t").length)
    }

    @Test
    fun `installed, it flushes, appends the record and hands the crash to the handler it replaced`() {
        var chained: Throwable? = null
        var flushed = 0
        Thread.setDefaultUncaughtExceptionHandler { _, e -> chained = e }
        CrashCapture(exitLog(), build, flush = { flushed++ }, clock = { 42 }).install()
        exitLog().parentFile!!.mkdirs()
        exitLog().writeText("{\"t\":\"exit\"}\n")

        val boom = IllegalStateException("boom")
        Thread.getDefaultUncaughtExceptionHandler()!!.uncaughtException(Thread.currentThread(), boom)

        assertSame(boom, chained)
        assertEquals(1, flushed)
        val lines = exitLog().readLines()
        assertEquals(2, lines.size)
        assertTrue(lines[1], lines[1].startsWith("{\"t\":\"crash\",\"w\":42,\"thread\":\"${Thread.currentThread().name}\""))
    }

    @Test
    fun `a failing flush or a full log never keeps the crash from the previous handler`() {
        var chained = 0
        Thread.setDefaultUncaughtExceptionHandler { _, _ -> chained++ }
        CrashCapture(exitLog(), build, flush = { error("flush failed") }).install()
        Thread.getDefaultUncaughtExceptionHandler()!!.uncaughtException(Thread.currentThread(), RuntimeException("a"))
        assertEquals(1, chained)
        assertEquals(1, exitLog().readLines().size)

        val capped = File(tmp.root, "capped.ndjson").apply { writeText("x".repeat(100)) }
        CrashCapture(capped, build, maxBytes = 150).uncaughtException(Thread.currentThread(), RuntimeException("b"))
        assertEquals(100L, capped.length())
    }
}
