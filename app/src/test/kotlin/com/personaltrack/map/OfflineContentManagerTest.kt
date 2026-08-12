package com.personaltrack.map

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.personaltrack.data.db.OfflineAreaDao
import com.personaltrack.data.db.OfflineAreaEntity
import com.personaltrack.data.db.OfflineAreaKind
import com.personaltrack.data.db.OfflineAreaState
import com.personaltrack.data.db.PersonalTrackDatabase
import com.personaltrack.map.dem.DemDownloader
import com.personaltrack.map.dem.DemTileFetcher
import com.personaltrack.map.dem.DemTileStoreApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * In-memory [DemTileStoreApi], mirroring [com.personaltrack.map.dem.DemTileStore]'s refcounting
 * semantics without SQLite — same shape as `DemDownloaderTest`'s own fake, duplicated here since
 * that one is file-private.
 */
private class FakeDemTileStore : DemTileStoreApi {
    private data class Key(val z: Int, val x: Int, val y: Int)

    private val tiles = ConcurrentHashMap<Key, ByteArray>()
    private val owners = ConcurrentHashMap<Key, MutableSet<Long>>()

    override fun tileBytes(
        z: Int,
        x: Int,
        y: Int,
    ): ByteArray? = tiles[Key(z, x, y)]

    override fun contains(
        z: Int,
        x: Int,
        y: Int,
    ): Boolean = tiles.containsKey(Key(z, x, y))

    override fun put(
        z: Int,
        x: Int,
        y: Int,
        data: ByteArray,
        areaId: Long,
    ) {
        val key = Key(z, x, y)
        tiles.putIfAbsent(key, data)
        owners.computeIfAbsent(key) { ConcurrentHashMap.newKeySet() }.add(areaId)
    }

    override fun registerOwnership(
        z: Int,
        x: Int,
        y: Int,
        areaId: Long,
    ) {
        owners.computeIfAbsent(Key(z, x, y)) { ConcurrentHashMap.newKeySet() }.add(areaId)
    }

    override fun areaSizeBytes(areaId: Long): Long =
        owners.entries.filter { areaId in it.value }.sumOf { tiles[it.key]?.size?.toLong() ?: 0L }

    override fun ownedTileCount(areaId: Long): Long = owners.entries.count { areaId in it.value }.toLong()

    override fun ownedAreaIds(): Set<Long> = owners.values.flatten().toSet()

    override fun deleteArea(areaId: Long) {
        owners.values.forEach { it.remove(areaId) }
        val orphaned = owners.filterValues { it.isEmpty() }.keys
        orphaned.forEach {
            owners.remove(it)
            tiles.remove(it)
        }
    }
}

/**
 * Fake [OfflineAreaManagerApi]: the real [OfflineAreaManager] reaches MapLibre's `OfflineManager`,
 * which needs native bindings unavailable to this JVM/Robolectric test (confirmed empirically:
 * `OfflineManager.getInstance()` throws `UnsatisfiedLinkError` here). This fake reproduces the
 * Room-facing contract only — insert/delete the row, and a controllable [downloadRegion] flow
 * that mirrors the real one's side effect of flipping the row to READY on completion.
 */
private class FakeOfflineAreaManager(private val dao: OfflineAreaDao) : OfflineAreaManagerApi {
    var reconcileCallCount = 0
        private set

    override suspend fun insertArea(
        name: String,
        kind: OfflineAreaKind,
        bounds: GeoBounds,
        minZoom: Int,
        maxZoom: Int,
        includeBaseMap: Boolean,
        includeTerrain: Boolean,
        terrainState: OfflineAreaState?,
        demMaxZoom: Int?,
    ): Long =
        dao.insert(
            OfflineAreaEntity(
                name = name,
                kind = kind,
                minLat = bounds.minLat,
                minLon = bounds.minLon,
                maxLat = bounds.maxLat,
                maxLon = bounds.maxLon,
                minZoom = minZoom,
                maxZoom = maxZoom,
                state = if (includeBaseMap) OfflineAreaState.DOWNLOADING else OfflineAreaState.READY,
                createdTs = System.currentTimeMillis(),
                includeBaseMap = includeBaseMap,
                includeTerrain = includeTerrain,
                terrainState = terrainState,
                demMaxZoom = demMaxZoom,
            ),
        )

    override fun downloadRegion(
        areaId: Long,
        bounds: GeoBounds,
        minZoom: Int,
        maxZoom: Int,
        styleUrl: String,
    ): Flow<DownloadProgress> =
        flow {
            emit(DownloadProgress(completed = 0, total = 1, bytes = 0))
            delay(15)
            emit(DownloadProgress(completed = 1, total = 1, bytes = 1_000))
            dao.updateBaseState(areaId, OfflineAreaState.READY)
        }

    override suspend fun deleteNativeRegion(id: Long) {
        // No native region exists in this fake — nothing to delete.
    }

    override suspend fun deleteArea(id: Long) {
        deleteNativeRegion(id)
        dao.delete(id)
    }

    override suspend fun reconcile(): ReconciliationResult {
        reconcileCallCount++
        return ReconciliationResult(staleEntitiesMarkedFailed = 0, orphanRegionsDeleted = 0)
    }
}

/** Fetcher whose tiles all take [delayMs] before resolving — gives progress-observing collectors a real window. */
private fun slowSuccessFetcher(delayMs: Long = 15): DemTileFetcher =
    DemTileFetcher { _, _, _ ->
        delay(delayMs)
        byteArrayOf(1, 2, 3)
    }

@RunWith(RobolectricTestRunner::class)
class OfflineContentManagerTest {
    private val bounds = GeoBounds(minLat = 48.85, minLon = 2.34, maxLat = 48.86, maxLon = 2.35)

    private lateinit var db: PersonalTrackDatabase
    private lateinit var dao: OfflineAreaDao
    private lateinit var demStore: FakeDemTileStore
    private lateinit var areaManager: FakeOfflineAreaManager
    private lateinit var testScope: CoroutineScope

    @Before
    fun setUp() {
        val application = ApplicationProvider.getApplicationContext<Application>()
        db =
            Room.inMemoryDatabaseBuilder(application, PersonalTrackDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        dao = db.offlineAreaDao()
        demStore = FakeDemTileStore()
        areaManager = FakeOfflineAreaManager(dao)
        testScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }

    @After
    fun tearDown() {
        testScope.cancel()
        db.close()
    }

    private fun newManager(
        fetcher: DemTileFetcher = slowSuccessFetcher(),
        maxAttemptsPerTile: Int = 3,
    ): OfflineContentManager =
        OfflineContentManager(
            areaManager = areaManager,
            offlineAreaDao = dao,
            demTileStore = demStore,
            demDownloader = DemDownloader(demStore, fetcher, maxAttemptsPerTile = maxAttemptsPerTile),
            scope = testScope,
        )

    private suspend fun awaitCondition(
        timeoutMs: Long = 5_000,
        check: suspend () -> Boolean,
    ) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (check()) return
            delay(10)
        }
        assertTrue("condition never became true within ${timeoutMs}ms", check())
    }

    @Test
    fun `startDownload BOTH reports progress on both sides then settles both contents to READY`() =
        runBlocking {
            val manager = newManager()
            val sawBaseProgress = AtomicBoolean(false)
            val sawTerrainProgress = AtomicBoolean(false)
            val watcher =
                testScope.launch {
                    while (true) {
                        manager.progressByArea.value.values.forEach { cp ->
                            if (cp.base != null) sawBaseProgress.set(true)
                            if (cp.terrain != null) sawTerrainProgress.set(true)
                        }
                        delay(1)
                    }
                }

            manager.startDownload(
                name = "Zone",
                kind = OfflineAreaKind.CUSTOM,
                bounds = bounds,
                minZoom = 0,
                maxZoom = 2,
                styleUrl = "style",
                selection = OfflineContentSelection.BOTH,
            )

            awaitCondition {
                val entity = dao.getAll().singleOrNull()
                entity != null && entity.state == OfflineAreaState.READY && entity.terrainState == OfflineAreaState.READY
            }
            watcher.cancel()

            val entity = dao.getAll().single()
            assertTrue(entity.includeBaseMap)
            assertTrue(entity.includeTerrain)
            assertTrue("expected to observe base-map progress at some point", sawBaseProgress.get())
            assertTrue("expected to observe terrain progress at some point", sawTerrainProgress.get())

            // Both sides terminal: the per-area entry is dropped from progressByArea.
            awaitCondition { entity.id !in manager.progressByArea.value }
        }

    @Test
    fun `a terrain failure leaves the base map READY while terrain becomes FAILED`() =
        runBlocking {
            val failingFetcher = DemTileFetcher { _, _, _ -> throw IOException("simulated network failure") }
            val manager = newManager(fetcher = failingFetcher, maxAttemptsPerTile = 1)

            manager.startDownload(
                name = "Zone",
                kind = OfflineAreaKind.CUSTOM,
                bounds = bounds,
                minZoom = 0,
                maxZoom = 1,
                styleUrl = "style",
                selection = OfflineContentSelection.BOTH,
            )

            awaitCondition {
                dao.getAll().singleOrNull()?.terrainState == OfflineAreaState.FAILED
            }
            val entity = dao.getAll().single()
            assertEquals(OfflineAreaState.READY, entity.state)
            assertEquals(OfflineAreaState.FAILED, entity.terrainState)
        }

    @Test
    fun `addTerrain adds terrain to an existing base-map-only area without touching its base state`() =
        runBlocking {
            val manager = newManager()
            val areaId =
                areaManager.insertArea(
                    name = "Zone",
                    kind = OfflineAreaKind.CUSTOM,
                    bounds = bounds,
                    minZoom = 0,
                    maxZoom = 2,
                    includeBaseMap = true,
                    includeTerrain = false,
                    terrainState = null,
                    demMaxZoom = null,
                )
            dao.update(dao.get(areaId)!!.copy(state = OfflineAreaState.READY)) // base map already downloaded, in the past

            manager.addTerrain(areaId)

            awaitCondition { dao.get(areaId)?.terrainState == OfflineAreaState.READY }
            val entity = dao.get(areaId)!!
            assertTrue(entity.includeTerrain)
            assertEquals(OfflineAreaState.READY, entity.state)
        }

    @Test
    fun `retryTerrain resets a FAILED terrain download and completes it`() =
        runBlocking {
            val manager = newManager()
            val areaId =
                areaManager.insertArea(
                    name = "Zone",
                    kind = OfflineAreaKind.CUSTOM,
                    bounds = bounds,
                    minZoom = 0,
                    maxZoom = 2,
                    includeBaseMap = false,
                    includeTerrain = true,
                    terrainState = OfflineAreaState.FAILED,
                    demMaxZoom = 2,
                )

            manager.retryTerrain(areaId)

            awaitCondition { dao.get(areaId)?.terrainState == OfflineAreaState.READY }
        }

    @Test
    fun `delete cancels an in-flight DEM job and purges the DEM store`() =
        runBlocking {
            val neverResolves =
                DemTileFetcher { _, _, _ ->
                    delay(Long.MAX_VALUE / 2)
                    byteArrayOf(1)
                }
            val manager = newManager(fetcher = neverResolves)

            manager.startDownload(
                name = "Zone",
                kind = OfflineAreaKind.CUSTOM,
                bounds = bounds,
                minZoom = 0,
                maxZoom = 1,
                styleUrl = "style",
                selection = OfflineContentSelection.TERRAIN,
            )
            awaitCondition { dao.getAll().isNotEmpty() }
            val areaId = dao.getAll().single().id
            // Pre-populate the store as if a previous attempt had already written a tile for this area.
            demStore.put(z = 0, x = 0, y = 0, data = byteArrayOf(9), areaId = areaId)
            assertTrue(demStore.ownedTileCount(areaId) > 0)

            manager.delete(areaId)

            // Only reachable once delete()'s cancelAndJoin() actually unblocked the fetcher stuck in
            // delay(Long.MAX_VALUE) — proof the in-flight job really was cancelled, not just abandoned.
            awaitCondition { dao.get(areaId) == null }
            assertEquals(0L, demStore.ownedTileCount(areaId))
            assertFalse(manager.progressByArea.value.containsKey(areaId))
        }

    @Test
    fun `reconcile relaunches an orphaned DOWNLOADING terrain job and fails a READY one with no tiles on disk`() =
        runBlocking {
            val manager = newManager()

            // Simulates a process death mid-download: row says DOWNLOADING, no job is actually alive for it.
            val downloadingId =
                areaManager.insertArea(
                    name = "Orphan downloading",
                    kind = OfflineAreaKind.CUSTOM,
                    bounds = bounds,
                    minZoom = 0,
                    maxZoom = 1,
                    includeBaseMap = false,
                    includeTerrain = true,
                    terrainState = OfflineAreaState.DOWNLOADING,
                    demMaxZoom = 1,
                )

            // Simulates a backup restored without files/dem/: row says READY but the store is empty.
            val readyNoTilesId =
                areaManager.insertArea(
                    name = "Ready but empty",
                    kind = OfflineAreaKind.CUSTOM,
                    bounds = bounds,
                    minZoom = 0,
                    maxZoom = 1,
                    includeBaseMap = false,
                    includeTerrain = true,
                    terrainState = OfflineAreaState.READY,
                    demMaxZoom = 1,
                )

            // An orphan DEM-store ownership row with no matching Room area at all — should be GC'd.
            demStore.put(z = 0, x = 0, y = 0, data = byteArrayOf(1), areaId = 999_999L)

            manager.reconcile()

            awaitCondition { dao.get(downloadingId)?.terrainState == OfflineAreaState.READY }
            assertEquals(OfflineAreaState.FAILED, dao.get(readyNoTilesId)?.terrainState)
            assertEquals(0L, demStore.ownedTileCount(999_999L))
            assertEquals(1, areaManager.reconcileCallCount)
        }
}
