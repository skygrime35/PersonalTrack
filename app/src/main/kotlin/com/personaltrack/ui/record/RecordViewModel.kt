package com.personaltrack.ui.record

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.personaltrack.core.HudMetric
import com.personaltrack.data.AppContainer
import com.personaltrack.data.db.TrackPointEntity
import com.personaltrack.data.db.TripEntity
import com.personaltrack.data.db.WaypointEntity
import com.personaltrack.data.db.WaypointMediaEntity
import com.personaltrack.data.settings.HeatmapMode
import com.personaltrack.data.settings.MapMode
import com.personaltrack.data.settings.SettingsRepository
import com.personaltrack.data.trips.TripNaming
import com.personaltrack.recording.RecordingSnapshot
import com.personaltrack.recording.RecordingStatus
import com.personaltrack.stats.PresentedTrack
import com.personaltrack.stats.TripSummary
import com.personaltrack.stats.TripSummaryCalculator
import com.personaltrack.ui.common.PinStyle
import com.personaltrack.ui.common.nextHeatmapMode
import com.personaltrack.ui.common.nextMapMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.sample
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
 * Map surface settings ([mapMode]/[map3dEnabled]/[heatmapMode]/[showWaypoints]) mirror
 * [AppContainer.settings], same `stateIn(WhileSubscribed)` pattern as
 * [com.personaltrack.ui.history.HistoryViewModel] — the live map on this screen needs the same
 * base-map/relief/heatmap-mode/waypoints controls as the global map and trip detail screens.
 */
class RecordViewModel(
    private val container: AppContainer,
    private val appContext: Context,
) : ViewModel() {
    val snapshot: StateFlow<RecordingSnapshot> = container.recordingController.state

    // Rate-limited via `sample`, same pattern (and interval) as GlobalMapViewModel's `activeTrip` —
    // see that class's doc: a live GPS fix only needs to grow the on-map track, never a full re-map
    // of the entire trip's points on every single fix. `sample` is safe here because `observePoints`
    // is a hot, never-completing Room flow for as long as something collects it (this StateFlow's own
    // WhileSubscribed keeps it alive across the screen's lifetime): the sampling ticker always gets a
    // chance to fire and flush the latest value, it never gets cancelled mid-window and drops it.
    //
    // Presented (see [com.personaltrack.stats.TrackPresenter]) after the sampling, on
    // Dispatchers.Default: the trip being recorded is drawn on this screen, on the global map and,
    // the moment it is stopped, in the trip detail — presenting it here too is what keeps the trace
    // and the HUD's altitude figures from jumping when the recording ends. The extra pass is one
    // O(n) walk per sampling tick over a list this flow already re-emits whole. Both sides are kept:
    // [liveSummary] takes its speed and count from the raw fixes and its altitudes from the presented
    // ones, so a display preference never moves what the recording measured.
    @OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
    private val liveTrack: StateFlow<LiveTrack> =
        combine(
            snapshot
                .map { it.tripId }
                .distinctUntilChanged()
                .flatMapLatest { tripId ->
                    if (tripId != null) container.tripDao.observePoints(tripId) else flowOf(emptyList())
                },
            container.settings.smoothedTracksEnabled,
        ) { points, smoothed -> points to smoothed }
            .sample(TRIP_POINTS_SAMPLE_INTERVAL_MS)
            .map { (points, smoothed) ->
                LiveTrack(points, withContext(Dispatchers.Default) { container.trackPresenter.present(points, smoothed) })
            }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), LiveTrack())

    /** The live track as [RecordScreen] draws it: presented points, see [liveTrack]. */
    val tripPoints: StateFlow<List<TrackPointEntity>> =
        liveTrack
            .map { it.presented.points }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), emptyList())

    /** Every completed trip, newest first: backs [ResumeTripPicker], opened from the resume-last-trip
     *  dialog's "Resume another trip…" choice, or straight from the Idle screen when there is no last
     *  trip to prime that dialog with. */
    val resumableTrips: StateFlow<List<TripEntity>> =
        container.tripDao
            .observeCompletedTrips()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), emptyList())

    /** Most recent finished trip, shown as a summary under the Start button in IDLE state. Derived
     *  from [resumableTrips] (same ordering, newest first) rather than its own
     *  [com.personaltrack.data.db.TripDao.observeCompletedTrips] collection, so the two flows share
     *  one live Room query instead of running it twice. */
    val lastCompletedTrip: StateFlow<TripEntity?> =
        resumableTrips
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

    /** Mirrors [com.personaltrack.data.settings.SettingsRepository.showWaypoints]. False by default. */
    val showWaypoints: StateFlow<Boolean> =
        container.settings.showWaypoints
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), false)

    /** Mirrors [com.personaltrack.data.settings.SettingsRepository.hudMetrics]: which stats
     *  [com.personaltrack.ui.common.StatsHud] shows while recording, owner-picked on the
     *  Personalization screen. [SettingsRepository.DEFAULT_HUD_METRICS] until the first read lands. */
    val hudMetrics: StateFlow<List<HudMetric>> =
        container.settings.hudMetrics
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), SettingsRepository.DEFAULT_HUD_METRICS)

    /** Mirrors [com.personaltrack.data.settings.SettingsRepository.legendShowUnits]. True by default. */
    val legendShowUnits: StateFlow<Boolean> =
        container.settings.legendShowUnits
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), true)

    /**
     * Live [TripSummary] backing [com.personaltrack.ui.common.StatsHud] on [RecordScreen] — null
     * whenever nothing is RECORDING (including the brief window right after Stop, before the next
     * [snapshot] emission lands). Recomputed from [snapshot] (distance/elapsed/moving time — not
     * persisted on [TripEntity] until the trip completes) and [tripPoints] (already sampled at
     * [TRIP_POINTS_SAMPLE_INTERVAL_MS], see that flow's own doc) in this one combined [StateFlow]
     * rather than in the composable: [liveTrack] can hold thousands of fixes on a long trip, and
     * [TripSummaryCalculator.compute]'s D+/D- walk would otherwise re-run on every recomposition.
     */
    val liveSummary: StateFlow<TripSummary?> =
        combine(snapshot, liveTrack) { snap, track ->
            if (snap.status != RecordingStatus.RECORDING) {
                null
            } else {
                TripSummaryCalculator.compute(
                    track.raw,
                    track.presented,
                    snap.distanceMeters,
                    snap.elapsedMillis,
                    snap.movingTimeMillis,
                )
            }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), null)

    /**
     * Waypoints of the trip currently being recorded/resumed — not every waypoint ever saved (that
     * global view belongs to [com.personaltrack.ui.map.GlobalMapViewModel] and the trip detail
     * screen). Re-subscribes to [com.personaltrack.data.db.WaypointDao.observeForTrip] whenever the
     * active trip id changes, mirroring [tripPoints]'s own `snapshot.map { it.tripId }` pattern; no
     * active trip (IDLE) means no waypoints to show.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    val waypoints: StateFlow<List<WaypointEntity>> =
        snapshot
            .map { it.tripId }
            .distinctUntilChanged()
            .flatMapLatest { tripId ->
                if (tripId != null) container.waypointDao.observeForTrip(tripId) else flowOf(emptyList())
            }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), emptyList())

    /**
     * Display name of the trip currently recording/resumed (SPECS trip-name button): the trip's own
     * [TripEntity.name] if it was renamed, else [TripNaming.defaultName] falls back on its start
     * time — same "name or default" resolution [com.personaltrack.ui.map.GlobalMapScreen]'s
     * trip-picker dialog uses for a completed trip's label. Re-subscribes to
     * [com.personaltrack.data.db.TripDao.observeTrip] whenever the active trip id changes, same
     * `snapshot.map { it.tripId }` pattern as [tripPoints]/[waypoints] above. Null whenever there is
     * no active trip (IDLE) or the trip row hasn't loaded yet.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    val currentTripName: StateFlow<String?> =
        snapshot
            .map { it.tripId }
            .distinctUntilChanged()
            .flatMapLatest { tripId ->
                if (tripId != null) {
                    container.tripDao.observeTrip(tripId).map { trip -> trip?.let { it.name ?: TripNaming.defaultName(it.startTs) } }
                } else {
                    flowOf(null)
                }
            }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), null)

    fun start() = container.recordingController.start()

    /** Reopens the given completed trip — [lastCompletedTrip] from the resume-last-trip dialog, or any
     *  other one picked via [ResumeTripPicker] — and appends new points to it; [RecordingController.resume]
     *  was always generic over an arbitrary trip id, never limited to "the last trip". */
    fun resume(tripId: Long) = container.recordingController.resume(tripId)

    fun stop() = container.recordingController.stop()

    /** Renames the current trip (SPECS trip-name dialog): trims [name] and refuses (no-op) if that
     *  leaves it blank — mirrors [com.personaltrack.ui.history.HistoryViewModel.rename]'s trim, but
     *  never clears the name to null the way that screen's rename does, since this dialog has no
     *  "reset to the default name" affordance. */
    fun renameTrip(
        tripId: Long,
        name: String,
    ) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) { container.tripDao.renameTrip(tripId, trimmed) }
    }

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
        viewModelScope.launch { container.settings.setShowWaypoints(!showWaypoints.value) }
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
        ts: Long? = null,
    ) {
        withContext(Dispatchers.IO) {
            container.waypointDao.insertWithMedia(
                WaypointEntity(
                    tripId = tripId,
                    ts = ts ?: System.currentTimeMillis(),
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
        private const val TRIP_POINTS_SAMPLE_INTERVAL_MS = 1_000L
    }
}

/** One sampling tick of the trip being recorded, raw and presented side by side — see [RecordViewModel.liveTrack]. */
private data class LiveTrack(
    val raw: List<TrackPointEntity> = emptyList(),
    val presented: PresentedTrack = PresentedTrack.raw(raw),
)

class RecordViewModelFactory(
    private val container: AppContainer,
    private val appContext: Context,
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T = RecordViewModel(container, appContext) as T
}
