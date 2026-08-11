package com.personaltrack.ui.record

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.personaltrack.data.AppContainer
import com.personaltrack.data.db.TrackPointEntity
import com.personaltrack.data.db.TripEntity
import com.personaltrack.data.db.WaypointEntity
import com.personaltrack.recording.RecordingSnapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withContext

/**
 * Backs [RecordScreen]. Owns nothing on its own: recording start/stop delegate straight to
 * [AppContainer.recordingController] (the singleton engine from wave 1), the live track is Room's
 * own [com.personaltrack.data.db.TripDao.observePoints] switched to the active trip id, and waypoint
 * saves go through [AppContainer.waypointDao]. [appContext] is only used for the photo file/URI.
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

    fun start() = container.recordingController.start()

    fun stop() = container.recordingController.stop()

    fun preparePhotoCapture(): WaypointPhoto.Capture = WaypointPhoto.prepare(appContext)

    suspend fun saveWaypoint(
        tripId: Long?,
        lat: Double,
        lon: Double,
        name: String,
        note: String,
        photoRelativePath: String?,
    ) {
        withContext(Dispatchers.IO) {
            container.waypointDao.insert(
                WaypointEntity(
                    tripId = tripId,
                    ts = System.currentTimeMillis(),
                    lat = lat,
                    lon = lon,
                    name = name,
                    note = note,
                    photoPath = photoRelativePath,
                ),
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
