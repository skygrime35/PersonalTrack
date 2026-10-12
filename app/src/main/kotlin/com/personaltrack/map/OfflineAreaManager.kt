package com.personaltrack.map

import android.content.Context
import com.google.gson.Gson
import com.personaltrack.data.db.OfflineAreaDao
import com.personaltrack.data.db.OfflineAreaEntity
import com.personaltrack.data.db.OfflineAreaKind
import com.personaltrack.data.db.OfflineAreaState
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.offline.OfflineManager
import org.maplibre.android.offline.OfflineRegion
import org.maplibre.android.offline.OfflineRegionError
import org.maplibre.android.offline.OfflineRegionStatus
import org.maplibre.android.offline.OfflineTilePyramidRegionDefinition
import kotlin.coroutines.resume

/** Geographic bounding box (WGS84 degrees). Mirrors [OfflineAreaEntity]'s four bbox columns. */
data class GeoBounds(val minLat: Double, val minLon: Double, val maxLat: Double, val maxLon: Double)

/** Live progress reported while an offline area downloads (must-have #4). */
data class DownloadProgress(val completed: Long, val total: Long, val bytes: Long) {
    val isComplete: Boolean get() = total > 0 && completed >= total
}

/** Result of [OfflineAreaManager.estimateTileCount] / [OfflineAreaManager.estimate]: an estimate, or an explicit refusal. */
sealed class TileEstimate {
    data class Ok(val tileCount: Long, val sizeBytes: Long) : TileEstimate()

    data class TooLarge(val tileCount: Long, val limit: Long) : TileEstimate()
}

/** Outcome of [OfflineAreaManager.reconcile]: how many inconsistencies between Room and MapLibre were fixed. */
data class ReconciliationResult(val staleEntitiesMarkedFailed: Int, val orphanRegionsDeleted: Int)

/** JSON payload stashed in every MapLibre [OfflineRegion]'s metadata, mapping it back to its Room row. */
private data class RegionMetadata(val areaId: Long)

/**
 * Native-base-map-facing surface [OfflineContentManager] depends on. Implemented by
 * [OfflineAreaManager]; kept as an interface for the same reason [com.personaltrack.map.dem.DemTileStoreApi]
 * is one — [OfflineAreaManager]'s real implementation reaches MapLibre's `OfflineManager`, which
 * needs native bindings a JVM/Robolectric unit test doesn't have, so the coordinator is tested
 * against a fake of this interface instead.
 */
interface OfflineAreaManagerApi {
    suspend fun insertArea(
        name: String,
        kind: OfflineAreaKind,
        bounds: GeoBounds,
        minZoom: Int,
        maxZoom: Int,
        includeBaseMap: Boolean,
        includeTerrain: Boolean,
        terrainState: OfflineAreaState?,
        demMaxZoom: Int?,
    ): Long

    fun downloadRegion(
        areaId: Long,
        bounds: GeoBounds,
        minZoom: Int,
        maxZoom: Int,
        styleUrl: String,
    ): Flow<DownloadProgress>

    suspend fun deleteNativeRegion(id: Long)

    suspend fun deleteArea(id: Long)

    suspend fun reconcile(): ReconciliationResult
}

/**
 * Owns offline map areas end to end: creating/observing MapLibre [OfflineRegion] downloads,
 * keeping the [OfflineAreaDao] row in sync, deleting, and reconciling the two stores at startup.
 * Both predefined packs ([PredefinedPacks]) and custom framed bboxes go through the same
 * [insertArea]/[downloadRegion] pair — they only differ in [OfflineAreaKind] and default zoom
 * (see [CUSTOM_AREA_DEFAULT_MAX_ZOOM]). Orchestrating this alongside the DEM (relief) content is
 * [com.personaltrack.map.OfflineContentManager]'s job — this class only ever touches the native
 * base-map side of an [OfflineAreaEntity].
 */
class OfflineAreaManager(
    private val context: Context,
    private val offlineAreaDao: OfflineAreaDao,
) : OfflineAreaManagerApi {
    private val offlineManager: OfflineManager by lazy {
        OfflineManager.getInstance(context.applicationContext).also {
            it.setOfflineMapboxTileCountLimit(TILE_COUNT_LIMIT)
        }
    }

    /**
     * Inserts the [OfflineAreaEntity] row for a new area, content flags included. When
     * [includeBaseMap] is false the row starts at [OfflineAreaState.READY] rather than
     * DOWNLOADING: with no native region ever created for it, nothing would later flip a
     * DOWNLOADING base state to READY, and the row would show a spinner forever. READY here reads
     * as "nothing pending on the base side", not "content available" — callers must gate on
     * [OfflineAreaEntity.includeBaseMap] before treating it as a downloaded base map.
     */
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
        offlineAreaDao.insert(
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

    /**
     * Creates the matching MapLibre [OfflineRegion] for [areaId] (already inserted via
     * [insertArea]) and starts it downloading. The returned [Flow] emits [DownloadProgress] as
     * MapLibre reports it; the Room row's base-map fields (state, size, region id) are updated as
     * a side effect of collecting it — other columns (including any DEM/terrain content) are read
     * fresh from Room and preserved, never overwritten from stale closure state. The row is never
     * deleted on failure, so the download is retryable from the same row.
     */
    override fun downloadRegion(
        areaId: Long,
        bounds: GeoBounds,
        minZoom: Int,
        maxZoom: Int,
        styleUrl: String,
    ): Flow<DownloadProgress> {
        return callbackFlow {
            offlineManager.createOfflineRegion(
                regionDefinition(bounds, minZoom, maxZoom, styleUrl),
                encodeAreaMetadata(areaId),
                object : OfflineManager.CreateOfflineRegionCallback {
                    override fun onCreate(offlineRegion: OfflineRegion) {
                        offlineRegion.setObserver(
                            object : OfflineRegion.OfflineRegionObserver {
                                override fun onStatusChanged(status: OfflineRegionStatus) {
                                    trySend(
                                        DownloadProgress(
                                            completed = status.completedResourceCount,
                                            total = status.requiredResourceCount,
                                            bytes = status.completedResourceSize,
                                        ),
                                    )
                                    if (status.isComplete) {
                                        // NonCancellable: close() below cancels this scope's children —
                                        // the READY write must survive it or the row stays DOWNLOADING forever.
                                        // Re-reads the row instead of rebuilding it from closure state so any DEM
                                        // (terrain) columns written concurrently by OfflineContentManager survive.
                                        launch(NonCancellable) {
                                            val entity = offlineAreaDao.get(areaId) ?: return@launch
                                            offlineAreaDao.update(
                                                entity.copy(
                                                    sizeBytes = status.completedResourceSize,
                                                    filePath = offlineRegion.id.toString(),
                                                    state = OfflineAreaState.READY,
                                                ),
                                            )
                                        }
                                        close()
                                    }
                                }

                                override fun onError(error: OfflineRegionError) {
                                    launch(NonCancellable) { markFailed(areaId) }
                                    close()
                                }

                                override fun mapboxTileCountLimitExceeded(limit: Long) {
                                    launch(NonCancellable) { markFailed(areaId) }
                                    close()
                                }
                            },
                        )
                        offlineRegion.setDownloadState(OfflineRegion.STATE_ACTIVE)
                    }

                    override fun onError(error: String) {
                        launch(NonCancellable) { markFailed(areaId) }
                        close()
                    }
                },
            )

            // No cleanup on cancellation: the region keeps downloading in the background even if
            // nobody is observing progress anymore (e.g. the user left the offline-maps screen).
            awaitClose { }
        }
    }

    private fun regionDefinition(
        bounds: GeoBounds,
        minZoom: Int,
        maxZoom: Int,
        styleUrl: String,
    ) = OfflineTilePyramidRegionDefinition(
        styleUrl,
        LatLngBounds.from(bounds.maxLat, bounds.maxLon, bounds.minLat, bounds.minLon),
        minZoom.toDouble(),
        maxZoom.toDouble(),
        context.resources.displayMetrics.density,
    )

    private suspend fun markFailed(areaId: Long) {
        offlineAreaDao.updateBaseState(areaId, OfflineAreaState.FAILED)
    }

    /** Deletes the MapLibre region mapped (via metadata) to [id], if any. Leaves the Room row untouched. */
    override suspend fun deleteNativeRegion(id: Long) {
        val region = listMapLibreRegions().firstOrNull { decodeAreaId(it.metadata) == id }
        if (region != null) deleteMapLibreRegion(region)
    }

    /** Deletes the MapLibre region mapped (via metadata) to [id], then the Room row. Safe if only one side exists. */
    override suspend fun deleteArea(id: Long) {
        deleteNativeRegion(id)
        offlineAreaDao.delete(id)
    }

    /**
     * Reconciles Room and MapLibre at startup: Room rows whose region vanished are marked FAILED
     * (re-downloadable, never silently deleted); MapLibre regions with no matching Room row
     * (metadata missing/foreign, or the row was deleted) are removed as storage-wasting orphans.
     */
    override suspend fun reconcile(): ReconciliationResult {
        val regions = listMapLibreRegions()
        val entities = offlineAreaDao.getAll()
        val regionByAreaId = regions.mapNotNull { r -> decodeAreaId(r.metadata)?.let { it to r } }.toMap()
        val entityIds = entities.map { it.id }.toSet()

        var staleFixed = 0
        for (entity in entities) {
            // No native content for this area at all: there is no region to ever appear, so
            // "no region" is expected, not a stale row — never touched here.
            if (!entity.includeBaseMap) continue
            val region = regionByAreaId[entity.id]
            if (entity.state != OfflineAreaState.FAILED && region == null) {
                offlineAreaDao.update(entity.copy(state = OfflineAreaState.FAILED))
                staleFixed++
            } else if (entity.state == OfflineAreaState.DOWNLOADING && region != null) {
                // A DOWNLOADING row with a live region: the app died (or the observer was lost)
                // mid-download. Promote to READY if MapLibre finished on its own, resume otherwise.
                val status = getRegionStatus(region)
                if (status != null && status.isComplete) {
                    offlineAreaDao.update(
                        entity.copy(
                            state = OfflineAreaState.READY,
                            sizeBytes = status.completedResourceSize,
                            filePath = region.id.toString(),
                        ),
                    )
                    staleFixed++
                } else {
                    region.setDownloadState(OfflineRegion.STATE_ACTIVE)
                }
            }
        }

        var orphansDeleted = 0
        for (region in regions) {
            val areaId = decodeAreaId(region.metadata)
            if (areaId == null || areaId !in entityIds) {
                deleteMapLibreRegion(region)
                orphansDeleted++
            }
        }

        return ReconciliationResult(staleFixed, orphansDeleted)
    }

    private suspend fun getRegionStatus(region: OfflineRegion): OfflineRegionStatus? =
        suspendCancellableCoroutine { cont ->
            region.getStatus(
                object : OfflineRegion.OfflineRegionStatusCallback {
                    override fun onStatus(status: OfflineRegionStatus?) = cont.resume(status)

                    override fun onError(error: String?) = cont.resume(null)
                },
            )
        }

    private suspend fun listMapLibreRegions(): List<OfflineRegion> =
        suspendCancellableCoroutine { cont ->
            offlineManager.listOfflineRegions(
                object : OfflineManager.ListOfflineRegionsCallback {
                    override fun onList(offlineRegions: Array<OfflineRegion>?) = cont.resume(offlineRegions?.toList() ?: emptyList())

                    override fun onError(error: String) = cont.resume(emptyList())
                },
            )
        }

    private suspend fun deleteMapLibreRegion(region: OfflineRegion): Unit =
        suspendCancellableCoroutine { cont ->
            region.delete(
                object : OfflineRegion.OfflineRegionDeleteCallback {
                    override fun onDelete() = cont.resume(Unit)

                    override fun onError(error: String) = cont.resume(Unit)
                },
            )
        }

    companion object {
        /** [OfflineManager.setOfflineMapboxTileCountLimit] — well above [ESTIMATE_REFUSAL_TILE_COUNT] as headroom. */
        const val TILE_COUNT_LIMIT = 200_000L

        /** [estimateTileCount] beyond this is refused outright (must-have #4 acceptance: size estimate before download). */
        const val ESTIMATE_REFUSAL_TILE_COUNT = 150_000L

        /** Rough average XYZ raster/vector tile size used to turn a tile count into a human size estimate. */
        private const val BYTES_PER_TILE = 40_000L

        /** Default max zoom for a custom framed area (packs use [PACK_DEFAULT_MAX_ZOOM] instead). */
        const val CUSTOM_AREA_DEFAULT_MAX_ZOOM = 15

        /**
         * Exact count of XYZ tiles covering [bounds] for every zoom level in [minZoom]..[maxZoom]
         * (inclusive). Pure function — no MapLibre/Android types involved, safe to call before any
         * region is created. Delegates to [TileMath.countTiles].
         */
        fun estimateTileCount(
            bounds: GeoBounds,
            minZoom: Int,
            maxZoom: Int,
        ): Long = TileMath.countTiles(bounds, minZoom, maxZoom)

        fun estimateSizeBytes(tileCount: Long): Long = tileCount * BYTES_PER_TILE

        /** [estimateTileCount] + [estimateSizeBytes], refusing (must-have #4) past [ESTIMATE_REFUSAL_TILE_COUNT] tiles. */
        fun estimate(
            bounds: GeoBounds,
            minZoom: Int,
            maxZoom: Int,
        ): TileEstimate {
            val tiles = estimateTileCount(bounds, minZoom, maxZoom)
            return if (tiles > ESTIMATE_REFUSAL_TILE_COUNT) {
                TileEstimate.TooLarge(tiles, ESTIMATE_REFUSAL_TILE_COUNT)
            } else {
                TileEstimate.Ok(tiles, estimateSizeBytes(tiles))
            }
        }

        private val gson = Gson()

        /** Encodes the OfflineRegion metadata payload that maps a MapLibre region back to its Room row id. */
        fun encodeAreaMetadata(areaId: Long): ByteArray = gson.toJson(RegionMetadata(areaId)).toByteArray()

        /** Decodes metadata written by [encodeAreaMetadata]; null if malformed or foreign (not ours). Pure — testable. */
        fun decodeAreaId(metadata: ByteArray?): Long? =
            metadata?.let { bytes -> runCatching { gson.fromJson(String(bytes), RegionMetadata::class.java).areaId }.getOrNull() }
    }
}
