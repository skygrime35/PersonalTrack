package com.personaltrack.ui.map

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.personaltrack.data.AppContainer
import com.personaltrack.data.db.TrackPointEntity
import com.personaltrack.data.db.TripDao
import com.personaltrack.data.db.WaypointDao
import com.personaltrack.data.db.WaypointEntity
import com.personaltrack.data.settings.HeatmapMode
import com.personaltrack.data.settings.SettingsRepository
import com.personaltrack.map.TrackRenderer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class GlobalMapUiState(
    val isLoading: Boolean = true,
    val heatmapMode: HeatmapMode = HeatmapMode.TRACES,
    val periodFilter: PeriodFilter = PeriodFilter.AllTime,
    val showWaypoints: Boolean = false,
    val map3dEnabled: Boolean = false,
    /** Present only in TRACES mode: one line per trip. Includes the active trip, if any, growing live. */
    val tracksByTrip: Map<Long, List<TrackRenderer.TrackPoint>> = emptyMap(),
    /** Present in both modes: every displayed fix, flattened (used by HALO and for camera bounds). */
    val allPoints: List<TrackRenderer.TrackPoint> = emptyList(),
    val waypoints: List<WaypointEntity> = emptyList(),
    /** Whether any trip exists at all (completed, or currently recording), regardless of the period filter. */
    val hasAnyTripEver: Boolean = false,
)

/** The trip currently being recorded, if any, paired with its points — always "now", never period-filtered. */
private data class ActiveTrip(val tripId: Long?, val points: List<TrackPointEntity>)

/** Drives the global map + heatmap toggle + period filter (must-have #8). Never touches the UI toolkit. */
class GlobalMapViewModel(
    private val tripDao: TripDao,
    private val waypointDao: WaypointDao,
    private val settings: SettingsRepository,
) : ViewModel() {
    private val periodFilter = MutableStateFlow<PeriodFilter>(PeriodFilter.AllTime)
    private val showWaypoints = MutableStateFlow(false)
    private var hasLoadedOnce = false
    private val _uiState = MutableStateFlow(GlobalMapUiState())
    val uiState: StateFlow<GlobalMapUiState> = _uiState.asStateFlow()

    /** The trip currently being recorded (if any) and its points, growing live via [TripDao.observePoints]. */
    private val activeTrip: Flow<ActiveTrip> =
        tripDao.observeActiveTrip().flatMapLatest { trip ->
            if (trip == null) {
                flowOf(ActiveTrip(null, emptyList()))
            } else {
                tripDao.observePoints(trip.id).map { points -> ActiveTrip(trip.id, points) }
            }
        }

    init {
        viewModelScope.launch {
            combine(periodFilter, tripDao.observeCompletedTrips(), activeTrip) { filter, completed, active ->
                Triple(filter, completed.isNotEmpty() || active.tripId != null, active)
            }.collectLatest { (filter, hasAnyTripEver, active) -> loadData(filter, hasAnyTripEver, active) }
        }
        viewModelScope.launch {
            settings.heatmapMode.collect { mode -> _uiState.update { it.copy(heatmapMode = mode) } }
        }
        viewModelScope.launch {
            showWaypoints.collect { show -> _uiState.update { it.copy(showWaypoints = show) } }
        }
        viewModelScope.launch {
            settings.map3dEnabled.collect { enabled -> _uiState.update { it.copy(map3dEnabled = enabled) } }
        }
    }

    fun setPeriodFilter(filter: PeriodFilter) {
        periodFilter.value = filter
    }

    fun resetPeriodFilter() = setPeriodFilter(PeriodFilter.AllTime)

    fun toggleWaypoints() {
        showWaypoints.value = !showWaypoints.value
    }

    fun toggleHeatmapMode() {
        val next =
            when (_uiState.value.heatmapMode) {
                HeatmapMode.TRACES -> HeatmapMode.HALO
                HeatmapMode.HALO -> HeatmapMode.SPEED
                HeatmapMode.SPEED -> HeatmapMode.TRACES
            }
        viewModelScope.launch { settings.setHeatmapMode(next) }
    }

    fun toggleMap3d() {
        val next = !_uiState.value.map3dEnabled
        viewModelScope.launch { settings.setMap3dEnabled(next) }
    }

    /**
     * Fallback for the "center on me" action when a fresh GPS fix isn't available: the most
     * recent point ever recorded, regardless of the active period filter. Null when the device
     * has no track point at all yet.
     */
    suspend fun lastKnownTrackPoint(): TrackRenderer.TrackPoint? =
        withContext(Dispatchers.IO) {
            tripDao.getAllPoints().maxByOrNull { it.ts }?.let { TrackRenderer.TrackPoint(it.lat, it.lon, it.segment) }
        }

    private suspend fun loadData(
        filter: PeriodFilter,
        hasAnyTripEver: Boolean,
        active: ActiveTrip,
    ) {
        // Spinner only before the very first data lands: live-recording refreshes re-enter here on
        // every GPS fix, and flashing the centered loader each time reads as a blinking green dot.
        _uiState.update { it.copy(isLoading = !hasLoadedOnce, periodFilter = filter, hasAnyTripEver = hasAnyTripEver) }
        val range = filter.range()
        val points =
            withContext(Dispatchers.IO) {
                val raw = if (range == null) tripDao.getAllPoints() else tripDao.getPointsBetween(range.first, range.last)
                // The active trip's own rows are excluded here: they're merged back in below from the
                // live observePoints() flow instead, so growth during recording is immediate rather
                // than waiting for the next period-filter/completed-trips reload.
                TrackDownsampler.downsample(raw.filter { it.tripId != active.tripId })
            }
        val waypoints =
            withContext(Dispatchers.IO) {
                waypointDao.getAll().filter { range == null || it.ts in range }
            }
        val tracksByTrip =
            points
                .groupBy({ it.tripId }, { it.toTrackPoint() })
                .let { completed ->
                    // The active trip is never period-filtered — it's "now" by definition — and is
                    // merged in unconditionally so it shows in every mode (TRACES/HALO/SPEED).
                    if (active.tripId != null && active.points.isNotEmpty()) {
                        completed + (active.tripId to active.points.map { it.toTrackPoint() })
                    } else {
                        completed
                    }
                }
        hasLoadedOnce = true
        _uiState.update {
            it.copy(
                isLoading = false,
                tracksByTrip = tracksByTrip,
                allPoints = tracksByTrip.values.flatten(),
                waypoints = waypoints,
                hasAnyTripEver = hasAnyTripEver,
            )
        }
    }

    companion object {
        fun factory(container: AppContainer): ViewModelProvider.Factory =
            viewModelFactory {
                initializer { GlobalMapViewModel(container.tripDao, container.waypointDao, container.settings) }
            }
    }
}

/** [ts]/[speedMps]/[altitude] are only consumed by SPEED mode and 3D coloring — see [TrackRenderer.TrackPoint]'s doc. */
private fun TrackPointEntity.toTrackPoint(): TrackRenderer.TrackPoint = TrackRenderer.TrackPoint(lat, lon, segment, ts, speedMps, altitude)
