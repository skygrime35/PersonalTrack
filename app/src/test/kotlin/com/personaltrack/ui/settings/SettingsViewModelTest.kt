package com.personaltrack.ui.settings

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import com.personaltrack.core.HudMetric
import com.personaltrack.data.backup.BackupManager
import com.personaltrack.data.db.PersonalTrackDatabase
import com.personaltrack.data.settings.RecommendedTrackingSettings
import com.personaltrack.data.settings.RecordingSettings
import com.personaltrack.data.settings.SettingsRepository
import com.personaltrack.fieldlab.RandomSettingsMode
import com.personaltrack.testing.MainDispatcherRule
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File

@RunWith(RobolectricTestRunner::class)
class SettingsViewModelTest {
    private val testDispatcher = StandardTestDispatcher()

    @get:Rule
    val main = MainDispatcherRule(testDispatcher)

    @get:Rule
    val tmpFolder = TemporaryFolder()

    // The preferencesDataStore delegate is a process-wide singleton; each test gets its own store.
    // Scoped to testDispatcher (not Dispatchers.IO) so advanceUntilIdle() deterministically flushes writes.
    private val dataStoreScope = main.scope()

    private fun newSettingsRepository(context: Context): SettingsRepository {
        val store =
            PreferenceDataStoreFactory.create(scope = dataStoreScope) {
                File(tmpFolder.root, "settings.preferences_pb")
            }
        return SettingsRepository(context, store)
    }

    private fun newViewModel(
        database: PersonalTrackDatabase,
        settings: SettingsRepository,
        random: RandomSettingsMode? = null,
    ): SettingsViewModel {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return main.register(SettingsViewModel(settings, BackupManager(context, database), random))
    }

    private fun newRandomMode(settings: SettingsRepository): RandomSettingsMode {
        val store =
            PreferenceDataStoreFactory.create(scope = dataStoreScope) {
                File(tmpFolder.root, "field_lab.preferences_pb")
            }
        return RandomSettingsMode(store, settings, dataStoreScope)
    }

    private val custom = RecordingSettings(intervalSeconds = 12, ultraPrecision = true, autoPause = false)

    @Test
    fun `restoreRecommendedTrackingSettings writes the three recommended values`() =
        runTest(testDispatcher) {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val database = PersonalTrackDatabase.build(context).also { main.closeAtEnd(it::close) }
            val settings = newSettingsRepository(context)
            val viewModel = newViewModel(database, settings)
            settings.setRecordingSettings(custom)
            testDispatcher.scheduler.advanceUntilIdle()

            viewModel.restoreRecommendedTrackingSettings()
            testDispatcher.scheduler.advanceUntilIdle()

            assertEquals(RecommendedTrackingSettings.settings, settings.recordingSettings.first { it != custom })
        }

    @Test
    fun `restoreRecommendedTrackingSettings turns the random mode off in a field lab build`() =
        runTest(testDispatcher) {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val database = PersonalTrackDatabase.build(context).also { main.closeAtEnd(it::close) }
            val settings = newSettingsRepository(context)
            val random = newRandomMode(settings)
            val viewModel = newViewModel(database, settings, random)
            random.setEnabled(true)
            settings.setRecordingSettings(custom)
            testDispatcher.scheduler.advanceUntilIdle()
            assertTrue(random.state.first().enabled)

            viewModel.restoreRecommendedTrackingSettings()
            testDispatcher.scheduler.advanceUntilIdle()

            assertEquals(RecommendedTrackingSettings.settings, settings.recordingSettings.first { it != custom })
            assertEquals(false, random.state.first { !it.enabled }.enabled)
        }

    @Test
    fun `restoreRecommendedTrackingSettings leaves the random mode untouched when it is not wired`() =
        runTest(testDispatcher) {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val database = PersonalTrackDatabase.build(context).also { main.closeAtEnd(it::close) }
            val settings = newSettingsRepository(context)
            val random = newRandomMode(settings)
            val viewModel = newViewModel(database, settings, null)
            random.setEnabled(true)
            testDispatcher.scheduler.advanceUntilIdle()

            viewModel.restoreRecommendedTrackingSettings()
            testDispatcher.scheduler.advanceUntilIdle()

            assertEquals(RecommendedTrackingSettings.settings, settings.recordingSettings.first())
            assertTrue(random.state.first().enabled)
        }

    @Test
    fun `setIntervalSeconds and setAutoPauseEnabled write through to SettingsRepository`() =
        runTest(testDispatcher) {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val database = PersonalTrackDatabase.build(context).also { main.closeAtEnd(it::close) }
            val settings = newSettingsRepository(context)
            val viewModel = newViewModel(database, settings)

            viewModel.setIntervalSeconds(3)
            testDispatcher.scheduler.advanceUntilIdle()
            // DataStore commits asynchronously — await the emission instead of reading instantly.
            assertEquals(3, settings.intervalSeconds.first { it == 3 })

            viewModel.setAutoPauseEnabled(false)
            testDispatcher.scheduler.advanceUntilIdle()
            assertEquals(false, settings.autoPauseEnabled.first { !it })
        }

    @Test
    fun `setMap3dEnabled writes through to SettingsRepository's map3dEnabled flow`() =
        runTest(testDispatcher) {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val database = PersonalTrackDatabase.build(context).also { main.closeAtEnd(it::close) }
            val settings = newSettingsRepository(context)
            val viewModel = newViewModel(database, settings)

            assertEquals(false, settings.map3dEnabled.first())

            viewModel.setMap3dEnabled(true)
            testDispatcher.scheduler.advanceUntilIdle()
            assertEquals(true, settings.map3dEnabled.first { it })
        }

    @Test
    fun `setHudMetrics writes through to SettingsRepository's hudMetrics flow`() =
        runTest(testDispatcher) {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val database = PersonalTrackDatabase.build(context).also { main.closeAtEnd(it::close) }
            val settings = newSettingsRepository(context)
            val viewModel = newViewModel(database, settings)

            assertEquals(SettingsRepository.DEFAULT_HUD_METRICS, settings.hudMetrics.first())

            val newMetrics = listOf(HudMetric.DISTANCE, HudMetric.TOP_SPEED)
            viewModel.setHudMetrics(newMetrics)
            testDispatcher.scheduler.advanceUntilIdle()
            assertEquals(newMetrics, settings.hudMetrics.first { it == newMetrics })
        }

    @Test
    fun `setLegendShowUnits writes through to SettingsRepository's legendShowUnits flow`() =
        runTest(testDispatcher) {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val database = PersonalTrackDatabase.build(context).also { main.closeAtEnd(it::close) }
            val settings = newSettingsRepository(context)
            val viewModel = newViewModel(database, settings)

            assertEquals(true, settings.legendShowUnits.first())

            viewModel.setLegendShowUnits(false)
            testDispatcher.scheduler.advanceUntilIdle()
            assertEquals(false, settings.legendShowUnits.first { !it })
        }

    @Test
    fun `setMapMenuLabels writes through to SettingsRepository's mapMenuLabels flow`() =
        runTest(testDispatcher) {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val database = PersonalTrackDatabase.build(context).also { main.closeAtEnd(it::close) }
            val settings = newSettingsRepository(context)
            val viewModel = newViewModel(database, settings)

            assertEquals(true, settings.mapMenuLabels.first())

            viewModel.setMapMenuLabels(false)
            testDispatcher.scheduler.advanceUntilIdle()
            assertEquals(false, settings.mapMenuLabels.first { !it })
        }

    @Test
    fun `setSmoothedTracksEnabled writes through to SettingsRepository's smoothedTracksEnabled flow`() =
        runTest(testDispatcher) {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val database = PersonalTrackDatabase.build(context).also { main.closeAtEnd(it::close) }
            val settings = newSettingsRepository(context)
            val viewModel = newViewModel(database, settings)

            assertEquals(true, settings.smoothedTracksEnabled.first())

            viewModel.setSmoothedTracksEnabled(false)
            testDispatcher.scheduler.advanceUntilIdle()
            assertEquals(false, settings.smoothedTracksEnabled.first { !it })
        }

    @Test
    fun `exportBackup emits ExportSuccess`() =
        runTest(testDispatcher) {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val database = PersonalTrackDatabase.build(context).also { main.closeAtEnd(it::close) }
            database.openHelper.writableDatabase
            val viewModel = newViewModel(database, newSettingsRepository(context))

            val events = mutableListOf<SettingsEvent>()
            val job = launch { viewModel.events.collect { events.add(it) } }

            viewModel.exportBackup(ByteArrayOutputStream())
            testDispatcher.scheduler.advanceUntilIdle()

            assertTrue(events.any { it is SettingsEvent.ExportSuccess })

            job.cancel()
        }

    @Test
    fun `restoreBackup on an invalid archive emits RestoreInvalid, not a crash`() =
        runTest(testDispatcher) {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val database = PersonalTrackDatabase.build(context).also { main.closeAtEnd(it::close) }
            database.openHelper.writableDatabase
            val viewModel = newViewModel(database, newSettingsRepository(context))

            val events = mutableListOf<SettingsEvent>()
            val job = launch { viewModel.events.collect { events.add(it) } }

            viewModel.restoreBackup(ByteArrayInputStream("not a zip file".toByteArray()))
            testDispatcher.scheduler.advanceUntilIdle()

            assertTrue(events.any { it is SettingsEvent.RestoreInvalid })

            job.cancel()
        }
}
