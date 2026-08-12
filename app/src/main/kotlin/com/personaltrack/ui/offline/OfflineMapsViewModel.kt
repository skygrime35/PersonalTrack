package com.personaltrack.ui.offline

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.personaltrack.data.db.OfflineAreaDao
import com.personaltrack.data.db.OfflineAreaEntity
import com.personaltrack.data.db.OfflineAreaKind
import com.personaltrack.map.GeoBounds
import com.personaltrack.map.OfflineContentManager
import com.personaltrack.map.OfflineContentSelection
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Backs [OfflineMapsScreen] (must-have #4): the merged area list (Room row + live progress),
 * starting/retrying/deleting downloads. Only ever drives [OfflineContentManager] with
 * [OfflineContentSelection.BASE_MAP] — this screen predates per-content selection; the UI to pick
 * terrain too is a later chantier. Downloads themselves run on [offlineContentManager]'s own
 * app-scoped coroutine scope, not [viewModelScope], so they (and their progress) survive leaving
 * this screen — [progressByArea] is what [areas] observes to reflect that live.
 */
class OfflineMapsViewModel(
    private val offlineContentManager: OfflineContentManager,
    offlineAreaDao: OfflineAreaDao,
) : ViewModel() {
    val areas =
        combine(offlineAreaDao.observeAll(), offlineContentManager.progressByArea) { entities, progressByArea ->
            val progressByKey =
                entities.mapNotNull { entity -> progressByArea[entity.id]?.base?.let { AreaKey.of(entity) to it } }.toMap()
            mergeOfflineAreas(entities, progressByKey)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    init {
        viewModelScope.launch { offlineContentManager.reconcile() }
    }

    /** Starts a new base-map-only download (pack or custom area); progress is tracked via [areas]. */
    fun startDownload(
        name: String,
        kind: OfflineAreaKind,
        bounds: GeoBounds,
        minZoom: Int,
        maxZoom: Int,
        styleUrl: String,
    ) {
        offlineContentManager.startDownload(name, kind, bounds, minZoom, maxZoom, styleUrl, OfflineContentSelection.BASE_MAP)
    }

    /** Deletes the FAILED row, then re-downloads with the same parameters it originally had. */
    fun retry(
        entity: OfflineAreaEntity,
        styleUrl: String,
    ) {
        offlineContentManager.delete(entity.id)
        startDownload(
            entity.name,
            entity.kind,
            GeoBounds(entity.minLat, entity.minLon, entity.maxLat, entity.maxLon),
            entity.minZoom,
            entity.maxZoom,
            styleUrl,
        )
    }

    fun delete(id: Long) {
        offlineContentManager.delete(id)
    }
}
