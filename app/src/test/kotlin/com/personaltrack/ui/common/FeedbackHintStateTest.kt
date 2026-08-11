package com.personaltrack.ui.common

import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Pure-logic tests for [FeedbackHintState]: the gate, single-message replacement, and auto-dismiss. */
class FeedbackHintStateTest {
    @Test
    fun `show is a no-op when hints are disabled`() =
        runTest {
            val state = FeedbackHintState(TestScope(StandardTestDispatcher(testScheduler))) { false }

            state.show("hello")

            assertNull(state.message)
        }

    @Test
    fun `show sets the message when hints are enabled`() =
        runTest {
            val state = FeedbackHintState(TestScope(StandardTestDispatcher(testScheduler))) { true }

            state.show("hello")

            assertEquals("hello", state.message)
        }

    @Test
    fun `a new show replaces the previous message, only one shown at a time`() =
        runTest {
            val state = FeedbackHintState(TestScope(StandardTestDispatcher(testScheduler))) { true }

            state.show("first")
            state.show("second")

            assertEquals("second", state.message)
        }

    @Test
    fun `dismiss clears the message immediately`() =
        runTest {
            val state = FeedbackHintState(TestScope(StandardTestDispatcher(testScheduler))) { true }

            state.show("hello")
            state.dismiss()

            assertNull(state.message)
        }

    @Test
    fun `message auto-clears after 3s`() =
        runTest {
            val state = FeedbackHintState(TestScope(StandardTestDispatcher(testScheduler))) { true }

            state.show("hello")
            assertEquals("hello", state.message)

            testScheduler.advanceTimeBy(3_001)
            testScheduler.runCurrent()

            assertNull(state.message)
        }

    @Test
    fun `force bypasses the gate`() =
        runTest {
            val state = FeedbackHintState(TestScope(StandardTestDispatcher(testScheduler))) { false }

            state.show("hello", force = true)

            assertEquals("hello", state.message)
        }
}
