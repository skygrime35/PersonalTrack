package com.personaltrack.map.corridor

import android.app.Application
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.personaltrack.data.db.CorridorChunkDao
import com.personaltrack.data.db.CorridorChunkState
import com.personaltrack.data.db.PersonalTrackDatabase
import com.personaltrack.data.db.TrackPointEntity
import com.personaltrack.data.db.TripDao
import com.personaltrack.data.db.TripEntity
import com.personaltrack.data.db.TripState
import com.personaltrack.data.settings.ChunkSizeChoice
import com.personaltrack.data.settings.DownloadConnection
import com.personaltrack.data.settings.SettingsRepository
import com.personaltrack.data.settings.Terrain3dDownloadMode
import com.personaltrack.map.ConnectivityMonitorApi
import com.personaltrack.map.dem.DemDownloader
import com.personaltrack.map.dem.DemTileFetcher
import com.personaltrack.map.dem.DemTileStoreApi
import com.personaltrack.map.vector.VectorTileDownloader
import com.personaltrack.map.vector.VectorTileFetcher
import com.personaltrack.map.vector.VectorTileStoreApi
import com.personaltrack.recording.RecordingController
import com.personaltrack.recording.RecordingSnapshot
import com.personaltrack.recording.RecordingStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** In-memory [DemTileStoreApi], mirroring [com.personaltrack.map.dem.DemTileStore]'s refcounting semantics without SQLite. */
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

/** In-memory [VectorTileStoreApi] mirroring [FakeDemTileStore] plus the `meta` key/value table. */
private class FakeVectorTileStore : VectorTileStoreApi {
    private data class Key(val z: Int, val x: Int, val y: Int)

    private val tiles = ConcurrentHashMap<Key, ByteArray>()
    private val owners = ConcurrentHashMap<Key, MutableSet<Long>>()
    private val meta = ConcurrentHashMap<String, ByteArray>()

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

    override fun metaGet(key: String): ByteArray? = meta[key]

    override fun metaPut(
        key: String,
        value: ByteArray,
    ) {
        meta[key] = value
    }
}

/** Controllable fake: [isAllowed] ignores the policy argument and returns whatever [allowed] currently holds. */
private class FakeConnectivityMonitor(val allowed: MutableStateFlow<Boolean> = MutableStateFlow(true)) : ConnectivityMonitorApi {
    override fun isAllowed(policy: Flow<DownloadConnection>): Flow<Boolean> = allowed
}

/** Controllable fake [RecordingController]: tests drive [state] directly, `start`/`stop` are no-ops (never exercised here). */
private class FakeRecordingController : RecordingController {
    override val state = MutableStateFlow(RecordingSnapshot())

    override fun start() {}

    override fun stop() {}
}

/** Fetcher whose tiles all succeed instantly with fixed-size bytes. */
private fun successFetcher(bytesPerTile: Int = 100): DemTileFetcher = DemTileFetcher { _, _, _ -> ByteArray(bytesPerTile) }

private fun vectorSuccessFetcher(bytesPerTile: Int = 50): VectorTileFetcher = VectorTileFetcher { _, _, _, _ -> ByteArray(bytesPerTile) }

@RunWith(RobolectricTestRunner::class)
class CorridorPrefetchManagerTest {
    private val styleUrl = "https://example.test/style.json"
    private val cachedTemplateKey = "tile_url_template:$styleUrl"

    private lateinit var db: PersonalTrackDatabase
    private lateinit var tripDao: TripDao
    private lateinit var corridorChunkDao: CorridorChunkDao
    private lateinit var demStore: FakeDemTileStore
    private lateinit var vectorStore: FakeVectorTileStore
    private lateinit var recordingController: FakeRecordingController
    private lateinit var connectivityMonitor: FakeConnectivityMonitor
    private lateinit var settings: SettingsRepository
    private lateinit var testScope: CoroutineScope
    private lateinit var settingsScope: CoroutineScope

    @get:Rule
    val tmpFolder = TemporaryFolder()

    @Before
    fun setUp() {
        val application = ApplicationProvider.getApplicationContext<Application>()
        db =
            Room.inMemoryDatabaseBuilder(application, PersonalTrackDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        tripDao = db.tripDao()
        corridorChunkDao = db.corridorChunkDao()
        demStore = FakeDemTileStore()
        vectorStore = FakeVectorTileStore()
        // Pre-seeds the resolved tile URL template so resolveTileUrlTemplate() never attempts a real fetch.
        vectorStore.metaPut(cachedTemplateKey, "https://example.test/{z}/{x}/{y}.pbf".toByteArray())
        recordingController = FakeRecordingController()
        connectivityMonitor = FakeConnectivityMonitor()
        settingsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val testDataStore =
            PreferenceDataStoreFactory.create(scope = settingsScope) { tmpFolder.newFile("test.preferences_pb") }
        settings = SettingsRepository(application, testDataStore)
        testScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }

    @After
    fun tearDown() {
        testScope.cancel()
        settingsScope.cancel()
        db.close()
    }

    private fun newManager(
        demFetcher: DemTileFetcher = successFetcher(),
        vectorFetcher: VectorTileFetcher = vectorSuccessFetcher(),
        demMaxAttempts: Int = 1,
        vectorMaxAttempts: Int = 1,
    ): CorridorPrefetchManager =
        CorridorPrefetchManager(
            recordingController = recordingController,
            tripDao = tripDao,
            corridorChunkDao = corridorChunkDao,
            demTileStore = demStore,
            vectorTileStore = vectorStore,
            demDownloader = DemDownloader(demStore, demFetcher, maxAttemptsPerTile = demMaxAttempts),
            vectorTileDownloader = VectorTileDownloader(vectorStore, vectorFetcher, OkHttpClient(), maxAttemptsPerTile = vectorMaxAttempts),
            connectivityMonitor = connectivityMonitor,
            settings = settings,
            vectorStyleUrl = styleUrl,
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

    private suspend fun insertTripWithPoints(points: List<Pair<Double, Double>>): Long {
        val tripId = tripDao.insertTrip(TripEntity(startTs = 0, endTs = 1_000, state = TripState.COMPLETED))
        tripDao.insertPoints(points.map { (lat, lon) -> TrackPointEntity(tripId = tripId, ts = 0, lat = lat, lon = lon) })
        return tripId
    }

    // ---------------------------------------------------------------------------------------------
    // enqueue idempotency
    // ---------------------------------------------------------------------------------------------

    @Test
    fun `enqueueChunk is idempotent - the same chunk enqueued twice yields one row`() =
        runBlocking {
            val manager = newManager()

            manager.enqueueChunk(13, 100, 200)
            manager.enqueueChunk(13, 100, 200)

            awaitCondition { corridorChunkDao.observeAll().first().isNotEmpty() }
            delay(50) // let a hypothetical second insert land, if the idempotency guard were broken
            assertEquals(1, corridorChunkDao.observeAll().first().size)
        }

    @Test
    fun `enqueueChunk on an already-READY chunk touches lastTraversedTs instead of duplicating it`() =
        runBlocking {
            val manager = newManager()
            manager.enqueueChunk(13, 1, 1)
            awaitCondition { corridorChunkDao.getByKey("c/13/1/1") != null }
            val before = corridorChunkDao.getByKey("c/13/1/1")!!

            delay(20)
            manager.enqueueChunk(13, 1, 1)
            awaitCondition { corridorChunkDao.getByKey("c/13/1/1")!!.lastTraversedTs > before.lastTraversedTs }

            assertEquals(1, corridorChunkDao.observeAll().first().size)
        }

    // ---------------------------------------------------------------------------------------------
    // live tracking
    // ---------------------------------------------------------------------------------------------

    @Test
    fun `RECORDING to IDLE transition re-enqueues the finished trip's full corridor in AUTO mode`() =
        runBlocking {
            settings.setTerrain3dDownloadMode(Terrain3dDownloadMode.AUTO)
            val manager = newManager()
            val tripId = insertTripWithPoints(listOf(48.85 to 2.34, 48.86 to 2.35))

            recordingController.state.value = RecordingSnapshot(status = RecordingStatus.RECORDING, tripId = tripId)
            awaitCondition { true } // let the collector observe the RECORDING snapshot first
            recordingController.state.value = RecordingSnapshot(status = RecordingStatus.IDLE)

            awaitCondition { corridorChunkDao.observeAll().first().isNotEmpty() }
        }

    @Test
    fun `RECORDING to IDLE transition does not enqueue anything outside AUTO mode`() =
        runBlocking {
            settings.setTerrain3dDownloadMode(Terrain3dDownloadMode.MANUAL)
            val manager = newManager()
            val tripId = insertTripWithPoints(listOf(48.85 to 2.34))

            recordingController.state.value = RecordingSnapshot(status = RecordingStatus.RECORDING, tripId = tripId)
            awaitCondition { true }
            recordingController.state.value = RecordingSnapshot(status = RecordingStatus.IDLE)

            delay(200)
            assertTrue(corridorChunkDao.observeAll().first().isEmpty())
        }

    // ---------------------------------------------------------------------------------------------
    // drain gating
    // ---------------------------------------------------------------------------------------------

    @Test
    fun `drain does not advance a QUEUED chunk while connectivity is disallowed`() =
        runBlocking {
            settings.setTerrain3dDownloadMode(Terrain3dDownloadMode.MANUAL)
            connectivityMonitor.allowed.value = false
            val manager = newManager()

            manager.enqueueChunk(13, 5, 5)
            delay(300)

            assertEquals(CorridorChunkState.QUEUED, corridorChunkDao.getByKey("c/13/5/5")!!.state)
        }

    @Test
    fun `drain does not advance a QUEUED chunk while mode is ASK`() =
        runBlocking {
            // ASK is SettingsRepository's default — left untouched.
            connectivityMonitor.allowed.value = true
            val manager = newManager()

            manager.enqueueChunk(13, 6, 6)
            delay(300)

            assertEquals(CorridorChunkState.QUEUED, corridorChunkDao.getByKey("c/13/6/6")!!.state)
        }

    @Test
    fun `drain advances a QUEUED chunk to READY once connectivity and mode both allow it`() =
        runBlocking {
            settings.setTerrain3dDownloadMode(Terrain3dDownloadMode.MANUAL)
            connectivityMonitor.allowed.value = true
            val manager = newManager()

            manager.enqueueChunk(13, 7, 7)

            awaitCondition(10_000) { corridorChunkDao.getByKey("c/13/7/7")?.state == CorridorChunkState.READY }
        }

    // ---------------------------------------------------------------------------------------------
    // partial failure + retry
    // ---------------------------------------------------------------------------------------------

    @Test
    fun `a chunk with a permanently failing DEM tile ends FAILED, keeps its acquired tiles, and succeeds on retry`() =
        runBlocking {
            val failCount = ConcurrentHashMap<String, AtomicInteger>()
            val flakyDemFetcher =
                DemTileFetcher { z, x, y ->
                    val key = "$z/$x/$y"
                    val count = failCount.computeIfAbsent(key) { AtomicInteger(0) }.incrementAndGet()
                    if (key == "0/0/0" && count == 1) throw IOException("simulated failure")
                    ByteArray(100)
                }
            val manager = newManager(demFetcher = flakyDemFetcher, demMaxAttempts = 1)
            manager.enqueueChunk(14, 0, 0) // grid (14,0,0) -> bounds include DEM tile 0/0/0 at zoom 0

            awaitCondition { corridorChunkDao.getByKey("c/14/0/0") != null }
            val queued = corridorChunkDao.getByKey("c/14/0/0")!!

            manager.downloadChunk(queued)
            val afterFirstAttempt = corridorChunkDao.getByKey("c/14/0/0")!!
            assertEquals(CorridorChunkState.FAILED, afterFirstAttempt.state)
            assertEquals(1, afterFirstAttempt.attempts)
            assertTrue("tiles that did succeed must stay acquired", afterFirstAttempt.demSizeBytes > 0)

            manager.downloadChunk(afterFirstAttempt)
            val afterRetry = corridorChunkDao.getByKey("c/14/0/0")!!
            assertEquals(CorridorChunkState.READY, afterRetry.state)
        }

    // ---------------------------------------------------------------------------------------------
    // reconcile
    // ---------------------------------------------------------------------------------------------

    @Test
    fun `reconcile resets an orphaned DOWNLOADING chunk back to QUEUED`() =
        runBlocking {
            val manager = newManager()
            manager.enqueueChunk(13, 9, 9)
            awaitCondition { corridorChunkDao.getByKey("c/13/9/9") != null }
            val chunk = corridorChunkDao.getByKey("c/13/9/9")!!
            corridorChunkDao.updateState(chunk.id, CorridorChunkState.DOWNLOADING)

            manager.reconcile()

            assertEquals(CorridorChunkState.QUEUED, corridorChunkDao.getByKey("c/13/9/9")!!.state)
        }

    @Test
    fun `reconcile GCs orphaned corridor ownership but never touches ids below the offset`() =
        runBlocking {
            val manager = newManager()
            // A classic offline area's ownership, well below the offset — must survive reconcile().
            demStore.put(0, 0, 0, byteArrayOf(1), areaId = 1L)
            // An orphaned corridor ownership: no corridor_chunks row for Room id 42.
            demStore.put(1, 1, 1, byteArrayOf(2), areaId = CORRIDOR_AREA_ID_OFFSET + 42L)

            manager.reconcile()

            assertTrue(demStore.ownedTileCount(1L) > 0)
            assertEquals(0L, demStore.ownedTileCount(CORRIDOR_AREA_ID_OFFSET + 42L))
        }

    // ---------------------------------------------------------------------------------------------
    // backfill
    // ---------------------------------------------------------------------------------------------

    @Test
    fun `enqueueAllExistingTrips enumerates every trip and is idempotent across repeated calls`() =
        runBlocking {
            val manager = newManager()
            insertTripWithPoints(listOf(48.85 to 2.34))
            insertTripWithPoints(listOf(45.75 to 4.85))

            manager.enqueueAllExistingTrips()
            val afterFirst = corridorChunkDao.observeAll().first()
            assertTrue(afterFirst.isNotEmpty())

            manager.enqueueAllExistingTrips()
            val afterSecond = corridorChunkDao.observeAll().first()
            assertEquals(afterFirst.size, afterSecond.size)
        }

    // ---------------------------------------------------------------------------------------------
    // eviction
    // ---------------------------------------------------------------------------------------------

    @Test
    fun `eviction removes the oldest READY chunk first once the storage cap is exceeded, never a classic offline area`() =
        runBlocking {
            settings.setStorageCapBytes(1) // any single chunk's bytes exceed this
            val manager = newManager(demFetcher = successFetcher(100), vectorFetcher = vectorSuccessFetcher(50))

            // A classic offline area's ownership, same numeric id space collision risk as the reconcile test.
            demStore.put(9, 9, 9, byteArrayOf(9), areaId = 1L)

            manager.enqueueChunk(14, 1, 1)
            awaitCondition { corridorChunkDao.getByKey("c/14/1/1") != null }
            val chunkA = corridorChunkDao.getByKey("c/14/1/1")!!
            manager.downloadChunk(chunkA) // becomes READY, then immediately over cap -> evicted by its own completion

            val afterEviction = corridorChunkDao.getByKey("c/14/1/1")
            assertEquals("the just-downloaded (and now oldest, and only) READY chunk must be evicted", null, afterEviction)
            assertTrue("a classic offline area's tiles must never be touched by corridor eviction", demStore.ownedTileCount(1L) > 0)
        }

    @Test
    fun `eviction never removes a QUEUED or DOWNLOADING chunk`() =
        runBlocking {
            settings.setStorageCapBytes(1)
            val manager = newManager()

            manager.enqueueChunk(13, 2, 2)
            awaitCondition { corridorChunkDao.getByKey("c/13/2/2") != null }
            val queuedChunk = corridorChunkDao.getByKey("c/13/2/2")!!
            corridorChunkDao.updateState(queuedChunk.id, CorridorChunkState.DOWNLOADING)

            manager.reconcile() // would reset DOWNLOADING -> QUEUED but must not touch it via eviction
            assertEquals(CorridorChunkState.QUEUED, corridorChunkDao.getByKey("c/13/2/2")!!.state)
        }

    // ---------------------------------------------------------------------------------------------
    // manual purge
    // ---------------------------------------------------------------------------------------------

    @Test
    fun `clearAllCorridorData deletes every chunk's rows and store ownership but never a classic offline area`() =
        runBlocking {
            settings.setTerrain3dDownloadMode(Terrain3dDownloadMode.MANUAL)
            connectivityMonitor.allowed.value = true
            val manager = newManager()

            // A classic offline area's ownership, same numeric id space collision risk as elsewhere in this suite.
            demStore.put(0, 0, 0, byteArrayOf(1), areaId = 1L)
            vectorStore.put(0, 0, 0, byteArrayOf(1), areaId = 1L)

            manager.enqueueChunk(13, 20, 20)
            awaitCondition(10_000) { corridorChunkDao.getByKey("c/13/20/20")?.state == CorridorChunkState.READY }
            manager.enqueueChunk(13, 21, 21) // stays QUEUED (or in flight) — purge must still sweep it
            awaitCondition { corridorChunkDao.getByKey("c/13/21/21") != null }

            manager.clearAllCorridorData()

            assertTrue("all corridor_chunks rows must be gone", corridorChunkDao.observeAll().first().isEmpty())
            assertEquals(0, corridorChunkDao.getDrainable().size)
            assertTrue("a classic offline area's tiles must never be touched by corridor purge", demStore.ownedTileCount(1L) > 0)
            assertTrue(vectorStore.ownedTileCount(1L) > 0)
        }

    @Test
    fun `clearAllCorridorData resets progress counters`() =
        runBlocking {
            settings.setTerrain3dDownloadMode(Terrain3dDownloadMode.MANUAL)
            connectivityMonitor.allowed.value = true
            val manager = newManager()

            manager.enqueueChunk(13, 22, 22)
            awaitCondition(10_000) { corridorChunkDao.getByKey("c/13/22/22")?.state == CorridorChunkState.READY }

            manager.clearAllCorridorData()

            assertEquals(0, manager.progress.value.queuedCount)
            assertEquals(0L, manager.progress.value.totalReadyBytes)
        }

    // ---------------------------------------------------------------------------------------------
    // pure companion functions
    // ---------------------------------------------------------------------------------------------

    @Test
    fun `isEligibleNow allows QUEUED unconditionally and applies backoff only to FAILED`() {
        val now = 1_000_000L
        assertTrue(CorridorPrefetchManager.isEligibleNow(CorridorChunkState.QUEUED, attempts = 5, lastAttemptTs = now, now = now))
        assertFalse(CorridorPrefetchManager.isEligibleNow(CorridorChunkState.FAILED, attempts = 1, lastAttemptTs = now, now = now))
        assertTrue(
            CorridorPrefetchManager.isEligibleNow(
                CorridorChunkState.FAILED,
                attempts = 1,
                lastAttemptTs = now - CorridorPrefetchManager.FAILED_BACKOFF_STEP_MS,
                now = now,
            ),
        )
        // attempts=100 must clamp to the 30-minute max, not grow unbounded.
        assertFalse(
            CorridorPrefetchManager.isEligibleNow(
                CorridorChunkState.FAILED,
                attempts = 100,
                lastAttemptTs = now - CorridorPrefetchManager.FAILED_BACKOFF_MAX_MS + 1,
                now = now,
            ),
        )
    }

    @Test
    fun `gridZoomFor maps chunk size choices per the design plan's table`() {
        assertEquals(14, CorridorPrefetchManager.gridZoomFor(ChunkSizeChoice.SMALL))
        assertEquals(13, CorridorPrefetchManager.gridZoomFor(ChunkSizeChoice.MEDIUM))
        assertEquals(12, CorridorPrefetchManager.gridZoomFor(ChunkSizeChoice.LARGE))
    }

    @Test
    fun `drainDelayMillis cools down only while recording`() {
        assertEquals(CorridorPrefetchManager.RECORDING_DRAIN_COOLDOWN_MS, CorridorPrefetchManager.drainDelayMillis(isRecording = true))
        assertEquals(0L, CorridorPrefetchManager.drainDelayMillis(isRecording = false))
    }
}
