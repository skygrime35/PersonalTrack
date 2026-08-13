package com.personaltrack.data.settings

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class SettingsRepositoryTest {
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

    @Test
    fun `coerceInterval maps legacy and current values to the nearest current choice`() {
        assertEquals(3, SettingsRepository.coerceInterval(1))
        assertEquals(12, SettingsRepository.coerceInterval(15))
        assertEquals(12, SettingsRepository.coerceInterval(30))
        assertEquals(12, SettingsRepository.coerceInterval(60))
        assertEquals(3, SettingsRepository.coerceInterval(3))
        assertEquals(7, SettingsRepository.coerceInterval(7))
        assertEquals(12, SettingsRepository.coerceInterval(12))
    }

    @Test
    fun `intervalSeconds defaults to 7 and coerces a legacy stored value on read`() =
        runTest(testDispatcher) {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val store =
                PreferenceDataStoreFactory.create(scope = dataStoreScope) {
                    File(tmpFolder.root, "settings.preferences_pb")
                }
            val settings = SettingsRepository(context, store)

            assertEquals(7, settings.intervalSeconds.first { it == 7 })

            settings.setIntervalSeconds(30)
            testDispatcher.scheduler.advanceUntilIdle()
            assertEquals(12, settings.intervalSeconds.first { it == 12 })
        }

    @Test
    fun `coerceCorridorDemMaxZoom clamps to the 10 to 14 range`() {
        assertEquals(10, SettingsRepository.coerceCorridorDemMaxZoom(0))
        assertEquals(10, SettingsRepository.coerceCorridorDemMaxZoom(9))
        assertEquals(10, SettingsRepository.coerceCorridorDemMaxZoom(10))
        assertEquals(12, SettingsRepository.coerceCorridorDemMaxZoom(12))
        assertEquals(14, SettingsRepository.coerceCorridorDemMaxZoom(14))
        assertEquals(14, SettingsRepository.coerceCorridorDemMaxZoom(20))
    }

    private fun newSettings(): SettingsRepository {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store =
            PreferenceDataStoreFactory.create(scope = dataStoreScope) {
                File(tmpFolder.root, "settings.preferences_pb")
            }
        return SettingsRepository(context, store)
    }

    @Test
    fun `terrain3dDownloadMode defaults to ASK and persists a set value`() =
        runTest(testDispatcher) {
            val settings = newSettings()

            assertEquals(Terrain3dDownloadMode.ASK, settings.terrain3dDownloadMode.first())

            settings.setTerrain3dDownloadMode(Terrain3dDownloadMode.AUTO)
            testDispatcher.scheduler.advanceUntilIdle()
            assertEquals(Terrain3dDownloadMode.AUTO, settings.terrain3dDownloadMode.first())
        }

    @Test
    fun `downloadConnection defaults to WIFI_ONLY and persists a set value`() =
        runTest(testDispatcher) {
            val settings = newSettings()

            assertEquals(DownloadConnection.WIFI_ONLY, settings.downloadConnection.first())

            settings.setDownloadConnection(DownloadConnection.ANY)
            testDispatcher.scheduler.advanceUntilIdle()
            assertEquals(DownloadConnection.ANY, settings.downloadConnection.first())
        }

    @Test
    fun `corridorRadiusMeters defaults to 1000 and persists a set value`() =
        runTest(testDispatcher) {
            val settings = newSettings()

            assertEquals(1000, settings.corridorRadiusMeters.first())

            settings.setCorridorRadiusMeters(2500)
            testDispatcher.scheduler.advanceUntilIdle()
            assertEquals(2500, settings.corridorRadiusMeters.first())
        }

    @Test
    fun `chunkSizeChoice defaults to MEDIUM and persists a set value`() =
        runTest(testDispatcher) {
            val settings = newSettings()

            assertEquals(ChunkSizeChoice.MEDIUM, settings.chunkSizeChoice.first())

            settings.setChunkSizeChoice(ChunkSizeChoice.LARGE)
            testDispatcher.scheduler.advanceUntilIdle()
            assertEquals(ChunkSizeChoice.LARGE, settings.chunkSizeChoice.first())
        }

    @Test
    fun `corridorDemMaxZoom defaults to 12, persists a set value, and coerces out-of-range reads`() =
        runTest(testDispatcher) {
            val settings = newSettings()

            assertEquals(12, settings.corridorDemMaxZoom.first())

            settings.setCorridorDemMaxZoom(10)
            testDispatcher.scheduler.advanceUntilIdle()
            assertEquals(10, settings.corridorDemMaxZoom.first())

            settings.setCorridorDemMaxZoom(99)
            testDispatcher.scheduler.advanceUntilIdle()
            assertEquals(14, settings.corridorDemMaxZoom.first())
        }

    @Test
    fun `storageCapBytes defaults to 10 GB and persists a set value`() =
        runTest(testDispatcher) {
            val settings = newSettings()

            assertEquals(10L * 1024 * 1024 * 1024, settings.storageCapBytes.first())

            settings.setStorageCapBytes(5L * 1024 * 1024 * 1024)
            testDispatcher.scheduler.advanceUntilIdle()
            assertEquals(5L * 1024 * 1024 * 1024, settings.storageCapBytes.first())
        }
}
