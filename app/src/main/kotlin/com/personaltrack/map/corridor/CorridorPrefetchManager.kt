package com.personaltrack.map.corridor

import com.personaltrack.data.db.CorridorChunkDao
import com.personaltrack.data.db.CorridorChunkEntity
import com.personaltrack.data.db.CorridorChunkState
import com.personaltrack.data.db.TripDao
import com.personaltrack.data.settings.ChunkSizeChoice
import com.personaltrack.data.settings.SettingsRepository
import com.personaltrack.data.settings.Terrain3dDownloadMode
import com.personaltrack.map.ConnectivityMonitorApi
import com.personaltrack.map.ContentProgress
import com.personaltrack.map.CorridorChunks
import com.personaltrack.map.DownloadProgress
import com.personaltrack.map.TileMath
import com.personaltrack.map.dem.DemDownloader
import com.personaltrack.map.dem.DemTileStoreApi
import com.personaltrack.map.dem.TileDownloadOutcome
import com.personaltrack.map.vector.VectorTileDownloader
import com.personaltrack.map.vector.VectorTileStoreApi
import com.personaltrack.recording.RecordingController
import com.personaltrack.recording.RecordingStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.math.min

/**
 * Offset added to a [CorridorChunkEntity.id] to obtain the `areaId` used with
 * [DemTileStoreApi]/[VectorTileStoreApi]'s refcounted ownership tables.
 *
 * [com.personaltrack.data.db.OfflineAreaEntity.id] and [CorridorChunkEntity.id] are two structurally
 * separate Room tables with independent `autoIncrement` counters, so their raw ids can (and will)
 * collide (both start at 1). Without this offset, a corridor chunk and a classic offline area could
 * end up sharing ownership rows in the stores' `tile_owners` tables, corrupting one when the other is
 * deleted or garbage-collected. [CorridorPrefetchManager.reconcile] only ever treats owned area ids
 * `>= CORRIDOR_AREA_ID_OFFSET` as its own domain; [com.personaltrack.map.OfflineContentManager]'s own
 * orphan GC is symmetrically bounded to ids below this offset (see that class's `reconcile()`).
 */
const val CORRIDOR_AREA_ID_OFFSET = 1_000_000_000_000L

/** The `areaId` a corridor chunk with Room id [chunkRoomId] owns tiles under — see [CORRIDOR_AREA_ID_OFFSET]. */
fun corridorAreaId(chunkRoomId: Long): Long = CORRIDOR_AREA_ID_OFFSET + chunkRoomId

private fun chunkKey(
    z: Int,
    x: Long,
    y: Long,
): String = "c/$z/$x/$y"

private fun TileDownloadOutcome.toDownloadProgress() = DownloadProgress(completed, total, bytes)

/**
 * Aggregated live progress for the corridor drain.
 *
 * [queuedCount] mirrors the size of [CorridorChunkDao.getDrainable] (QUEUED + FAILED chunks,
 * regardless of whether a FAILED one is currently within its backoff window).
 * [currentChunkKey]/[currentChunkProgress] describe the one chunk actively downloading — the drain
 * is strictly sequential (design plan §4: "pas de map de Jobs par item"), so there is never more than
 * one in flight. [currentChunkProgress] reuses [ContentProgress]'s two-content shape from
 * [com.personaltrack.map.OfflineContentManager]: `base` carries the vector-tile side, `terrain` the
 * DEM side (the same base/terrain split, applied to a chunk instead of an offline area).
 * [totalReadyBytes]/[capBytes] are the storage-eviction inputs (design plan §7).
 */
data class CorridorProgress(
    val queuedCount: Int = 0,
    val currentChunkKey: String? = null,
    val currentChunkProgress: ContentProgress? = null,
    val totalReadyBytes: Long = 0L,
    val capBytes: Long = SettingsRepository.DEFAULT_STORAGE_CAP_BYTES,
)

/**
 * Prefetches 3D-terrain content (DEM + vector tiles) for a "corridor" around the user's GPS track,
 * so the 3D map surface (the WebView-serving chantier) can render terrain offline along routes the
 * user actually travels, without downloading whole regions upfront.
 *
 * Mirrors [com.personaltrack.map.OfflineContentManager]'s app-scoped-coroutine shape, with one
 * simplification: the drain never keeps more than one chunk's job alive at a time (a single
 * sequential loop, not a per-item job map), so a DOWNLOADING row surviving a process restart is
 * mechanically always orphaned — no "is a job still alive for this id" check is needed the way
 * [com.personaltrack.map.OfflineContentManager.reconcile] needs one for its per-area DEM jobs.
 *
 * Three independent moving parts, wired in [init]:
 * - **Live tracking** ([observeRecording]): while a trip is RECORDING and the download mode is AUTO,
 *   every GPS fix enqueues the chunks around it; the RECORDING→IDLE transition re-enqueues the whole
 *   trip's corridor as a safety net (idempotent, catches anything a killed process might have missed).
 * - **Drain gate**: a chunk only ever downloads when connectivity allows it AND the mode isn't ASK —
 *   see the `combine(...).collectLatest { ... }` in [init].
 * - **Manual/backfill entry points**: [enqueueChunk] (tap-to-select) and [enqueueAllExistingTrips]
 *   (settings "download everything" button, and auto-triggered on every transition into AUTO mode)
 *   feed the exact same queue and drain as live tracking.
 *
 * **Eager construction**: unlike [com.personaltrack.map.OfflineContentManager] (lazily built on first
 * touch of the offline-maps screen), this manager must be constructed — and its live-tracking
 * collector started — at app launch, same precedent as
 * [com.personaltrack.recording.RecordingControllerImpl]. Otherwise AUTO mode would only ever work
 * after the user happened to open a screen that touches this manager, which defeats "fed in real time
 * while recording".
 */
class CorridorPrefetchManager(
    private val recordingController: RecordingController,
    private val tripDao: TripDao,
    private val corridorChunkDao: CorridorChunkDao,
    private val demTileStore: DemTileStoreApi,
    private val vectorTileStore: VectorTileStoreApi,
    private val demDownloader: DemDownloader,
    private val vectorTileDownloader: VectorTileDownloader,
    private val connectivityMonitor: ConnectivityMonitorApi,
    private val settings: SettingsRepository,
    /**
     * OpenFreeMap style whose vector source's tile URL template is resolved once (via
     * [VectorTileDownloader.resolveTileUrlTemplate]) and reused for every chunk download.
     *
     * Not part of the original design plan's constructor (§4) — added because
     * [VectorTileDownloader.downloadTiles] needs a concrete `tileUrlTemplate`, and this manager has
     * no UI theme of its own to derive one from. Any of [com.personaltrack.map.MapStyles]'s URLs
     * works: corridor prefetch is a data concern, not a rendering one, and
     * [VectorTileDownloader.resolveTileUrlTemplate]'s own KDoc already flags the one open question
     * this choice inherits — whether every OpenFreeMap style truly shares one vector source.
     */
    private val vectorStyleUrl: String,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {
    private val _progress = MutableStateFlow(CorridorProgress())
    val progress: StateFlow<CorridorProgress> = _progress.asStateFlow()

    /**
     * Manifest-read contract for the WebView-serving chantier: every corridor chunk row, newest
     * first. Consumers filter `state == CorridorChunkState.READY` and derive a chunk's tile bounds
     * via `TileMath.tileBounds(gridZ, gridX, gridY)`. A [Flow], not a one-shot list, so a manifest UI
     * can stay live as chunks move QUEUED -> DOWNLOADING -> READY/FAILED.
     */
    val chunks: Flow<List<CorridorChunkEntity>> = corridorChunkDao.observeAll()

    /** Tracks the trip id last seen RECORDING, so the RECORDING->IDLE transition knows which trip's corridor to re-enqueue. */
    private var lastRecordingTripId: Long? = null

    init {
        observeRecording()
        observeCapBytes()
        observeAutoModeBackfill()
        scope.launch {
            // Runs before the drain-gate collector below ever starts — design plan §4e.
            reconcile()
            combine(
                connectivityMonitor.isAllowed(settings.downloadConnection),
                settings.terrain3dDownloadMode,
            ) { allowed, mode -> allowed && mode != Terrain3dDownloadMode.ASK }
                .distinctUntilChanged()
                .collectLatest { canDrain -> if (canDrain) drainLoop() }
        }
    }

    // ---------------------------------------------------------------------------------------------
    // (a)+(b) live tracking
    // ---------------------------------------------------------------------------------------------

    private fun observeRecording() {
        scope.launch {
            recordingController.state
                .map { snapshot ->
                    val pos =
                        if (snapshot.lastLat != null && snapshot.lastLon != null) {
                            snapshot.lastLat to snapshot.lastLon
                        } else {
                            null
                        }
                    Triple(snapshot.status, snapshot.tripId, pos)
                }
                .distinctUntilChanged()
                .collect { (status, tripId, pos) -> onRecordingEvent(status, tripId, pos) }
        }
    }

    /**
     * Both (a) live-fix enqueue and (b) end-of-trip full-corridor enqueue are gated to AUTO mode —
     * design plan §4c's closing line: "seule (a)/(b) sont actives uniquement en AUTO ; MANUEL
     * n'alimente la file que par (g) et le backfill (f)." (The §4a pseudocode omits this gate on the
     * IDLE branch for brevity; this is the explicit, unambiguous statement this implementation
     * follows.)
     */
    private suspend fun onRecordingEvent(
        status: RecordingStatus,
        tripId: Long?,
        pos: Pair<Double, Double>?,
    ) {
        when (status) {
            RecordingStatus.RECORDING -> {
                if (tripId != null) lastRecordingTripId = tripId
                if (tripId != null && pos != null && settings.terrain3dDownloadMode.first() == Terrain3dDownloadMode.AUTO) {
                    enqueueForPoint(tripId, pos.first, pos.second)
                }
            }
            RecordingStatus.IDLE -> {
                val finishedTripId = lastRecordingTripId
                lastRecordingTripId = null
                if (finishedTripId != null && settings.terrain3dDownloadMode.first() == Terrain3dDownloadMode.AUTO) {
                    enqueueFullTrip(finishedTripId)
                }
            }
        }
    }

    private suspend fun enqueueForPoint(
        tripId: Long,
        lat: Double,
        lon: Double,
    ) {
        val gridZ = gridZoomFor(settings.chunkSizeChoice.first())
        val radius = settings.corridorRadiusMeters.first().toDouble()
        enqueueChunks(CorridorChunks.chunksForPoint(lat, lon, gridZ, radius), tripId)
    }

    private suspend fun enqueueFullTrip(tripId: Long) {
        val points = tripDao.getPoints(tripId).map { it.lat to it.lon }
        if (points.isEmpty()) return
        val gridZ = gridZoomFor(settings.chunkSizeChoice.first())
        val radius = settings.corridorRadiusMeters.first().toDouble()
        enqueueChunks(CorridorChunks.chunksForTrip(points, gridZ, radius), tripId)
    }

    // ---------------------------------------------------------------------------------------------
    // (f) backfill
    // ---------------------------------------------------------------------------------------------

    private fun observeAutoModeBackfill() {
        scope.launch {
            var previousMode: Terrain3dDownloadMode? = null
            settings.terrain3dDownloadMode.distinctUntilChanged().collect { mode ->
                if (mode == Terrain3dDownloadMode.AUTO && previousMode != Terrain3dDownloadMode.AUTO) {
                    enqueueAllExistingTrips()
                }
                previousMode = mode
            }
        }
    }

    /**
     * Enqueues the full corridor of every completed trip, plus the active trip if one is recording.
     * Idempotent (same shared enqueue path as live tracking), so safe to call repeatedly: the
     * settings "download everything" button, and the auto-triggered re-scan on every transition into
     * AUTO mode (design plan §4f — deliberately no dedicated "first activation" flag).
     */
    suspend fun enqueueAllExistingTrips() {
        val gridZ = gridZoomFor(settings.chunkSizeChoice.first())
        val radius = settings.corridorRadiusMeters.first().toDouble()
        val trips = tripDao.getCompletedTrips() + listOfNotNull(tripDao.getActiveTrip())
        for (trip in trips) {
            val points = tripDao.getPoints(trip.id).map { it.lat to it.lon }
            if (points.isEmpty()) continue
            enqueueChunks(CorridorChunks.chunksForTrip(points, gridZ, radius), trip.id)
        }
    }

    // ---------------------------------------------------------------------------------------------
    // (g) manual entry point
    // ---------------------------------------------------------------------------------------------

    /** Enqueues a single chunk by grid coordinates — the manual tap-to-select entry point, feeding the same drain as automatic enqueue. */
    fun enqueueChunk(
        gridZ: Int,
        gridX: Long,
        gridY: Long,
    ) {
        scope.launch { enqueueChunkInternal(gridZ, gridX, gridY, System.currentTimeMillis(), tripId = null) }
    }

    // ---------------------------------------------------------------------------------------------
    // shared enqueue
    // ---------------------------------------------------------------------------------------------

    private suspend fun enqueueChunks(
        chunks: Set<Triple<Int, Long, Long>>,
        tripId: Long?,
    ) {
        if (chunks.isEmpty()) return
        val now = System.currentTimeMillis()
        for ((z, x, y) in chunks) enqueueChunkInternal(z, x, y, now, tripId)
        refreshCounters()
    }

    /**
     * Idempotent single-chunk enqueue (design plan §3): tries to insert a fresh QUEUED row; on a
     * `chunkKey` conflict, touches [CorridorChunkEntity.lastTraversedTs] on the existing row instead —
     * including one already READY, so eviction (§7) never mistakes an actively-retraversed chunk for
     * a stale one.
     */
    private suspend fun enqueueChunkInternal(
        z: Int,
        x: Long,
        y: Long,
        now: Long,
        tripId: Long?,
    ) {
        val key = chunkKey(z, x, y)
        val entity =
            CorridorChunkEntity(
                chunkKey = key,
                gridZ = z,
                gridX = x,
                gridY = y,
                sourceTripIds = tripId?.let { "[$it]" },
                lastTraversedTs = now,
                createdTs = now,
            )
        val insertedId = corridorChunkDao.tryInsert(entity)
        if (insertedId == -1L) {
            val existing = corridorChunkDao.getByKey(key) ?: return
            corridorChunkDao.touchLastTraversed(existing.id, now)
        }
    }

    // ---------------------------------------------------------------------------------------------
    // (c)+(d) drain
    // ---------------------------------------------------------------------------------------------

    private suspend fun drainLoop() {
        // Reclaims any DOWNLOADING row orphaned by a *previous* drainLoop() being cancelled
        // mid-download (connectivity dropped, mode flipped away from AUTO/MANUAL, mid-session) —
        // without this, such a row would never satisfy getDrainable()'s `state IN ('QUEUED','FAILED')`
        // filter again until the next process start's reconcile(). Cheap and idempotent — same query
        // reconcile() itself uses.
        corridorChunkDao.resetStuckDownloadingToQueued()
        while (true) {
            val isRecording = recordingController.state.value.status == RecordingStatus.RECORDING
            val next = pickNextDrainable()
            if (next == null) {
                delay(IDLE_POLL_MS)
                continue
            }
            downloadChunk(next)
            delay(drainDelayMillis(isRecording))
        }
    }

    private suspend fun pickNextDrainable(): CorridorChunkEntity? {
        val now = System.currentTimeMillis()
        return corridorChunkDao.getDrainable().firstOrNull { isEligibleNow(it.state, it.attempts, it.lastAttemptTs, now) }
    }

    /**
     * Downloads one chunk's content: DEM z0..[SettingsRepository.corridorDemMaxZoom] and vector
     * z0..[VECTOR_MAX_ZOOM] tiles under its bounds, in parallel (design plan §4d). Never throws — both
     * [DemDownloader.downloadTiles] and [VectorTileDownloader.downloadTiles] are non-throwing by
     * contract; a partial tile failure on either side lands the chunk in FAILED with whatever tiles
     * did succeed kept in the stores, retryable later (never a definitive, silent failure).
     *
     * `internal` (not `private`) so tests can drive it directly and deterministically instead of
     * through the timed [drainLoop] — same precedent as
     * [com.personaltrack.recording.RecordingControllerImpl]'s `internal suspend fun startInternal`.
     */
    internal suspend fun downloadChunk(chunk: CorridorChunkEntity) {
        val bounds = TileMath.tileBounds(chunk.gridZ, chunk.gridX, chunk.gridY)
        val areaId = corridorAreaId(chunk.id)
        corridorChunkDao.updateState(chunk.id, CorridorChunkState.DOWNLOADING)
        _progress.update { it.copy(currentChunkKey = chunk.chunkKey, currentChunkProgress = null) }

        val demMaxZoom = settings.corridorDemMaxZoom.first()
        val demTiles = TileMath.enumerateTiles(bounds, 0, demMaxZoom).toSet()
        val vectorTemplate = vectorTileDownloader.resolveTileUrlTemplate(vectorStyleUrl)
        val vectorTiles = TileMath.enumerateTiles(bounds, 0, VECTOR_MAX_ZOOM).toSet()

        var demOutcome = TileDownloadOutcome(completed = 0, total = demTiles.size.toLong(), bytes = 0, failed = 0)
        var vectorOutcome = TileDownloadOutcome(completed = 0, total = vectorTiles.size.toLong(), bytes = 0, failed = 0)

        coroutineScope {
            // base = vector side, terrain = DEM side — same base/terrain split as ContentProgress in
            // com.personaltrack.map.OfflineContentManager, applied here to one chunk instead of one area.
            launch {
                demDownloader.downloadTiles(areaId, demTiles).collect { outcome ->
                    demOutcome = outcome
                    updateCurrentChunkProgress { it.copy(terrain = outcome.toDownloadProgress()) }
                }
            }
            launch {
                vectorTileDownloader.downloadTiles(areaId, vectorTemplate, vectorTiles).collect { outcome ->
                    vectorOutcome = outcome
                    updateCurrentChunkProgress { it.copy(base = outcome.toDownloadProgress()) }
                }
            }
        }

        val success = demOutcome.failed == 0L && vectorOutcome.failed == 0L
        val state = if (success) CorridorChunkState.READY else CorridorChunkState.FAILED
        corridorChunkDao.updateResult(chunk.id, state, demOutcome.bytes, vectorOutcome.bytes)
        if (!success) corridorChunkDao.incrementAttempts(chunk.id, System.currentTimeMillis())

        _progress.update { it.copy(currentChunkKey = null, currentChunkProgress = null) }
        if (success) evictIfNeeded() else refreshCounters()
    }

    private fun updateCurrentChunkProgress(transform: (ContentProgress) -> ContentProgress) {
        _progress.update { state ->
            state.copy(currentChunkProgress = transform(state.currentChunkProgress ?: ContentProgress(base = null, terrain = null)))
        }
    }

    // ---------------------------------------------------------------------------------------------
    // §7 eviction
    // ---------------------------------------------------------------------------------------------

    private suspend fun evictIfNeeded() {
        val cap = settings.storageCapBytes.first()
        var total = corridorChunkDao.totalReadyBytes()
        while (total > cap) {
            val victim = corridorChunkDao.oldestReady() ?: break
            val areaId = corridorAreaId(victim.id)
            demTileStore.deleteArea(areaId)
            vectorTileStore.deleteArea(areaId)
            corridorChunkDao.deleteById(victim.id)
            total -= (victim.demSizeBytes + victim.vectorSizeBytes)
        }
        refreshCounters()
    }

    // ---------------------------------------------------------------------------------------------
    // manual purge — settings "Clear downloaded 3D data" button
    // ---------------------------------------------------------------------------------------------

    /**
     * Deletes every corridor chunk's downloaded content and its `corridor_chunks` row, regardless of
     * [CorridorChunkEntity.state] — the settings "Clear downloaded 3D data" button, omitted from wave 3
     * for lack of a purge API.
     *
     * Deliberately does **not** pause [drainLoop] first: [corridorAreaId] only ever maps a
     * `corridor_chunks` row id to an area id `>= CORRIDOR_AREA_ID_OFFSET`, so this can never touch a
     * classic offline area (a structurally separate table/id space, see [CORRIDOR_AREA_ID_OFFSET]'s
     * KDoc) or the browse-fill id `0`. The one race this accepts: a chunk that is DOWNLOADING right
     * now may finish *after* this method's loop has already deleted its row and store ownership,
     * re-registering tiles under that now-orphaned area id. That leftover is not silent data loss (no
     * user data, just re-fetchable tiles) and is swept by the same [reconcile] this manager already
     * runs at every process start — "attendre/ignorer, les états seront purgés ensuite" per the design
     * note this method follows, rather than adding a pause/resume flag to [drainLoop] for a rare,
     * self-healing race.
     */
    suspend fun clearAllCorridorData() {
        val rows = corridorChunkDao.observeAll().first()
        for (row in rows) {
            val areaId = corridorAreaId(row.id)
            demTileStore.deleteArea(areaId)
            vectorTileStore.deleteArea(areaId)
            corridorChunkDao.deleteById(row.id)
        }
        refreshCounters()
    }

    // ---------------------------------------------------------------------------------------------
    // (e) reconcile
    // ---------------------------------------------------------------------------------------------

    /**
     * Repairs durable state at process start — called eagerly from [init], before the drain-gate
     * collector starts. Every DOWNLOADING row is mechanically orphaned: this manager's drain never
     * keeps a chunk's job alive across a process restart (a single sequential loop, no per-item job
     * map), so a DOWNLOADING row surviving one can only mean the process died mid-download — reset to
     * QUEUED. Then GCs any [demTileStore]/[vectorTileStore] ownership left under an area id
     * `>= CORRIDOR_AREA_ID_OFFSET` with no matching `corridor_chunks` row — this manager's own domain
     * only; ids below the offset are [com.personaltrack.map.OfflineContentManager]'s to reconcile.
     *
     * Public and idempotent so tests can call it directly to exercise the orphan-recovery path
     * without waiting on [init]'s own (already-completed, by then) call.
     */
    suspend fun reconcile() {
        corridorChunkDao.resetStuckDownloadingToQueued()
        val existingRoomIds = corridorChunkDao.observeAll().first().map { it.id }.toSet()
        val ownedCorridorAreaIds =
            (demTileStore.ownedAreaIds() + vectorTileStore.ownedAreaIds())
                .filter { it >= CORRIDOR_AREA_ID_OFFSET }
        for (areaId in ownedCorridorAreaIds) {
            val roomId = areaId - CORRIDOR_AREA_ID_OFFSET
            if (roomId !in existingRoomIds) {
                demTileStore.deleteArea(areaId)
                vectorTileStore.deleteArea(areaId)
            }
        }
        refreshCounters()
    }

    // ---------------------------------------------------------------------------------------------
    // shared counters/settings observers
    // ---------------------------------------------------------------------------------------------

    private fun observeCapBytes() {
        scope.launch {
            settings.storageCapBytes.collect { cap -> _progress.update { it.copy(capBytes = cap) } }
        }
    }

    private suspend fun refreshCounters() {
        val queued = corridorChunkDao.getDrainable().size
        val readyBytes = corridorChunkDao.totalReadyBytes()
        _progress.update { it.copy(queuedCount = queued, totalReadyBytes = readyBytes) }
    }

    companion object {
        /** Backoff step per failed attempt, capped — design plan §4d: `min(attempts * 60_000L, 30 * 60_000L)`. */
        const val FAILED_BACKOFF_STEP_MS = 60_000L
        const val FAILED_BACKOFF_MAX_MS = 30 * 60_000L

        /** Polling interval while the drainable queue is empty. */
        const val IDLE_POLL_MS = 15_000L

        /** Cooldown between two completed chunk downloads while a trip is actively RECORDING — design plan §7 battery arbitrage. */
        const val RECORDING_DRAIN_COOLDOWN_MS = 5_000L

        /** Vector max zoom downloaded per chunk — fixed, not user-adjustable (design plan §8). */
        const val VECTOR_MAX_ZOOM = 14

        /**
         * Pure backoff-eligibility decision for a FAILED chunk (design plan §4d), extracted for direct
         * testability — same rationale as [com.personaltrack.map.ConnectivityMonitor.isAllowedFor]. A
         * QUEUED chunk (or a FAILED one with no recorded attempt yet) is always eligible.
         */
        fun isEligibleNow(
            state: CorridorChunkState,
            attempts: Int,
            lastAttemptTs: Long?,
            now: Long,
        ): Boolean {
            if (state != CorridorChunkState.FAILED) return true
            val ts = lastAttemptTs ?: return true
            val backoffMs = min(attempts * FAILED_BACKOFF_STEP_MS, FAILED_BACKOFF_MAX_MS)
            return now >= ts + backoffMs
        }

        /** Pure, testable delay-between-chunks decision (design plan §7 battery arbitrage). */
        fun drainDelayMillis(isRecording: Boolean): Long = if (isRecording) RECORDING_DRAIN_COOLDOWN_MS else 0L

        /** Grid zoom for a [ChunkSizeChoice] — design plan §1's table (SMALL=14 ~1.7km, MEDIUM=13 ~3.5km, LARGE=12 ~6.9km at lat 45°). */
        fun gridZoomFor(choice: ChunkSizeChoice): Int =
            when (choice) {
                ChunkSizeChoice.SMALL -> 14
                ChunkSizeChoice.MEDIUM -> 13
                ChunkSizeChoice.LARGE -> 12
            }
    }
}
