package com.personaltrack.ui.history

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.personaltrack.data.AppContainer
import com.personaltrack.data.db.TrackPointEntity
import com.personaltrack.data.db.TripDao
import com.personaltrack.data.db.TripEntity
import com.personaltrack.data.db.WaypointDao
import com.personaltrack.data.db.WaypointEntity
import com.personaltrack.data.gpx.GpxImporter
import com.personaltrack.data.gpx.GpxParseOutcome
import com.personaltrack.data.gpx.GpxParser
import com.personaltrack.data.gpx.GpxWriter
import com.personaltrack.data.settings.MapMode
import com.personaltrack.data.settings.SettingsRepository
import com.personaltrack.data.trips.TripNaming
import com.personaltrack.data.trips.TripOperations
import com.personaltrack.ui.common.nextMapMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * Owns history data and every trip-editing operation (must-haves #3, #7, #10): list/detail
 * flows, rename/delete/split/crop (delegated to [TripOperations]), and GPX import/export. Takes
 * [tripDao]/[waypointDao] directly rather than the whole [AppContainer] so it stays cheap to unit
 * test (no [com.personaltrack.recording.RecordingControllerImpl] side effects from a real
 * container) — [factory] is what wires it up to a container at the call site.
 */
class HistoryViewModel(
    application: Application,
    private val tripDao: TripDao,
    private val waypointDao: WaypointDao,
    private val settings: SettingsRepository,
) : AndroidViewModel(application) {
    private val operations = TripOperations(tripDao, waypointDao, application)
    private val gpxImporter = GpxImporter(tripDao)

    private val eventsChannel = Channel<String>(Channel.BUFFERED)

    /** One-shot user-facing messages (import/export/crop/split results) for a Snackbar to collect. */
    val events = eventsChannel.receiveAsFlow()

    val trips =
        tripDao.observeCompletedTrips()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** The trip currently RECORDING, if any — surfaced as a live card at the top of the history list. */
    val activeTrip =
        tripDao.observeActiveTrip()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** Mirrors [SettingsRepository.map3dEnabled] for [TripDetailScreen], which has no ViewModel of its own. */
    val map3dEnabled =
        settings.map3dEnabled
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    fun toggleMap3d() {
        viewModelScope.launch { settings.setMap3dEnabled(!map3dEnabled.value) }
    }

    /** Mirrors [SettingsRepository.mapMode] for [TripDetailScreen], which has no ViewModel of its own. */
    val mapMode =
        settings.mapMode
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), MapMode.STANDARD)

    fun cycleMapMode() {
        viewModelScope.launch { settings.setMapMode(nextMapMode(mapMode.value)) }
    }

    fun observeTrip(tripId: Long) = tripDao.observeTrip(tripId)

    fun observePoints(tripId: Long): Flow<List<TrackPointEntity>> = tripDao.observePoints(tripId)

    fun observeWaypoints(tripId: Long): Flow<List<WaypointEntity>> = waypointDao.observeForTrip(tripId)

    fun rename(
        tripId: Long,
        name: String?,
    ) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { operations.rename(tripId, name?.trim()?.takeUnless { it.isBlank() }) }
        }
    }

    fun delete(
        tripId: Long,
        onDeleted: () -> Unit,
    ) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { operations.deleteTrip(tripId) }
            onDeleted()
        }
    }

    /** Splits at [atTs]; refusal (cut too close to an end) is reported through [events]. */
    fun split(
        tripId: Long,
        atTs: Long,
        onDone: (Boolean) -> Unit,
    ) {
        viewModelScope.launch {
            val newTripId = withContext(Dispatchers.IO) { operations.split(tripId, atTs) }
            if (newTripId == null) eventsChannel.send("Split point too close to an end — nothing to split.")
            onDone(newTripId != null)
        }
    }

    /** Deletes every trip in [ids] (bulk history-list selection). */
    fun deleteTrips(
        ids: Set<Long>,
        onDone: () -> Unit,
    ) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { ids.forEach { operations.deleteTrip(it) } }
            onDone()
        }
    }

    /** Merges [ids] chronologically into one trip; refusal (fewer than 2 resolve) is reported through [events]. */
    fun mergeTrips(
        ids: Set<Long>,
        onDone: (Long?) -> Unit,
    ) {
        viewModelScope.launch {
            val targetId = withContext(Dispatchers.IO) { operations.mergeTrips(ids.toList()) }
            if (targetId == null) eventsChannel.send("Merge refused — select at least 2 trips.")
            onDone(targetId)
        }
    }

    /** Crops both ends in one user action: drops points before [startTs] and after [endTs]. */
    fun cropRange(
        tripId: Long,
        startTs: Long,
        endTs: Long,
        onDone: (Boolean) -> Unit,
    ) {
        viewModelScope.launch {
            val endOk = withContext(Dispatchers.IO) { operations.cropEnd(tripId, endTs) }
            val startOk = endOk && withContext(Dispatchers.IO) { operations.cropStart(tripId, startTs) }
            val ok = endOk && startOk
            if (!ok) eventsChannel.send("Crop refused — at least 2 points must remain.")
            onDone(ok)
        }
    }

    fun importGpx(uri: Uri) {
        viewModelScope.launch {
            val message = withContext(Dispatchers.IO) { runImport(uri) }
            eventsChannel.send(message)
        }
    }

    private suspend fun runImport(uri: Uri): String {
        val resolver = getApplication<Application>().contentResolver
        val stream =
            try {
                resolver.openInputStream(uri)
            } catch (e: IOException) {
                null
            } ?: return "Could not open the selected file."
        return stream.use { input ->
            when (val outcome = GpxParser.parse(input)) {
                is GpxParseOutcome.Failure -> "Invalid GPX file: ${outcome.reason}"
                is GpxParseOutcome.Success -> {
                    val ids = gpxImporter.import(outcome.result)
                    if (ids.isEmpty()) {
                        "No track data found to import."
                    } else {
                        "Imported ${ids.size} trip${if (ids.size > 1) "s" else ""}."
                    }
                }
            }
        }
    }

    fun exportGpx(
        tripId: Long,
        uri: Uri,
    ) {
        viewModelScope.launch {
            val message = withContext(Dispatchers.IO) { runExport(tripId, uri) }
            eventsChannel.send(message)
        }
    }

    private suspend fun runExport(
        tripId: Long,
        uri: Uri,
    ): String {
        val trip = tripDao.getTrip(tripId) ?: return "Trip no longer exists."
        val points = tripDao.getPoints(tripId)
        val waypoints = waypointDao.getForTrip(tripId)
        return try {
            val opened =
                getApplication<Application>().contentResolver.openOutputStream(uri)?.use { out ->
                    GpxWriter.writeTrip(trip, points, waypoints, out)
                }
            if (opened == null) "Could not create the export file." else "Trip exported."
        } catch (e: IOException) {
            "Export failed: ${e.message}"
        }
    }

    fun suggestedFileName(trip: TripEntity): String {
        val safeName = (trip.name ?: TripNaming.defaultName(trip.startTs)).replace(Regex("[^A-Za-z0-9 _-]"), "_")
        return "$safeName.gpx"
    }

    companion object {
        fun factory(
            application: Application,
            container: AppContainer,
        ) = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                HistoryViewModel(application, container.tripDao, container.waypointDao, container.settings) as T
        }
    }
}
