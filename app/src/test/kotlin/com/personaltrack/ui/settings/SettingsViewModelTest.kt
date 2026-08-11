package com.personaltrack.ui.settings

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.personaltrack.data.backup.BackupManager
import com.personaltrack.data.db.PersonalTrackDatabase
import com.personaltrack.data.settings.SettingsRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

@RunWith(RobolectricTestRunner::class)
class SettingsViewModelTest {
    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun newViewModel(database: PersonalTrackDatabase): SettingsViewModel {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return SettingsViewModel(SettingsRepository(context), BackupManager(context, database))
    }

    @Test
    fun `setIntervalSeconds and setAutoPauseEnabled write through to SettingsRepository`() =
        runTest(testDispatcher) {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val database = PersonalTrackDatabase.build(context)
            val settings = SettingsRepository(context)
            val viewModel = newViewModel(database)

            viewModel.setIntervalSeconds(30)
            testDispatcher.scheduler.advanceUntilIdle()
            // DataStore commits on its own internal IO scope — await the emission instead of reading instantly.
            assertEquals(30, settings.intervalSeconds.first { it == 30 })

            viewModel.setAutoPauseEnabled(false)
            testDispatcher.scheduler.advanceUntilIdle()
            assertEquals(false, settings.autoPauseEnabled.first { !it })

            database.close()
        }

    @Test
    fun `exportBackup emits ExportSuccess`() =
        runTest(testDispatcher) {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val database = PersonalTrackDatabase.build(context)
            database.openHelper.writableDatabase
            val viewModel = newViewModel(database)

            val events = mutableListOf<SettingsEvent>()
            val job = launch { viewModel.events.collect { events.add(it) } }

            viewModel.exportBackup(ByteArrayOutputStream())
            testDispatcher.scheduler.advanceUntilIdle()

            assertTrue(events.any { it is SettingsEvent.ExportSuccess })

            job.cancel()
            database.close()
        }

    @Test
    fun `restoreBackup on an invalid archive emits RestoreInvalid, not a crash`() =
        runTest(testDispatcher) {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val database = PersonalTrackDatabase.build(context)
            database.openHelper.writableDatabase
            val viewModel = newViewModel(database)

            val events = mutableListOf<SettingsEvent>()
            val job = launch { viewModel.events.collect { events.add(it) } }

            viewModel.restoreBackup(ByteArrayInputStream("not a zip file".toByteArray()))
            testDispatcher.scheduler.advanceUntilIdle()

            assertTrue(events.any { it is SettingsEvent.RestoreInvalid })

            job.cancel()
            database.close()
        }
}
