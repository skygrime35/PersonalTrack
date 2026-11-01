package com.personaltrack.fieldlab

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.test.core.app.ApplicationProvider
import com.personaltrack.data.settings.RecordingSettings
import com.personaltrack.data.settings.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
class RandomSettingsModeTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun store(
        scope: CoroutineScope,
        name: String,
    ): DataStore<Preferences> = PreferenceDataStoreFactory.create(scope = scope) { File(tmp.root, "$name.preferences_pb") }

    private fun TestScope.settings() =
        SettingsRepository(ApplicationProvider.getApplicationContext<Context>(), store(backgroundScope, "settings"))

    @Test
    fun `delays are uniform over 20 to 60 minutes`() {
        val random = Random(7)
        val delays = List(20_000) { RandomSettingsPlanner.nextDelayMillis(random) }
        assertTrue(delays.all { it in RandomSettingsPlanner.MIN_DELAY_MILLIS..RandomSettingsPlanner.MAX_DELAY_MILLIS })
        assertTrue(delays.min() < 21 * 60_000L && delays.max() > 59 * 60_000L)
        assertEquals(40 * 60_000.0, delays.average(), 30_000.0)
        val quarters = delays.groupingBy { ((it - RandomSettingsPlanner.MIN_DELAY_MILLIS) / (10 * 60_000L)).coerceAtMost(3) }.eachCount()
        quarters.values.forEach { assertEquals(5_000.0, it.toDouble(), 400.0) }
    }

    @Test
    fun `never the combination in force, every other one reachable`() {
        val random = Random(3)
        assertEquals(12, RandomSettingsPlanner.COMBINATIONS.toSet().size)
        RandomSettingsPlanner.COMBINATIONS.forEach { current ->
            val drawn = List(500) { RandomSettingsPlanner.nextCombination(random, current) }
            assertFalse(current in drawn)
            assertEquals(11, drawn.toSet().size)
        }
    }

    @Test
    fun `due change applies through SettingsRepository and reschedules, schedule survives a restart`() =
        runTest {
            val settings = settings()
            val modeStore = store(backgroundScope, "field_lab")
            val clock = { testScheduler.currentTime }
            val first = RandomSettingsMode(modeStore, settings, backgroundScope, clock, Random(1))
            first.setEnabled(true)
            val scheduled = first.state.first()
            assertTrue(scheduled.enabled)
            val due = scheduled.nextChangeAtMillis!!
            assertTrue(due - clock() in RandomSettingsPlanner.MIN_DELAY_MILLIS..RandomSettingsPlanner.MAX_DELAY_MILLIS)

            // A process death: a new instance over the same store keeps the due time and applies it when due.
            val before = settings.recordingSettings.first()
            val restartedScope = CoroutineScope(backgroundScope.coroutineContext)
            val restarted = RandomSettingsMode(modeStore, settings, restartedScope, clock, Random(2))
            assertEquals(scheduled, restarted.state.first())
            restarted.start()
            advanceTimeBy(due - clock() - 1)
            runCurrent()
            assertEquals(before, settings.recordingSettings.first())
            advanceTimeBy(2)
            runCurrent()
            val applied = settings.recordingSettings.first()
            assertNotEquals(before, applied)
            assertEquals(applied.intervalSeconds, settings.intervalSeconds.first())
            assertEquals(applied.ultraPrecision, settings.ultraPrecisionEnabled.first())
            assertEquals(applied.autoPause, settings.autoPauseEnabled.first())
            assertTrue(restarted.consumeRandomMarker(applied))
            assertFalse("the marker is consumed once", restarted.consumeRandomMarker(applied))
            val next = restarted.state.first().nextChangeAtMillis!!
            assertTrue(next - clock() in RandomSettingsPlanner.MIN_DELAY_MILLIS..RandomSettingsPlanner.MAX_DELAY_MILLIS)
            restartedScope.cancel()
        }

    @Test
    fun `change now never repeats, disabled clears the schedule and stops applying`() =
        runTest {
            val settings = settings()
            val clock = { testScheduler.currentTime }
            val mode = RandomSettingsMode(store(backgroundScope, "field_lab"), settings, backgroundScope, clock, Random(5))
            mode.setEnabled(true)
            var previous: RecordingSettings = settings.recordingSettings.first()
            repeat(30) {
                val applied = mode.changeNow()
                assertNotEquals(previous, applied)
                assertEquals(applied, settings.recordingSettings.first())
                previous = applied
            }
            advanceTimeBy(RandomSettingsMode.MARKER_VALID_MILLIS + 1)
            assertFalse("a stale write is not attributed to the mode", mode.consumeRandomMarker(previous))
            mode.setEnabled(false)
            assertNull(mode.state.first().nextChangeAtMillis)
            advanceTimeBy(RandomSettingsPlanner.MAX_DELAY_MILLIS * 2)
            assertFalse(mode.applyIfDue())
            assertEquals(previous, settings.recordingSettings.first())
        }
}
