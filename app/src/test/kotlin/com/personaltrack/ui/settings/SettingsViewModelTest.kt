package com.personaltrack.ui.settings

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import com.personaltrack.data.backup.BackupManager
import com.personaltrack.data.db.PersonalTrackDatabase
import com.personaltrack.data.settings.DownloadConnection
import com.personaltrack.data.settings.SettingsRepository
import com.personaltrack.map.ConnectivityMonitorApi
import com.personaltrack.map.corridor.CorridorPrefetchManager
import com.personaltrack.map.dem.DemDownloader
import com.personaltrack.map.dem.DemTileFetcher
import com.personaltrack.map.dem.DemTileStoreApi
import com.personaltrack.map.vector.VectorTileDownloader
import com.personaltrack.map.vector.VectorTileFetcher
import com.personaltrack.map.vector.VectorTileStoreApi
import com.personaltrack.recording.RecordingController
import com.personaltrack.recording.RecordingSnapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.OkHttpClient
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
import java.util.concurrent.ConcurrentHashMap

/**
 * Minimal in-memory [DemTileStoreApi]/[VectorTileStoreApi]/[RecordingController]/[ConnectivityMonitorApi]
 * fakes, trimmed down from [com.personaltrack.map.corridor.CorridorPrefetchManagerTest]'s own copies —
 * this suite only needs [CorridorPrefetchManager] to construct and expose [CorridorPrefetchManager.progress]
 * / [CorridorPrefetchManager.enqueueAllExistingTrips], never an actual tile download.
 */
private class NoopDemTileStore : DemTileStoreApi {
    override fun tileBytes(
        z: Int,
        x: Int,
        y: Int,
    ): ByteArray? = null

    override fun contains(
        z: Int,
        x: Int,
        y: Int,
    ): Boolean = false

    override fun put(
        z: Int,
        x: Int,
        y: Int,
        data: ByteArray,
        areaId: Long,
    ) = Unit

    override fun registerOwnership(
        z: Int,
        x: Int,
        y: Int,
        areaId: Long,
    ) = Unit

    override fun areaSizeBytes(areaId: Long): Long = 0L

    override fun ownedTileCount(areaId: Long): Long = 0L

    override fun ownedAreaIds(): Set<Long> = emptySet()

    override fun deleteArea(areaId: Long) = Unit
}

private class NoopVectorTileStore : VectorTileStoreApi {
    private val meta = ConcurrentHashMap<String, ByteArray>()

    override fun tileBytes(
        z: Int,
        x: Int,
        y: Int,
    ): ByteArray? = null

    override fun contains(
        z: Int,
        x: Int,
        y: Int,
    ): Boolean = false

    override fun put(
        z: Int,
        x: Int,
        y: Int,
        data: ByteArray,
        areaId: Long,
    ) = Unit

    override fun registerOwnership(
        z: Int,
        x: Int,
        y: Int,
        areaId: Long,
    ) = Unit

    override fun areaSizeBytes(areaId: Long): Long = 0L

    override fun ownedTileCount(areaId: Long): Long = 0L

    override fun ownedAreaIds(): Set<Long> = emptySet()

    override fun deleteArea(areaId: Long) = Unit

    override fun metaGet(key: String): ByteArray? = meta[key]

    override fun metaPut(
        key: String,
        value: ByteArray,
    ) {
        meta[key] = value
    }
}

private class NoopConnectivityMonitor : ConnectivityMonitorApi {
    override fun isAllowed(policy: Flow<DownloadConnection>): Flow<Boolean> = MutableStateFlow(false)
}

private class NoopRecordingController : RecordingController {
    override val state = MutableStateFlow(RecordingSnapshot())

    override fun start() = Unit

    override fun stop() = Unit
}

@RunWith(RobolectricTestRunner::class)
class SettingsViewModelTest {
    private val testDispatcher = StandardTestDispatcher()

    @get:Rule
    val tmpFolder = TemporaryFolder()

    // The preferencesDataStore delegate is a process-wide singleton; each test gets its own store.
    // Scoped to testDispatcher (not Dispatchers.IO) so advanceUntilIdle() deterministically flushes writes.
    private val dataStoreScope = CoroutineScope(testDispatcher + SupervisorJob())

    // CorridorPrefetchManager's own internal scope (its live-tracking/drain collectors) — deliberately not
    // testDispatcher, same rationale as CorridorPrefetchManagerTest: nothing here needs advanceUntilIdle() timing.
    private val corridorScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        dataStoreScope.cancel()
        corridorScope.cancel()
    }

    private fun newSettingsRepository(context: Context): SettingsRepository {
        val store =
            PreferenceDataStoreFactory.create(scope = dataStoreScope) {
                File(tmpFolder.root, "settings.preferences_pb")
            }
        return SettingsRepository(context, store)
    }

    /**
     * Never actually downloads anything (connectivity fake always denies, no trips exist in the fresh
     * [database]) — this suite only needs a real, constructible [CorridorPrefetchManager] instance for
     * [SettingsViewModel]'s constructor and its [SettingsViewModel.corridorProgress]/[SettingsViewModel.downloadAllCorridors]
     * pass-through, not its download behaviour (that's [com.personaltrack.map.corridor.CorridorPrefetchManagerTest]'s job).
     */
    private fun newCorridorPrefetchManager(
        database: PersonalTrackDatabase,
        settings: SettingsRepository,
    ): CorridorPrefetchManager =
        CorridorPrefetchManager(
            recordingController = NoopRecordingController(),
            tripDao = database.tripDao(),
            corridorChunkDao = database.corridorChunkDao(),
            demTileStore = NoopDemTileStore(),
            vectorTileStore = NoopVectorTileStore(),
            demDownloader = DemDownloader(NoopDemTileStore(), DemTileFetcher { _, _, _ -> ByteArray(0) }),
            vectorTileDownloader =
                VectorTileDownloader(NoopVectorTileStore(), VectorTileFetcher { _, _, _, _ -> ByteArray(0) }, OkHttpClient()),
            connectivityMonitor = NoopConnectivityMonitor(),
            settings = settings,
            vectorStyleUrl = "https://example.test/style.json",
            scope = corridorScope,
        )

    private fun newViewModel(
        database: PersonalTrackDatabase,
        settings: SettingsRepository,
    ): SettingsViewModel {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return SettingsViewModel(settings, BackupManager(context, database), newCorridorPrefetchManager(database, settings))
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
