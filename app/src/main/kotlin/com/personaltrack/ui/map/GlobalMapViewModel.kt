package com.personaltrack.ui.map

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.personaltrack.core.HudMetric
import com.personaltrack.data.AppContainer
import com.personaltrack.data.db.TrackPointEntity
import com.personaltrack.data.db.TripDao
import com.personaltrack.data.db.TripEntity
import com.personaltrack.data.db.WaypointDao
import com.personaltrack.data.db.WaypointEntity
import com.personaltrack.data.settings.HeatmapMode
import com.personaltrack.data.settings.MapMode
import com.personaltrack.data.settings.SettingsRepository
import com.personaltrack.data.trips.LiveTrackFeed
import com.personaltrack.map.TrackRenderer
import com.personaltrack.map.toTrackPoint
import com.personaltrack.recording.RecordingController
import com.personaltrack.recording.RecordingStatus
import com.personaltrack.stats.HudAggregationCalculator
import com.personaltrack.stats.LiveTrack
import com.personaltrack.stats.TrackPresenter
import com.personaltrack.stats.TripSummary
import com.personaltrack.stats.TripSummaryCalculator
import com.personaltrack.ui.common.nextHeatmapMode
import com.personaltrack.ui.common.nextMapMode
import com.personaltrack.ui.common.whileObserved
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Grace period before the live trip stops being pulled once the screen stops observing [GlobalMapViewModel.uiState]. */
private const val LIVE_STOP_TIMEOUT_MS = 5_000L

/**
 * HALO/camera-bounds point cap (perf note, audit #1): additive GPU blending cost is proportional to
 * point count, and the pre-existing [TrackDownsampler.DOWNSAMPLE_THRESHOLD] (200k) is effectively a
 * no-op for any realistic history size, so up to ~200k raw fixes were being handed to the heatmap
 * layer. 25k stays fluid on pan at high zoom; TRACES/SPEED (line rendering, not per-point blending)
 * keep the original, much higher cap.
 */
private const val HEATMAP_POINT_THRESHOLD = 25_000

data class GlobalMapUiState(
    val isLoading: Boolean = true,
    val heatmapMode: HeatmapMode = HeatmapMode.TRACES,
    val displayFilter: TripDisplayFilter = TripDisplayFilter.Period(PeriodFilter.AllTime),
    val showWaypoints: Boolean = false,
    val map3dEnabled: Boolean = false,
    val mapMode: MapMode = MapMode.STANDARD,
    /** Present only in TRACES mode: one line per trip. Includes the active trip, if any, growing live. */
    val tracksByTrip: Map<Long, List<TrackRenderer.TrackPoint>> = emptyMap(),
    /** Present in both modes: every displayed fix, flattened (used by HALO and for camera bounds). */
    val allPoints: List<TrackRenderer.TrackPoint> = emptyList(),
    val waypoints: List<WaypointEntity> = emptyList(),
    /** Whether any trip exists at all (completed, or currently recording), regardless of the period filter. */
    val hasAnyTripEver: Boolean = false,
    /**
     * Bumped once per genuine historical reload (display filter change, a trip starting/completing,
     * the completed-trip list changing) — NEVER on a live GPS tick, which only ever grows the active
     * trip's own points inside [tracksByTrip]. GlobalMapScreen uses this as the "recompute the
     * SPEED/ALTITUDE segment cache right now" signal, since [tracksByTrip] itself gets a fresh
     * identity on both kinds of change and can't distinguish them on its own — a live-tick-only
     * change is throttled instead (see the throttle comment there).
     */
    val historicalDataVersion: Int = 0,
)

/** Everything the heavy [GlobalMapViewModel.historical] path keys on: a change to any of these reloads it. */
private data class HistoricalKey(val filter: TripDisplayFilter, val activeId: Long?, val smoothed: Boolean)

/**
 * The trip currently being recorded ([LiveTrack.NONE] when none) and its live [TripSummary] (null
 * outside RECORDING), computed together so the shared feed is collected exactly once.
 */
private data class LiveState(
    val track: LiveTrack = LiveTrack.NONE,
    val summary: TripSummary? = null,
)

/** Everything one uiState update needs, delivered atomically by the single combine in the init block. */
private data class Snapshot(
    val hist: HistoricalSnapshot,
    val live: LiveState,
    val waypoints: List<WaypointEntity>,
    val hasAnyTripEver: Boolean,
)

/**
 * Result of the heavy path: DB read + downsample + groupBy over completed (period-filtered) trips.
 * Never includes the active trip's own rows — those are merged back in-memory from [LiveTrack] in
 * [GlobalMapViewModel.applySnapshot], which is what keeps a live GPS fix from re-triggering this.
 */
private data class HistoricalSnapshot(
    /** Full-resolution (bar the pre-existing 200k safety cap): feeds TRACES/SPEED line rendering. */
    val tracksByTrip: Map<Long, List<TrackRenderer.TrackPoint>>,
    /**
     * Separately, more aggressively thinned to [HEATMAP_POINT_THRESHOLD]: feeds HALO + camera bounds
     * only. Kept trip-keyed (like [tracksByTrip]), not pre-flattened: [applySnapshot] needs to
     * re-exclude the *current* active trip by key — see its doc for why a flat list can't do that
     * safely.
     */
    val heatmapByTrip: Map<Long, List<TrackRenderer.TrackPoint>>,
    /**
     * [HudAggregationCalculator] aggregate over every completed trip's own fixes in this snapshot
     * (the same `relevant` list [heatmapByTrip]/[tracksByTrip] are built from, see [snapshotFrom]) —
     * computed once per genuine historical reload, never on a live GPS tick, since it walks every
     * point currently in scope. Null when there is nothing to aggregate (e.g. [TripDisplayFilter.ActiveOnly]
     * or an empty filter). [GlobalMapViewModel.applySnapshot] merges this with the active trip's own
     * live summary (cheap: [HudAggregationCalculator.merge] over at most two [TripSummary]s) to build
     * [GlobalMapViewModel.mapHudSummary].
     */
    val hudSummary: TripSummary?,
)

/** Drives the global map + heatmap toggle + trip display filter (must-have #8). Never touches the UI toolkit. */
class GlobalMapViewModel(
    private val tripDao: TripDao,
    private val waypointDao: WaypointDao,
    private val settings: SettingsRepository,
    private val recordingController: RecordingController,
    /** Read-side presentation of stored points (see [TrackPresenter]). Defaults to a presenter with no
     *  geoid so a unit test can build this ViewModel without the Android-backed grid; production
     *  wiring comes from [AppContainer.trackPresenter] via [factory]. */
    private val presenter: TrackPresenter = TrackPresenter(),
    /** The trip being recorded, presented. Production shares [AppContainer.liveTrack] with the other
     *  live screens; the default builds a private feed so a unit test needs no container. */
    liveTrack: Flow<LiveTrack> = LiveTrackFeed(tripDao, settings.smoothedTracksEnabled, presenter).observe(),
    /** Per-trip memo of the robust smoothing, so a reload re-smooths only the trips that changed. */
    private val smoothingCache: TripSmoothingCache = TripSmoothingCache(),
) : ViewModel() {
    private val displayFilter = MutableStateFlow<TripDisplayFilter>(TripDisplayFilter.Period(PeriodFilter.AllTime))
    private val _uiState = MutableStateFlow(GlobalMapUiState())
    val uiState: StateFlow<GlobalMapUiState> = _uiState.asStateFlow()

    // Backs GlobalMapUiState.historicalDataVersion (see its doc). [historical] only ever emits a
    // NEW HistoricalSnapshot instance on a genuine reload (mapLatest re-running loadHistorical); on
    // a live-only tick, combine() in the init block reuses the same cached instance it already has
    // for [historical], so reference identity alone is enough to tell the two apart here — read and
    // written only from applySnapshot, itself only ever invoked by the single collector below, so
    // there is no concurrent access to guard against.
    private var lastHistoricalSnapshot: HistoricalSnapshot? = null
    private var historicalDataVersion = 0

    /** Backs the "Choose trips..." dialog: every completed trip, for the user to pick from. */
    val completedTrips: StateFlow<List<TripEntity>> =
        tripDao.observeCompletedTrips().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** Which trip, if any, is recording. Changes only on trip start/stop — unlike [liveState] below,
     * never re-emits on a point insert — so it's safe to use as a trigger for the heavy [historical] path. */
    private val activeTripId: Flow<Long?> = tripDao.observeActiveTrip().map { it?.id }.distinctUntilChanged()

    /**
     * The trip being recorded and its live summary, from the shared [liveTrack] feed (already sampled
     * and incrementally presented, see [LiveTrackFeed]) — pulled only while the screen observes
     * [uiState] ([whileObserved]): this ViewModel outlives its screen in the bottom-nav back stack, and
     * an `init` collector would otherwise keep the live trip presented, and its summary recomputed on
     * every fix, with the display off for the whole recording. Hot (`stateIn`), so the init combine
     * and [liveSummary] share one collection. The summary reads [LiveTrack.recorded] — the recorded
     * geometry with sea-level altitudes, so the smoothing toggle never moves a figure.
     */
    private val liveState: StateFlow<LiveState> =
        combine(recordingController.state, liveTrack) { snap, track ->
            val summary =
                if (snap.status != RecordingStatus.RECORDING) {
                    null
                } else {
                    TripSummaryCalculator.compute(track.recorded, snap.distanceMeters, snap.elapsedMillis, snap.movingTimeMillis)
                }
            LiveState(track, summary)
        }.whileObserved(_uiState, LIVE_STOP_TIMEOUT_MS)
            .stateIn(viewModelScope, SharingStarted.Eagerly, LiveState())

    /**
     * Heavy: full DB read (all points matching the current display filter) + downsample + groupBy.
     * Recomputed only when the display filter, the completed-trip list, or which trip is actively
     * recording changes — never on a live GPS fix, which under the old single-flow pipeline forced a
     * full-table re-read + regroup on every insert (audit #2). [mapLatest] cancels a stale in-flight
     * read if the user changes the filter again before the previous one finished.
     *
     * Deliberately its own [TripDao.observeCompletedTrips] subscription rather than reusing
     * [completedTrips] (tried once, reverted): sharing that eager, viewModelScope-lifetime StateFlow
     * here let this flow's very first emission complete synchronously off the StateFlow's already-set
     * initial value, instead of waiting on the real (if fast) first Room query Flow.collect used to
     * do — under UnconfinedTestDispatcher that pulled `mapLatest`'s `withContext(Dispatchers.IO)` load
     * eagerly into ViewModel construction and left a coroutine racing `Dispatchers.resetMain()` in
     * later tests of the same suite (`Dispatchers.Main is used concurrently with setting it`). A
     * second, independent Room subscription costs one extra live query — negligible next to the
     * downsample/groupBy work this flow already does on every genuine change.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private val historical: Flow<HistoricalSnapshot> =
        combine(
            displayFilter,
            tripDao.observeCompletedTrips(),
            activeTripId,
            settings.smoothedTracksEnabled,
        ) { filter, _, activeId, smoothed -> HistoricalKey(filter, activeId, smoothed) }
            .mapLatest { key -> loadHistorical(key.filter, key.activeId, key.smoothed) }

    /** Waypoints matching the current display filter, reactive on the table itself — not gated behind [historical]'s heavy path. */
    private val waypoints: Flow<List<WaypointEntity>> =
        combine(displayFilter, waypointDao.observeAll(), activeTripId) { filter, all, activeId ->
            when (filter) {
                is TripDisplayFilter.Period -> {
                    val range = filter.period.range()
                    all.filter { range == null || it.ts in range }
                }
                // Only the trip currently recording is shown — mirrors loadHistorical's ActiveOnly case.
                TripDisplayFilter.ActiveOnly -> all.filter { it.tripId == activeId }
                is TripDisplayFilter.Selection -> all.filter { it.tripId in filter.tripIds }
            }
        }

    /** Own [TripDao.observeCompletedTrips] subscription, not [completedTrips] — see [historical]'s doc for why. */
    private val hasAnyTripEver: Flow<Boolean> =
        combine(tripDao.observeCompletedTrips(), activeTripId) { completed, activeId -> completed.isNotEmpty() || activeId != null }

    /** Mirrors [SettingsRepository.hudMetrics]: which stats [com.personaltrack.ui.common.StatsHud]
     *  shows while a trip is recording, same default as [com.personaltrack.ui.record.RecordViewModel.hudMetrics]. */
    val hudMetrics: StateFlow<List<HudMetric>> =
        settings.hudMetrics.stateIn(viewModelScope, SharingStarted.Eagerly, SettingsRepository.DEFAULT_HUD_METRICS)

    /** Mirrors [SettingsRepository.legendShowUnits]. True by default. */
    val legendShowUnits: StateFlow<Boolean> =
        settings.legendShowUnits.stateIn(viewModelScope, SharingStarted.Eagerly, true)

    /**
     * Live [TripSummary] backing [com.personaltrack.ui.common.StatsHud] on this screen while a trip
     * is recording — null otherwise. Built from [recordingController]'s live snapshot
     * (distance/elapsed/moving time aren't persisted on [TripEntity] until the trip completes) and the
     * shared live trip's recorded points — see [liveState], which computes both in one pass.
     */
    val liveSummary: StateFlow<TripSummary?> =
        liveState.map { it.summary }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val _mapHudSummary = MutableStateFlow<TripSummary?>(null)

    /**
     * [com.personaltrack.ui.common.StatsHud]'s numbers on GlobalMapScreen (unlike RecordScreen's own
     * HUD, which stays [liveSummary]-only): [HistoricalSnapshot.hudSummary] (every completed trip
     * currently in the display filter) merged with [liveSummary] (the active trip, always merged in
     * regardless of the filter — same convention [tracksByTrip]/[allPoints] already follow). Null
     * hides the HUD, same as an empty metric selection.
     */
    val mapHudSummary: StateFlow<TripSummary?> = _mapHudSummary.asStateFlow()

    init {
        // Pure in-memory merge on every emission from any side — no DB access happens here, which
        // is what makes it safe to run on every (rate-limited) active-trip update. hasAnyTripEver
        // rides in this same combine (not its own collector) so points and the empty-state flag land
        // in ONE uiState update: two independent collectors racing left a window where allPoints was
        // already populated while hasAnyTripEver still read false.
        viewModelScope.launch {
            combine(historical, liveState, waypoints, hasAnyTripEver) { hist, live, wps, hasAny ->
                Snapshot(hist, live, wps, hasAny)
            }.collect { applySnapshot(it) }
        }
        viewModelScope.launch {
            settings.heatmapMode.collect { mode -> _uiState.update { it.copy(heatmapMode = mode) } }
        }
        viewModelScope.launch {
            settings.showWaypoints.collect { show -> _uiState.update { it.copy(showWaypoints = show) } }
        }
        viewModelScope.launch {
            settings.map3dEnabled.collect { enabled -> _uiState.update { it.copy(map3dEnabled = enabled) } }
        }
        viewModelScope.launch {
            settings.mapMode.collect { mode -> _uiState.update { it.copy(mapMode = mode) } }
        }
    }

    fun setDisplayFilter(filter: TripDisplayFilter) {
        displayFilter.value = filter
        // Applied immediately, ahead of the (possibly slower, and now decoupled) historical reload:
        // the filter button must reflect the new selection the instant it's made, not once the DB
        // read completes.
        _uiState.update { it.copy(displayFilter = filter) }
    }

    fun resetDisplayFilter() = setDisplayFilter(TripDisplayFilter.Period(PeriodFilter.AllTime))

    fun toggleWaypoints() {
        val next = !_uiState.value.showWaypoints
        viewModelScope.launch { settings.setShowWaypoints(next) }
    }

    /** Cycles the heatmap mode (see [HeatmapMode] / [nextHeatmapMode]): TRACES -> HALO -> SPEED -> ALTITUDE -> TRACES. */
    fun toggleHeatmapMode() {
        val next = nextHeatmapMode(_uiState.value.heatmapMode)
        viewModelScope.launch { settings.setHeatmapMode(next) }
    }

    fun toggleMap3d() {
        val next = !_uiState.value.map3dEnabled
        viewModelScope.launch { settings.setMap3dEnabled(next) }
    }

    /** Cycles the base-map mode (see [MapMode] / [nextMapMode]): STANDARD -> TERRAIN -> SATELLITE -> MINIMAL -> STANDARD. */
    fun cycleMapMode() {
        val next = nextMapMode(_uiState.value.mapMode)
        viewModelScope.launch { settings.setMapMode(next) }
    }

    /**
     * Fallback for the "center on me" action when a fresh GPS fix isn't available: the most
     * recent point ever recorded, regardless of the active period filter. Null when the device
     * has no track point at all yet.
     */
    suspend fun lastKnownTrackPoint(): TrackRenderer.TrackPoint? =
        withContext(Dispatchers.IO) {
            // A single indexed `ORDER BY ts DESC LIMIT 1` query instead of reading every point in
            // the database ([TripDao.getAllPoints]) just to fold it down to a max in memory.
            tripDao.getLastPoint()?.let { TrackRenderer.TrackPoint(it.lat, it.lon, it.segment) }
        }

    private suspend fun loadHistorical(
        filter: TripDisplayFilter,
        activeId: Long?,
        smoothed: Boolean,
    ): HistoricalSnapshot =
        withContext(Dispatchers.IO) {
            when (filter) {
                is TripDisplayFilter.Period -> {
                    val range = filter.period.range()
                    val raw = if (range == null) tripDao.getAllPoints() else tripDao.getPointsBetween(range.first, range.last)
                    snapshotFrom(raw, activeId, smoothed)
                }
                // The recording itself still shows (via the always-on liveState pipeline merged in
                // by applySnapshot) — this only empties the *historical* side, i.e. everything else.
                TripDisplayFilter.ActiveOnly -> HistoricalSnapshot(emptyMap(), emptyMap(), hudSummary = null)
                is TripDisplayFilter.Selection -> snapshotFrom(tripDao.getPointsForTrips(filter.tripIds), activeId, smoothed)
            }
        }

    /**
     * Shared downsample + groupBy tail for both [TripDisplayFilter.Period] and
     * [TripDisplayFilter.Selection]: the active trip's own rows are excluded here (they're merged
     * back in from the live [liveState] flow instead, see [applySnapshot]), so growth during
     * recording is immediate rather than waiting for the next display-filter/completed-trips/
     * active-id change.
     */
    private fun snapshotFrom(
        raw: List<TrackPointEntity>,
        activeId: Long?,
        smoothed: Boolean,
    ): HistoricalSnapshot {
        // Presented before both downsamples, so the lines drawn and the altitude colour scale describe
        // the same track: sea-level altitudes first, then smoothing per trip when the toggle is on
        // (this list is every trip in the filter, concatenated). The HUD's distance and moving time are
        // the smoothed totals whatever the toggle says (the recording's own definition), read off the
        // same per-trip smoothing the lines use: one pass per trip, not two.
        val relevant = raw.filter { it.tripId != activeId }
        val recorded = presenter.mslCorrected(relevant)
        val smoothing = smoothingCache.tripwise(recorded)
        val drawn = if (smoothed) smoothing.smoothedPoints() else TrackPresenter.straight(recorded)
        val tracksByTrip = TrackDownsampler.downsample(drawn).groupBy({ it.tripId }, { it.toTrackPoint() })
        // A separate, more aggressive downsample for the HALO/camera-bounds-only view — see
        // HEATMAP_POINT_THRESHOLD's doc. TrackDownsampler always keeps each segment's first and
        // last fix, so the camera-bounds fit is unaffected by this thinning in practice.
        //
        // Deliberately NOT derived from `tracksByTrip` above (which would save a second full pass
        // over `relevant`): SegmentThinning's per-run "every Nth index, plus that run's first/last"
        // stride isn't composable — thinning an already-thinned run resets the local index base and
        // re-anchors first/last on the intermediate result, so a 200k-threshold pass followed by a
        // 25k-threshold pass over ITS output does not, in general, select the same points a single
        // direct 25k-threshold pass over `relevant` would. The two thresholds also differ (200_000
        // vs HEATMAP_POINT_THRESHOLD), so the two calls aren't even asking for the same density.
        // Only stays a no-op-equivalent shortcut when `relevant.size <= DOWNSAMPLE_THRESHOLD` (then
        // `tracksByTrip`'s pass is itself a no-op) — not worth a special-cased fast path for.
        val heatmapByTrip =
            TrackDownsampler
                .downsample(drawn, threshold = HEATMAP_POINT_THRESHOLD)
                .groupBy({ it.tripId }, { it.toTrackPoint() })
        return HistoricalSnapshot(
            tracksByTrip,
            heatmapByTrip,
            hudSummary =
                HudAggregationCalculator.aggregate(recorded) {
                    smoothing.totals(it.first().tripId)
                },
        )
    }

    /**
     * Merges the heavy [HistoricalSnapshot] with the light, live [LiveTrack] — no DB access, safe to
     * run often.
     *
     * [historical] and [liveState] update independently ([historical] reacts to [activeTripId]
     * immediately via `mapLatest`; the live trip lags it by up to the feed's sampling interval),
     * so right around a trip's RECORDING -> COMPLETED transition they can transiently disagree on
     * which trip is "the" active one: [historical] may have already stopped excluding a just-completed
     * trip's points (it's COMPLETED now) while [active] is still delivering a buffered pre-transition
     * value for that same trip. For the Map-keyed [tracksByTrip], that's harmless — `+ (id to points)`
     * *overwrites* the entry, it can't double it. A flat point list has no such protection, which is
     * exactly why [HistoricalSnapshot.heatmapByTrip] stays keyed too: excluding [LiveTrack.tripId] by
     * key here, unconditionally, is what actually guarantees [allPoints] never double-counts a trip —
     * regardless of whether [loadHistorical]'s own (load-time) exclusion agrees with this [active].
     */
    private fun applySnapshot(snapshot: Snapshot) {
        val (hist, live, waypoints, hasAnyTripEver) = snapshot
        val active = live.track
        if (hist !== lastHistoricalSnapshot) {
            lastHistoricalSnapshot = hist
            historicalDataVersion++
        }
        // Cheap (at most two TripSummary's worth of arithmetic): the heavy per-point aggregate itself
        // lives in hist.hudSummary, recomputed only on a genuine historical reload — see its own doc.
        _mapHudSummary.value = HudAggregationCalculator.merge(listOfNotNull(hist.hudSummary, live.summary))
        val activePoints = active.drawn.map { it.toTrackPoint() }
        val historicalTracks = if (active.tripId != null) hist.tracksByTrip - active.tripId else hist.tracksByTrip
        val historicalHeatmap = if (active.tripId != null) hist.heatmapByTrip - active.tripId else hist.heatmapByTrip
        // The active trip is never period-filtered — it's "now" by definition — and is merged in
        // unconditionally so it shows in every mode (TRACES/HALO/SPEED).
        val tracksByTrip =
            if (active.tripId != null && activePoints.isNotEmpty()) historicalTracks + (active.tripId to activePoints) else historicalTracks
        _uiState.update {
            it.copy(
                // Never set back to true once the first snapshot lands: uiState starts isLoading = true
                // by default, and this is the only place isLoading changes — a live-recording refresh
                // no longer re-enters a heavy reload per fix, so there's nothing left to flash off/on.
                // displayFilter itself is NOT touched here: setDisplayFilter() already applies it eagerly
                // (see its doc) — mirroring it back from a possibly-lagging hist would risk flickering
                // the selected filter button back to a stale value if a light active-trip/waypoints
                // update landed mid-reload.
                isLoading = false,
                tracksByTrip = tracksByTrip,
                allPoints = historicalHeatmap.values.flatten() + activePoints,
                waypoints = waypoints,
                hasAnyTripEver = hasAnyTripEver,
                historicalDataVersion = historicalDataVersion,
            )
        }
    }

    companion object {
        fun factory(container: AppContainer): ViewModelProvider.Factory =
            viewModelFactory {
                initializer {
                    GlobalMapViewModel(
                        container.tripDao,
                        container.waypointDao,
                        container.settings,
                        container.recordingController,
                        container.trackPresenter,
                        container.liveTrack,
                    )
                }
            }
    }
}
