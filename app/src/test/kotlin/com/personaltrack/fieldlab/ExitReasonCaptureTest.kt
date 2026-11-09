package com.personaltrack.fieldlab

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ExitReasonCaptureTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun info(
        ts: Long,
        reason: Int = 10,
        desc: String? = null,
    ) = ExitInfo(ts, reason, 0, 100, 1200, 3400, desc, "com.personaltrack.preprod")

    @Test
    fun `reason names map the public codes and flag the unknown ones`() {
        assertEquals("user_requested", ExitReasons.reasonName(10))
        assertEquals("low_memory", ExitReasons.reasonName(3))
        assertEquals("freezer", ExitReasons.reasonName(14))
        assertEquals("unmapped", ExitReasons.reasonName(99))
    }

    @Test
    fun `newer keeps strictly newer entries oldest first`() {
        val all = listOf(info(300), info(100), info(200))
        assertEquals(listOf(100L, 200L, 300L), ExitReasons.newer(all, null).map { it.timestamp })
        assertEquals(listOf(300L), ExitReasons.newer(all, 200).map { it.timestamp })
        assertTrue(ExitReasons.newer(all, 300).isEmpty())
    }

    @Test
    fun `record carries the fields and escapes the description`() {
        val line = ExitReasons.record(5, info(7, reason = 3, desc = "kill \"x\" \u00e9"))
        assertEquals(
            "{\"t\":\"exit\",\"w\":5,\"ts\":7,\"reason\":\"low_memory\",\"code\":3,\"status\":0,\"importance\":100," +
                "\"pss\":1200,\"rss\":3400,\"desc\":\"kill \\\"x\\\" \\u00e9\",\"proc\":\"com.personaltrack.preprod\"}",
            line,
        )
    }

    @Test
    fun `capture logs each death once across runs`() =
        runTest {
            val store = PreferenceDataStoreFactory.create(scope = backgroundScope) { File(tmp.root, "s.preferences_pb") }
            val file = File(tmp.root, "fieldlog/exits.ndjson")
            var entries = listOf(info(100), info(200))
            val capture = ExitReasonCapture(store, file, { entries }, { 1000 })
            assertEquals(2, capture.capture())
            assertEquals(0, capture.capture())
            entries = entries + info(300, reason = 2)
            assertEquals(1, capture.capture())
            val lines = file.readLines()
            assertEquals(3, lines.size)
            assertTrue(lines.last(), lines.last().contains("\"ts\":300") && lines.last().contains("\"reason\":\"signaled\""))
        }

    @Test
    fun `capture stops writing at the size cap`() =
        runTest {
            val store = PreferenceDataStoreFactory.create(scope = backgroundScope) { File(tmp.root, "s.preferences_pb") }
            val file = File(tmp.root, "exits.ndjson")
            val one = ExitReasons.record(1000, info(1)).length + 1L
            val capture = ExitReasonCapture(store, file, { listOf(info(1), info(2), info(3)) }, { 1000 }, maxBytes = one * 2)
            assertEquals(2, capture.capture())
            assertEquals(2, file.readLines().size)
        }
}
