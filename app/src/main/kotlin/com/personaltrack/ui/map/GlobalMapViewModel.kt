package com.personaltrack.ui.map

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.personaltrack.data.AppContainer
import com.personaltrack.data.db.TripDao
import com.personaltrack.data.db.WaypointDao
import com.personaltrack.data.db.WaypointEntity
import com.personaltrack.data.settings.HeatmapMode
import com.personaltrack.data.settings.SettingsRepository
import com.personaltrack.map.TrackRenderer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class GlobalMapUiState(
    val isLoading: Boolean = true,
    val heatmapMode: HeatmapMode = HeatmapMode.TRACES,
    val periodFilter: PeriodFilter = PeriodFilter.AllTime,
    val showWaypoints: Boolean = false,
    /** Present only in TRACES mode: one line per trip. */
    val tracksByTrip: Map<Long, List<TrackRenderer.TrackPoint>> = emptyMap(),
    /** Present in both modes: every displayed fix, flattened (used by HALO and for camera bounds). */
    val allPoints: List<TrackRenderer.TrackPoint> = emptyList(),
    val waypoints: List<WaypointEntity> = emptyList(),
    /** Whether any completed trip exists at all, regardless of the current period filter. */
    val hasAnyTripEver: Boolean = false,
)

/** Drives the global map + heatmap toggle + period filter (must-have #8). Never touches the UI toolkit. */
class GlobalMapViewModel(
    private val tripDao: TripDao,
    private val waypointDao: WaypointDao,
    private val settings: SettingsRepository,
) : ViewModel() {
    private val periodFilter = MutableStateFlow<PeriodFilter>(PeriodFilter.AllTime)
    private val showWaypoints = MutableStateFlow(false)
    private val _uiState = MutableStateFlow(GlobalMapUiState())
    val uiState: StateFlow<GlobalMapUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            combine(periodFilter, tripDao.observeCompletedTrips()) { filter, trips -> filter to trips.isNotEmpty() }
                .collectLatest { (filter, hasAnyTripEver) -> loadData(filter, hasAnyTripEver) }
        }
        viewModelScope.launch {
            settings.heatmapMode.collect { mode -> _uiState.update { it.copy(heatmapMode = mode) } }
        }
        viewModelScope.launch {
            showWaypoints.collect { show -> _uiState.update { it.copy(showWaypoints = show) } }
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
        val next = if (_uiState.value.heatmapMode == HeatmapMode.TRACES) HeatmapMode.HALO else HeatmapMode.TRACES
        viewModelScope.launch { settings.setHeatmapMode(next) }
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
    ) {
        _uiState.update { it.copy(isLoading = true, periodFilter = filter, hasAnyTripEver = hasAnyTripEver) }
        val range = filter.range()
        val points =
            withContext(Dispatchers.IO) {
                val raw = if (range == null) tripDao.getAllPoints() else tripDao.getPointsBetween(range.first, range.last)
                TrackDownsampler.downsample(raw)
            }
        val waypoints =
            withContext(Dispatchers.IO) {
                waypointDao.getAll().filter { range == null || it.ts in range }
            }
        val tracksByTrip =
            points
                .groupBy({ it.tripId }, { TrackRenderer.TrackPoint(it.lat, it.lon, it.segment) })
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
