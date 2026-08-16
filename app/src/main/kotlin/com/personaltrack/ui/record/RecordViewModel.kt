package com.personaltrack.ui.record

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.personaltrack.data.AppContainer
import com.personaltrack.data.db.TrackPointEntity
import com.personaltrack.data.db.TripEntity
import com.personaltrack.data.db.WaypointEntity
import com.personaltrack.data.db.WaypointMediaEntity
import com.personaltrack.data.settings.HeatmapMode
import com.personaltrack.data.settings.MapMode
import com.personaltrack.recording.RecordingSnapshot
import com.personaltrack.ui.common.PinStyle
import com.personaltrack.ui.common.nextHeatmapMode
import com.personaltrack.ui.common.nextMapMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Backs [RecordScreen]. Owns nothing on its own: recording start/stop delegate straight to
 * [AppContainer.recordingController] (the singleton engine from wave 1), the live track is Room's
 * own [com.personaltrack.data.db.TripDao.observePoints] switched to the active trip id, and waypoint
 * saves go through [AppContainer.waypointDao]. [appContext] is only used for [WaypointCapture]'s photo/
 * video files and URIs.
 *
 * Map surface settings ([mapMode]/[map3dEnabled]/[heatmapMode]) mirror [AppContainer.settings], same
 * `stateIn(WhileSubscribed)` pattern as [com.personaltrack.ui.history.HistoryViewModel] — the live map
 * on this screen needs the same base-map/relief/heatmap-mode controls as the global map and trip
 * detail screens. [showWaypoints] is deliberately NOT persisted (unlike the others): it is local,
 * per-screen-visit UI state, mirroring [com.personaltrack.ui.map.GlobalMapViewModel]'s own
 * showWaypoints.
 */
class RecordViewModel(
    private val container: AppContainer,
    private val appContext: Context,
) : ViewModel() {
    val snapshot: StateFlow<RecordingSnapshot> = container.recordingController.state

    @OptIn(ExperimentalCoroutinesApi::class)
    val tripPoints: StateFlow<List<TrackPointEntity>> =
        snapshot
            .map { it.tripId }
            .distinctUntilChanged()
            .flatMapLatest { tripId ->
                if (tripId != null) container.tripDao.observePoints(tripId) else flowOf(emptyList())
            }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), emptyList())

    /** Most recent finished trip, shown as a summary under the Start button in IDLE state. */
    val lastCompletedTrip: StateFlow<TripEntity?> =
        container.tripDao
            .observeCompletedTrips()
            .map { it.firstOrNull() }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), null)

    /** Mirrors [com.personaltrack.data.settings.SettingsRepository.mapMode]. STANDARD by default. */
    val mapMode: StateFlow<MapMode> =
        container.settings.mapMode
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), MapMode.STANDARD)

    /** Mirrors [com.personaltrack.data.settings.SettingsRepository.map3dEnabled]. False by default. */
    val map3dEnabled: StateFlow<Boolean> =
        container.settings.map3dEnabled
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), false)

    /** Mirrors [com.personaltrack.data.settings.SettingsRepository.heatmapMode]. TRACES by default. */
    val heatmapMode: StateFlow<HeatmapMode> =
        container.settings.heatmapMode
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), HeatmapMode.TRACES)

    private val _showWaypoints = MutableStateFlow(false)

    /** Local-only, not persisted (see class doc): resets to hidden on every fresh screen visit. */
    val showWaypoints: StateFlow<Boolean> = _showWaypoints.asStateFlow()

    val waypoints: StateFlow<List<WaypointEntity>> =
        container.waypointDao
            .observeAll()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), emptyList())

    fun start() = container.recordingController.start()

    /** Reopens [lastCompletedTrip] and appends new points to it — see [RecordScreen]'s resume dialog. */
    fun resume(tripId: Long) = container.recordingController.resume(tripId)

    fun stop() = container.recordingController.stop()

    /** Cycles the base-map mode (see [MapMode] / [nextMapMode]): STANDARD -> TERRAIN -> SATELLITE -> IGN -> MINIMAL -> STANDARD. */
    fun cycleMapMode() {
        viewModelScope.launch { container.settings.setMapMode(nextMapMode(mapMode.value)) }
    }

    fun toggleMap3d() {
        viewModelScope.launch { container.settings.setMap3dEnabled(!map3dEnabled.value) }
    }

    /** Cycles the heatmap mode (see [HeatmapMode] / [nextHeatmapMode]): TRACES -> HALO -> SPEED -> ALTITUDE -> TRACES. */
    fun cycleHeatmapMode() {
        viewModelScope.launch { container.settings.setHeatmapMode(nextHeatmapMode(heatmapMode.value)) }
    }

    fun toggleWaypoints() {
        _showWaypoints.value = !_showWaypoints.value
    }

    fun preparePhotoCapture(): WaypointCapture.Capture = WaypointCapture.preparePhoto(appContext)

    fun prepareVideoCapture(): WaypointCapture.Capture = WaypointCapture.prepareVideo(appContext)

    /** Fire-and-forget cleanup for a capture the sheet discarded (removed draft, cancelled/failed capture, dismiss). */
    fun discardCapture(relativePath: String) {
        viewModelScope.launch(Dispatchers.IO) { WaypointCapture.discard(appContext, relativePath) }
    }

    suspend fun saveWaypoint(
        tripId: Long?,
        lat: Double,
        lon: Double,
        name: String,
        note: String,
        style: PinStyle,
        media: List<MediaDraft>,
    ) {
        withContext(Dispatchers.IO) {
            container.waypointDao.insertWithMedia(
                WaypointEntity(
                    tripId = tripId,
                    ts = System.currentTimeMillis(),
                    lat = lat,
                    lon = lon,
                    name = name,
                    note = note,
                    colorHex = style.colorHex,
                    shape = style.shape,
                    emoji = style.emoji,
                ),
                media.mapIndexed { index, draft ->
                    WaypointMediaEntity(
                        waypointId = 0,
                        type = draft.type,
                        path = draft.relativePath,
                        title = draft.title.trim(),
                        description = draft.description.trim(),
                        sortOrder = index,
                    )
                },
            )
        }
    }

    companion object {
        private const val STOP_TIMEOUT_MS = 5_000L
    }
}

class RecordViewModelFactory(
    private val container: AppContainer,
    private val appContext: Context,
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T = RecordViewModel(container, appContext) as T
}
