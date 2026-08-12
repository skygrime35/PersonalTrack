package com.personaltrack.ui.offline

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.personaltrack.data.db.OfflineAreaDao
import com.personaltrack.data.db.OfflineAreaKind
import com.personaltrack.map.GeoBounds
import com.personaltrack.map.OfflineContentManager
import com.personaltrack.map.OfflineContentSelection
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Backs [OfflineMapsScreen] (must-have #4): the merged area list (Room row + live progress per
 * content), starting/adding/retrying/deleting downloads. Downloads themselves run on
 * [offlineContentManager]'s own app-scoped coroutine scope, not [viewModelScope], so they (and
 * their progress) survive leaving this screen — [progressByArea] is what [areas] observes to
 * reflect that live.
 */
class OfflineMapsViewModel(
    private val offlineContentManager: OfflineContentManager,
    offlineAreaDao: OfflineAreaDao,
) : ViewModel() {
    val areas =
        combine(offlineAreaDao.observeAll(), offlineContentManager.progressByArea) { entities, progressByArea ->
            mergeOfflineAreas(entities, progressByArea)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    init {
        viewModelScope.launch { offlineContentManager.reconcile() }
    }

    /** Starts a new download (pack or custom area) for whichever content(s) [selection] asks for. */
    fun startDownload(
        name: String,
        kind: OfflineAreaKind,
        bounds: GeoBounds,
        minZoom: Int,
        maxZoom: Int,
        styleUrl: String,
        selection: OfflineContentSelection,
    ) {
        offlineContentManager.startDownload(name, kind, bounds, minZoom, maxZoom, styleUrl, selection)
    }

    /** Adds terrain to an area that didn't have it. */
    fun addTerrain(areaId: Long) {
        offlineContentManager.addTerrain(areaId)
    }

    /** Retries a FAILED base-map content in place. */
    fun retryBase(
        areaId: Long,
        styleUrl: String,
    ) {
        offlineContentManager.retryBase(areaId, styleUrl)
    }

    /** Retries a FAILED terrain content in place. */
    fun retryTerrain(areaId: Long) {
        offlineContentManager.retryTerrain(areaId)
    }

    fun delete(id: Long) {
        offlineContentManager.delete(id)
    }
}
