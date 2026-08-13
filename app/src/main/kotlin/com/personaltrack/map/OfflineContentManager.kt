package com.personaltrack.map

import com.personaltrack.data.db.OfflineAreaDao
import com.personaltrack.data.db.OfflineAreaKind
import com.personaltrack.data.db.OfflineAreaState
import com.personaltrack.map.corridor.CORRIDOR_AREA_ID_OFFSET
import com.personaltrack.map.dem.DemDownloader
import com.personaltrack.map.dem.DemSpec
import com.personaltrack.map.dem.DemTileStoreApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Which content(s) an offline area download should fetch. */
enum class OfflineContentSelection { BASE_MAP, TERRAIN, BOTH }

/** Live progress for both contents of one area; either side is null while that content isn't downloading. */
data class ContentProgress(val base: DownloadProgress?, val terrain: DownloadProgress?)

/**
 * Orchestrates the two independent contents an offline area can have — the native MapLibre base
 * map ([OfflineAreaManager]) and the DEM (Terrarium relief) tile set ([DemDownloader]) — as one
 * app-scoped unit of work per area.
 *
 * **Scope**: downloads are launched on [scope], which defaults to an application-lifetime
 * `SupervisorJob + Dispatchers.IO` — not a screen's `viewModelScope`. Same precedent as
 * `RecordingControllerImpl`: a DEM download (which can run for minutes on a large area) must
 * keep going after the user leaves the offline-maps screen, exactly like base-map downloads
 * already do via MapLibre's own background region download. If the process is killed mid-download,
 * the in-memory [progressByArea] state and [demJobs] are lost with it; [reconcile] is what repairs
 * the durable (Room + DEM store) state on next start — a DOWNLOADING row either gets its DEM job
 * relaunched (idempotent: already-fetched tiles are skipped) or, if its content already looks
 * complete on disk, gets its true state reconciled.
 *
 * This class only ever touches the DEM-facing DAO columns directly (`terrainState`,
 * `terrainSizeBytes`, `demMaxZoom`); the base-map-facing columns (`state`, `sizeBytes`,
 * `filePath`) stay [OfflineAreaManager]'s responsibility.
 */
class OfflineContentManager(
    private val areaManager: OfflineAreaManagerApi,
    private val offlineAreaDao: OfflineAreaDao,
    private val demTileStore: DemTileStoreApi,
    private val demDownloader: DemDownloader,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {
    private val _progressByArea = MutableStateFlow<Map<Long, ContentProgress>>(emptyMap())

    /** Per-area live progress, keyed by [com.personaltrack.data.db.OfflineAreaEntity.id]. Survives navigation away from the screen. */
    val progressByArea: StateFlow<Map<Long, ContentProgress>> = _progressByArea.asStateFlow()

    /** DEM jobs currently in flight, keyed by area id. Guarded by `synchronized(demJobs)` — touched from multiple launched coroutines. */
    private val demJobs = mutableMapOf<Long, Job>()

    private fun updateProgress(
        areaId: Long,
        transform: (ContentProgress) -> ContentProgress,
    ) {
        _progressByArea.update { current ->
            val updated = transform(current[areaId] ?: ContentProgress(base = null, terrain = null))
            if (updated.base == null && updated.terrain == null) {
                current - areaId
            } else {
                current + (areaId to updated)
            }
        }
    }

    /**
     * Job DEM privé, réutilisé par [startDownload], [addTerrain], [retryTerrain] et [reconcile].
     * Cancels any job already tracked for [areaId] first — defensive, in case two of those
     * callers race for the same area — but the replaced job's own cleanup only ever removes
     * *itself* from [demJobs] (identity-checked), never a newer job that was registered after it.
     */
    private fun startDemJob(
        areaId: Long,
        bounds: GeoBounds,
        demMaxZoom: Int,
    ) {
        synchronized(demJobs) { demJobs[areaId]?.cancel() }
        // LAZY: the coroutine body must not start running before it is registered in demJobs
        // below, or a fast-completing job (instant in tests) could race its own finally block's
        // identity-checked removal against this function still trying to insert it.
        lateinit var job: Job
        job =
            scope.launch(start = CoroutineStart.LAZY) {
                try {
                    demDownloader.download(areaId, bounds, DemSpec.DEM_MIN_ZOOM, demMaxZoom)
                        .collect { progress -> updateProgress(areaId) { it.copy(terrain = progress) } }
                    offlineAreaDao.updateTerrainResult(areaId, OfflineAreaState.READY, demTileStore.areaSizeBytes(areaId))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // IOException (network), SQLiteFullException (disk), or anything else the fetcher/store can throw:
                    // the row stays retryable from FAILED, tiles already written by this attempt are kept (idempotent resume).
                    offlineAreaDao.updateTerrainResult(areaId, OfflineAreaState.FAILED, demTileStore.areaSizeBytes(areaId))
                } finally {
                    synchronized(demJobs) { if (demJobs[areaId] === job) demJobs.remove(areaId) }
                    updateProgress(areaId) { it.copy(terrain = null) }
                }
            }
        synchronized(demJobs) { demJobs[areaId] = job }
        job.start()
    }

    /**
     * Inserts the area row and starts whichever content(s) [selection] asks for, base and terrain
     * running in parallel (two child launches under one insert). Fire-and-forget: progress is
     * observed via [progressByArea], not this function's return.
     */
    fun startDownload(
        name: String,
        kind: OfflineAreaKind,
        bounds: GeoBounds,
        minZoom: Int,
        maxZoom: Int,
        styleUrl: String,
        selection: OfflineContentSelection,
    ) {
        scope.launch {
            val includeBaseMap = selection != OfflineContentSelection.TERRAIN
            val includeTerrain = selection != OfflineContentSelection.BASE_MAP
            val demMaxZoom = if (includeTerrain) DemSpec.demMaxZoom(maxZoom) else null

            val areaId =
                areaManager.insertArea(
                    name = name,
                    kind = kind,
                    bounds = bounds,
                    minZoom = minZoom,
                    maxZoom = maxZoom,
                    includeBaseMap = includeBaseMap,
                    includeTerrain = includeTerrain,
                    terrainState = if (includeTerrain) OfflineAreaState.DOWNLOADING else null,
                    demMaxZoom = demMaxZoom,
                )

            if (includeBaseMap) {
                launch {
                    // The READY/FAILED promotion of the row is already done by downloadRegion's own
                    // callbackFlow (NonCancellable write on completion) — this collection only mirrors
                    // progress, it never writes state itself.
                    areaManager.downloadRegion(areaId, bounds, minZoom, maxZoom, styleUrl)
                        .onCompletion { updateProgress(areaId) { it.copy(base = null) } }
                        .collect { progress -> updateProgress(areaId) { it.copy(base = progress) } }
                }
            }
            if (includeTerrain) {
                startDemJob(areaId, bounds, requireNotNull(demMaxZoom))
            }
        }
    }

    /** Adds terrain to an area that didn't have it (or had it removed) — base map, if any, is untouched. */
    fun addTerrain(areaId: Long) {
        scope.launch {
            val entity = offlineAreaDao.get(areaId) ?: return@launch
            val demMaxZoom = DemSpec.demMaxZoom(entity.maxZoom)
            offlineAreaDao.enableTerrain(areaId, OfflineAreaState.DOWNLOADING, demMaxZoom)
            val bounds = GeoBounds(entity.minLat, entity.minLon, entity.maxLat, entity.maxLon)
            startDemJob(areaId, bounds, demMaxZoom)
        }
    }

    /** Retries a FAILED (or stuck) terrain download in place. Idempotent: tiles already in the store are skipped. */
    fun retryTerrain(areaId: Long) {
        scope.launch {
            val entity = offlineAreaDao.get(areaId) ?: return@launch
            val demMaxZoom = entity.demMaxZoom ?: DemSpec.demMaxZoom(entity.maxZoom)
            offlineAreaDao.updateTerrainState(areaId, OfflineAreaState.DOWNLOADING)
            val bounds = GeoBounds(entity.minLat, entity.minLon, entity.maxLat, entity.maxLon)
            startDemJob(areaId, bounds, demMaxZoom)
        }
    }

    /**
     * Retries only the native base-map region: deletes the stale/failed MapLibre region for
     * [areaId] (never the Room row, never any terrain content already downloaded) and re-downloads
     * it under the same area id.
     */
    fun retryBase(
        areaId: Long,
        styleUrl: String,
    ) {
        scope.launch {
            val entity = offlineAreaDao.get(areaId) ?: return@launch
            areaManager.deleteNativeRegion(areaId)
            offlineAreaDao.updateBaseState(areaId, OfflineAreaState.DOWNLOADING)
            val bounds = GeoBounds(entity.minLat, entity.minLon, entity.maxLat, entity.maxLon)
            areaManager.downloadRegion(areaId, bounds, entity.minZoom, entity.maxZoom, styleUrl)
                .onCompletion { updateProgress(areaId) { it.copy(base = null) } }
                .collect { progress -> updateProgress(areaId) { it.copy(base = progress) } }
        }
    }

    /** Cancels any in-flight DEM job, purges the DEM store, then deletes the native region and the Room row (in that order). */
    fun delete(areaId: Long) {
        scope.launch {
            val job = synchronized(demJobs) { demJobs.remove(areaId) }
            job?.cancelAndJoin()
            demTileStore.deleteArea(areaId)
            areaManager.deleteArea(areaId)
            _progressByArea.update { it - areaId }
        }
    }

    /**
     * Reconciles both contents: the native base-map pass ([OfflineAreaManager.reconcile]) runs
     * first, then a DEM-specific pass over every `includeTerrain` row — a DOWNLOADING row with no
     * live job gets one relaunched (idempotent resume after process death); a READY row with zero
     * tiles actually on disk (e.g. a backup restored without the DEM store, which is deliberately
     * excluded from backups) is demoted to FAILED. Finally, DEM-store ownership rows with no
     * matching Room area at all are GC'd as orphans — bounded to ids below [CORRIDOR_AREA_ID_OFFSET],
     * since ids at or above it belong to [com.personaltrack.map.corridor.CorridorPrefetchManager]'s
     * own id space (corridor chunks share the same [demTileStore] for its z0-z10 dedup, offset to
     * avoid colliding with `offline_areas` autoIncrement ids — see that offset's own KDoc). That
     * manager's `reconcile()` GCs its own domain symmetrically.
     */
    suspend fun reconcile(): ReconciliationResult {
        val result = areaManager.reconcile()

        val entities = offlineAreaDao.getAll()
        for (entity in entities) {
            if (!entity.includeTerrain) continue
            when (entity.terrainState) {
                OfflineAreaState.DOWNLOADING -> {
                    val hasLiveJob = synchronized(demJobs) { entity.id in demJobs }
                    if (!hasLiveJob) {
                        val demMaxZoom = entity.demMaxZoom ?: DemSpec.demMaxZoom(entity.maxZoom)
                        val bounds = GeoBounds(entity.minLat, entity.minLon, entity.maxLat, entity.maxLon)
                        startDemJob(entity.id, bounds, demMaxZoom)
                    }
                }
                OfflineAreaState.READY -> {
                    if (demTileStore.ownedTileCount(entity.id) == 0L) {
                        offlineAreaDao.updateTerrainState(entity.id, OfflineAreaState.FAILED)
                    }
                }
                OfflineAreaState.FAILED, null -> Unit
            }
        }

        val entityIds = entities.map { it.id }.toSet()
        for (ownedAreaId in demTileStore.ownedAreaIds()) {
            // Ids >= CORRIDOR_AREA_ID_OFFSET are corridor chunks, not offline areas — never in
            // entityIds by construction. Without this bound they would look orphaned here and get
            // GC'd out from under CorridorPrefetchManager, which owns that id space.
            if (ownedAreaId < CORRIDOR_AREA_ID_OFFSET && ownedAreaId !in entityIds) {
                demTileStore.deleteArea(ownedAreaId)
            }
        }

        return result
    }
}
