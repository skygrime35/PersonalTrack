package com.personaltrack.ui.stats

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.personaltrack.data.AppContainer
import com.personaltrack.data.db.TripDao
import com.personaltrack.data.db.TripEntity
import com.personaltrack.stats.ExplorationEngine
import com.personaltrack.stats.Granularity
import com.personaltrack.stats.SpeedEngine
import com.personaltrack.stats.StatsEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Observes completed trips so the screen refreshes whenever a new trip lands, running
 * [StatsEngine]/[ExplorationEngine] off the main thread. Switching the period-chart granularity only
 * re-derives [StatsEngine.periodSeries] from the already-loaded trips (cheap, pure) instead of
 * hitting the database again.
 */
class StatsViewModel(private val tripDao: TripDao) : ViewModel() {
    private var trips: List<TripEntity> = emptyList()
    private var granularity: Granularity = Granularity.WEEK

    private val _state = MutableStateFlow<StatsUiState>(StatsUiState.Loading)
    val state: StateFlow<StatsUiState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            tripDao.observeCompletedTrips().collect { loadedTrips ->
                val points = withContext(Dispatchers.IO) { tripDao.getAllPoints() }
                trips = loadedTrips
                val loaded =
                    withContext(Dispatchers.Default) {
                        StatsUiState.Loaded(
                            granularity = granularity,
                            periodSeries = StatsEngine.periodSeries(loadedTrips, granularity),
                            records = StatsEngine.records(loadedTrips),
                            hourlyProfile = StatsEngine.hourlyProfile(loadedTrips, points),
                            weekdayProfile = StatsEngine.weekdayProfile(loadedTrips),
                            exploration = ExplorationEngine.explorationStats(points),
                            speedRecords = SpeedEngine.speedRecords(loadedTrips, points),
                        )
                    }
                _state.value = loaded
            }
        }
    }

    fun selectGranularity(newGranularity: Granularity) {
        val current = _state.value
        if (granularity == newGranularity || current !is StatsUiState.Loaded) return
        granularity = newGranularity
        viewModelScope.launch {
            val newSeries = withContext(Dispatchers.Default) { StatsEngine.periodSeries(trips, newGranularity) }
            _state.value = current.copy(granularity = newGranularity, periodSeries = newSeries)
        }
    }

    companion object {
        fun factory(container: AppContainer): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T = StatsViewModel(container.tripDao) as T
            }
    }
}
