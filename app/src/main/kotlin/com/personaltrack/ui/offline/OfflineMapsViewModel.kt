package com.personaltrack.ui.offline

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.personaltrack.data.db.OfflineAreaDao
import com.personaltrack.data.db.OfflineAreaEntity
import com.personaltrack.data.db.OfflineAreaKind
import com.personaltrack.map.DownloadProgress
import com.personaltrack.map.GeoBounds
import com.personaltrack.map.OfflineAreaManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Backs [OfflineMapsScreen] (must-have #4): the merged area list (Room row + live progress),
 * starting/retrying/deleting downloads. Owns its own [OfflineAreaManager] instance — there is no
 * DI container slot for it, and it only needs a [android.content.Context] + the shared
 * [OfflineAreaDao], both cheap to construct here.
 */
class OfflineMapsViewModel(
    private val offlineAreaManager: OfflineAreaManager,
    offlineAreaDao: OfflineAreaDao,
) : ViewModel() {
    private val progressByKey = MutableStateFlow<Map<AreaKey, DownloadProgress>>(emptyMap())

    val areas =
        combine(offlineAreaDao.observeAll(), progressByKey) { entities, progress ->
            mergeOfflineAreas(entities, progress)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    init {
        viewModelScope.launch { offlineAreaManager.reconcile() }
    }

    /** Starts a new download (pack or custom area) and tracks its live progress until it reaches a terminal state. */
    fun startDownload(
        name: String,
        kind: OfflineAreaKind,
        bounds: GeoBounds,
        minZoom: Int,
        maxZoom: Int,
        styleUrl: String,
    ) {
        val key = AreaKey.of(name, bounds, maxZoom)
        viewModelScope.launch {
            offlineAreaManager
                .downloadArea(name, kind, bounds, minZoom, maxZoom, styleUrl)
                .onCompletion { progressByKey.value -= key }
                .collect { progress -> progressByKey.value += (key to progress) }
        }
    }

    /** Deletes the FAILED row, then re-downloads with the same parameters it originally had. */
    fun retry(
        entity: OfflineAreaEntity,
        styleUrl: String,
    ) {
        viewModelScope.launch {
            offlineAreaManager.deleteArea(entity.id)
            startDownload(
                entity.name,
                entity.kind,
                GeoBounds(entity.minLat, entity.minLon, entity.maxLat, entity.maxLon),
                entity.minZoom,
                entity.maxZoom,
                styleUrl,
            )
        }
    }

    fun delete(id: Long) {
        viewModelScope.launch { offlineAreaManager.deleteArea(id) }
    }
}
