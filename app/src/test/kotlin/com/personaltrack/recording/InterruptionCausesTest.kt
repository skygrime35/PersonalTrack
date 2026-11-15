package com.personaltrack.recording

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InterruptionCausesTest {
    private fun cause(
        reason: Int,
        ts: Long = 5_000L,
    ) = InterruptionCauses.from(listOf(ExitRecord(ts, reason)), lastPointTs = 2_000L)

    @Test
    fun `crash, native crash and ANR map to CRASH`() {
        listOf(4, 5, 6).forEach { assertEquals(InterruptionCause.CRASH, cause(it)) }
    }

    @Test
    fun `user requested and user stopped map to USER_CLOSED`() {
        listOf(10, 11).forEach { assertEquals(InterruptionCause.USER_CLOSED, cause(it)) }
    }

    @Test
    fun `low memory, signaled, other, resource usage and freezer map to SYSTEM`() {
        listOf(2, 3, 9, 13, 14).forEach { assertEquals(InterruptionCause.SYSTEM, cause(it)) }
    }

    @Test
    fun `package updated maps to UPDATED`() = assertEquals(InterruptionCause.UPDATED, cause(16))

    @Test
    fun `uninformative reasons, no exit and exits older than the last point map to UNKNOWN`() {
        listOf(0, 1, 7).forEach { assertEquals(InterruptionCause.UNKNOWN, cause(it)) }
        assertEquals(InterruptionCause.UNKNOWN, InterruptionCauses.from(emptyList(), 2_000L))
        assertEquals(InterruptionCause.UNKNOWN, cause(4, ts = 1_000L))
    }

    @Test
    fun `the most recent exit after the last point wins`() {
        val exits = listOf(ExitRecord(3_000L, 4), ExitRecord(6_000L, 3), ExitRecord(1_000L, 10))
        assertEquals(InterruptionCause.SYSTEM, InterruptionCauses.from(exits, 2_000L))
    }

    @Test
    fun `only system and closed suggest the setup steps`() {
        assertTrue(InterruptionCause.SYSTEM.suggestsSetup)
        assertTrue(InterruptionCause.USER_CLOSED.suggestsSetup)
        assertFalse(InterruptionCause.CRASH.suggestsSetup)
        assertFalse(InterruptionCause.UPDATED.suggestsSetup)
        assertFalse(InterruptionCause.UNKNOWN.suggestsSetup)
    }

    @Test
    fun `notice round-trips and rejects malformed values`() {
        val notice = InterruptedRecordingNotice(7L, 123L, InterruptionCause.SYSTEM)
        assertEquals(notice, InterruptedRecordingNotice.decode(notice.encode()))
        assertEquals(InterruptionCause.UNKNOWN, InterruptedRecordingNotice.decode("7|123|FUTURE")!!.cause)
        assertNull(InterruptedRecordingNotice.decode("7|abc|SYSTEM"))
        assertNull(InterruptedRecordingNotice.decode("junk"))
        assertNull(InterruptedRecordingNotice.decode(null))
    }
}
