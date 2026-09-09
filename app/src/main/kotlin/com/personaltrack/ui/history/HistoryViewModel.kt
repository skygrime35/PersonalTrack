package com.personaltrack.ui.history

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.personaltrack.R
import com.personaltrack.data.AppContainer
import com.personaltrack.data.db.TrackPointEntity
import com.personaltrack.data.db.TripDao
import com.personaltrack.data.db.TripEntity
import com.personaltrack.data.db.WaypointDao
import com.personaltrack.data.db.WaypointEntity
import com.personaltrack.data.gpx.GpxImporter
import com.personaltrack.data.gpx.GpxParseError
import com.personaltrack.data.gpx.GpxParseOutcome
import com.personaltrack.data.gpx.GpxParser
import com.personaltrack.data.gpx.GpxWriter
import com.personaltrack.data.settings.MapMode
import com.personaltrack.data.settings.SettingsRepository
import com.personaltrack.data.trips.TripNaming
import com.personaltrack.data.trips.TripOperations
import com.personaltrack.stats.TrackPresenter
import com.personaltrack.ui.common.nextMapMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.text.Normalizer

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
    /** Read-side presentation of stored points (see [TrackPresenter]). Defaults to a presenter with
     *  neither geoid nor DEM so a unit test can build this ViewModel without the Android-backed
     *  elevation sources; production wiring comes from [AppContainer.trackPresenter] via [factory]. */
    private val presenter: TrackPresenter = TrackPresenter(),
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

    /**
     * [TripDetailScreen]'s points, presented (see [TrackPresenter]) rather than raw: this is the one
     * place a stored trip is drawn full-resolution, so the smoothing toggle has to reach it, and
     * combining the two flows is what makes flipping the toggle re-emit without leaving the screen.
     * Crop/split still work off this list: presentation never touches `ts` or `segment`.
     */
    fun observePoints(tripId: Long): Flow<List<TrackPointEntity>> =
        combine(tripDao.observePoints(tripId), settings.smoothedTracksEnabled) { points, smoothed ->
            presenter.present(points, smoothed).points
        }.flowOn(Dispatchers.Default)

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
            if (newTripId == null) eventsChannel.send(getString(R.string.history_split_refused))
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
            if (targetId == null) eventsChannel.send(getString(R.string.history_merge_refused))
            onDone(targetId)
        }
    }

    /**
     * The trips and points [MergePreviewScreen] renders — chronological order, oldest first
     * (mirrors [TripOperations.mergeTrips]'s target choice). Null while no preview is open.
     */
    private val mergePreviewFlow = MutableStateFlow<MergePreview?>(null)
    val mergePreview: StateFlow<MergePreview?> = mergePreviewFlow.asStateFlow()

    /**
     * Loads [ids] (and every point they own) once and opens the merge preview. Shares
     * [TripOperations.resolveForMerge] with [TripOperations.mergeTrips] for the id-resolution +
     * chronological-ordering rule: ids that no longer exist are silently dropped, and fewer than 2
     * resolved trips refuses (reported through [events]) instead of opening the preview — matching
     * the refusal a same-input [mergeTrips] call would report.
     */
    fun openMergePreview(ids: Set<Long>) {
        viewModelScope.launch {
            val preview =
                withContext(Dispatchers.IO) {
                    val trips = operations.resolveForMerge(ids)
                    if (trips.size < 2) {
                        null
                    } else {
                        // presentByTrip, not present: this list mixes several trips and each must be
                        // smoothed on its own (see [TrackPresenter.presentByTrip]).
                        val raw = tripDao.getPointsForTrips(trips.map { it.id }.toSet())
                        val points = presenter.presentByTrip(raw, settings.smoothedTracksEnabled.first()).points.groupBy { it.tripId }
                        MergePreview(trips, points)
                    }
                }
            if (preview == null) {
                eventsChannel.send(getString(R.string.history_merge_refused))
            } else {
                mergePreviewFlow.value = preview
            }
        }
    }

    fun closeMergePreview() {
        mergePreviewFlow.value = null
    }

    /**
     * [trips] is chronological (oldest first); [pointsByTrip] keys are trip ids, each already
     * sorted by ts (see [TripDao.getPointsForTrips]).
     */
    data class MergePreview(
        val trips: List<TripEntity>,
        val pointsByTrip: Map<Long, List<TrackPointEntity>>,
    )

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
            if (!ok) eventsChannel.send(getString(R.string.history_crop_refused))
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
            } ?: return getString(R.string.history_import_open_failed)
        return stream.use { input ->
            when (val outcome = GpxParser.parse(input)) {
                is GpxParseOutcome.Failure ->
                    getString(R.string.history_import_invalid, getString(gpxErrorStringRes(outcome.error)))
                is GpxParseOutcome.Success -> {
                    val ids = gpxImporter.import(outcome.result)
                    if (ids.isEmpty()) {
                        getString(R.string.history_import_empty)
                    } else {
                        getApplication<Application>().resources.getQuantityString(
                            R.plurals.history_import_done,
                            ids.size,
                            ids.size,
                        )
                    }
                }
            }
        }
    }

    private fun gpxErrorStringRes(error: GpxParseError): Int =
        when (error) {
            GpxParseError.NOT_XML -> R.string.history_gpx_error_not_xml
            GpxParseError.IO -> R.string.history_gpx_error_io
            GpxParseError.NOT_GPX -> R.string.history_gpx_error_not_gpx
            GpxParseError.EMPTY -> R.string.history_gpx_error_empty
            GpxParseError.NO_DATA -> R.string.history_gpx_error_no_data
        }

    private fun getString(
        resId: Int,
        vararg formatArgs: Any,
    ): String = getApplication<Application>().getString(resId, *formatArgs)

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
        val trip = tripDao.getTrip(tripId) ?: return getString(R.string.history_export_missing_trip)
        // Presented, like everything else read back from storage: an exported <ele> is then a height
        // above mean sea level, which is what every other tool reading the file expects.
        val points = presenter.present(tripDao.getPoints(tripId), settings.smoothedTracksEnabled.first()).points
        val waypoints = waypointDao.getForTrip(tripId)
        return try {
            val opened =
                getApplication<Application>().contentResolver.openOutputStream(uri)?.use { out ->
                    GpxWriter.writeTrip(trip, points, waypoints, out)
                }
            if (opened == null) getString(R.string.history_export_create_failed) else getString(R.string.history_export_done)
        } catch (e: IOException) {
            getString(R.string.history_export_failed, e.message ?: "")
        }
    }

    fun suggestedFileName(trip: TripEntity): String {
        val rawName = trip.name ?: TripNaming.defaultName(trip.startTs)
        val ascii = Normalizer.normalize(rawName, Normalizer.Form.NFD).replace(Regex("\\p{M}"), "")
        val safeName = ascii.replace(Regex("[^A-Za-z0-9 _-]"), "_")
        return "$safeName.gpx"
    }

    companion object {
        fun factory(
            application: Application,
            container: AppContainer,
        ) = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                HistoryViewModel(application, container.tripDao, container.waypointDao, container.settings, container.trackPresenter) as T
        }
    }
}
