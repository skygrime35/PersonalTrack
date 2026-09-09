package com.personaltrack.ui.settings

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import com.personaltrack.core.HudMetric
import com.personaltrack.data.backup.BackupManager
import com.personaltrack.data.db.PersonalTrackDatabase
import com.personaltrack.data.settings.LocationSource
import com.personaltrack.data.settings.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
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
    val tmpFolder = TemporaryFolder()

    // The preferencesDataStore delegate is a process-wide singleton; each test gets its own store.
    // Scoped to testDispatcher (not Dispatchers.IO) so advanceUntilIdle() deterministically flushes writes.
    private val dataStoreScope = CoroutineScope(testDispatcher + SupervisorJob())

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        dataStoreScope.cancel()
    }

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
    ): SettingsViewModel {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return SettingsViewModel(settings, BackupManager(context, database))
    }

    @Test
    fun `setIntervalSeconds and setAutoPauseEnabled write through to SettingsRepository`() =
        runTest(testDispatcher) {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val database = PersonalTrackDatabase.build(context)
            val settings = newSettingsRepository(context)
            val viewModel = newViewModel(database, settings)

            viewModel.setIntervalSeconds(3)
            testDispatcher.scheduler.advanceUntilIdle()
            // DataStore commits asynchronously — await the emission instead of reading instantly.
            assertEquals(3, settings.intervalSeconds.first { it == 3 })

            viewModel.setAutoPauseEnabled(false)
            testDispatcher.scheduler.advanceUntilIdle()
            assertEquals(false, settings.autoPauseEnabled.first { !it })

            database.close()
        }

    @Test
    fun `setMap3dEnabled writes through to SettingsRepository's map3dEnabled flow`() =
        runTest(testDispatcher) {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val database = PersonalTrackDatabase.build(context)
            val settings = newSettingsRepository(context)
            val viewModel = newViewModel(database, settings)

            assertEquals(false, settings.map3dEnabled.first())

            viewModel.setMap3dEnabled(true)
            testDispatcher.scheduler.advanceUntilIdle()
            assertEquals(true, settings.map3dEnabled.first { it })

            database.close()
        }

    @Test
    fun `setHudMetrics writes through to SettingsRepository's hudMetrics flow`() =
        runTest(testDispatcher) {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val database = PersonalTrackDatabase.build(context)
            val settings = newSettingsRepository(context)
            val viewModel = newViewModel(database, settings)

            assertEquals(SettingsRepository.DEFAULT_HUD_METRICS, settings.hudMetrics.first())

            val newMetrics = listOf(HudMetric.DISTANCE, HudMetric.TOP_SPEED)
            viewModel.setHudMetrics(newMetrics)
            testDispatcher.scheduler.advanceUntilIdle()
            assertEquals(newMetrics, settings.hudMetrics.first { it == newMetrics })

            database.close()
        }

    @Test
    fun `setLegendShowUnits writes through to SettingsRepository's legendShowUnits flow`() =
        runTest(testDispatcher) {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val database = PersonalTrackDatabase.build(context)
            val settings = newSettingsRepository(context)
            val viewModel = newViewModel(database, settings)

            assertEquals(true, settings.legendShowUnits.first())

            viewModel.setLegendShowUnits(false)
            testDispatcher.scheduler.advanceUntilIdle()
            assertEquals(false, settings.legendShowUnits.first { !it })

            database.close()
        }

    @Test
    fun `setMapMenuLabels writes through to SettingsRepository's mapMenuLabels flow`() =
        runTest(testDispatcher) {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val database = PersonalTrackDatabase.build(context)
            val settings = newSettingsRepository(context)
            val viewModel = newViewModel(database, settings)

            assertEquals(true, settings.mapMenuLabels.first())

            viewModel.setMapMenuLabels(false)
            testDispatcher.scheduler.advanceUntilIdle()
            assertEquals(false, settings.mapMenuLabels.first { !it })

            database.close()
        }

    @Test
    fun `setLocationSource writes through to SettingsRepository's locationSource flow`() =
        runTest(testDispatcher) {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val database = PersonalTrackDatabase.build(context)
            val settings = newSettingsRepository(context)
            val viewModel = newViewModel(database, settings)

            assertEquals(LocationSource.FUSED, settings.locationSource.first())

            viewModel.setLocationSource(LocationSource.RAW_GPS)
            testDispatcher.scheduler.advanceUntilIdle()
            assertEquals(LocationSource.RAW_GPS, settings.locationSource.first { it == LocationSource.RAW_GPS })

            database.close()
        }

    @Test
    fun `setSmoothedTracksEnabled writes through to SettingsRepository's smoothedTracksEnabled flow`() =
        runTest(testDispatcher) {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val database = PersonalTrackDatabase.build(context)
            val settings = newSettingsRepository(context)
            val viewModel = newViewModel(database, settings)

            assertEquals(true, settings.smoothedTracksEnabled.first())

            viewModel.setSmoothedTracksEnabled(false)
            testDispatcher.scheduler.advanceUntilIdle()
            assertEquals(false, settings.smoothedTracksEnabled.first { !it })

            database.close()
        }

    @Test
    fun `exportBackup emits ExportSuccess`() =
        runTest(testDispatcher) {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val database = PersonalTrackDatabase.build(context)
            database.openHelper.writableDatabase
            val viewModel = newViewModel(database, newSettingsRepository(context))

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
            val viewModel = newViewModel(database, newSettingsRepository(context))

            val events = mutableListOf<SettingsEvent>()
            val job = launch { viewModel.events.collect { events.add(it) } }

            viewModel.restoreBackup(ByteArrayInputStream("not a zip file".toByteArray()))
            testDispatcher.scheduler.advanceUntilIdle()

            assertTrue(events.any { it is SettingsEvent.RestoreInvalid })

            job.cancel()
            database.close()
        }
}
