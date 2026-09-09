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
import com.personaltrack.map.TrackRenderer
import com.personaltrack.map.toTrackPoint
import com.personaltrack.recording.RecordingController
import com.personaltrack.recording.RecordingStatus
import com.personaltrack.stats.HudAggregationCalculator
import com.personaltrack.stats.PresentedTrack
import com.personaltrack.stats.TrackPresenter
import com.personaltrack.stats.TripSummary
import com.personaltrack.stats.TripSummaryCalculator
import com.personaltrack.ui.common.nextHeatmapMode
import com.personaltrack.ui.common.nextMapMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Beyond this many points, the DB read + downsample + groupBy pipeline is heavy: see [GlobalMapViewModel.historical]. */
private const val SAMPLE_INTERVAL_MS = 1_000L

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
 * The trip currently being recorded, if any, paired with its points — always "now", never
 * period-filtered. Carries both sides: [raw] backs the numbers the recording owns (distance, moving
 * time, top speed), [presented] the drawn track and its altitude figures. Until the presentation
 * pass runs, [presented] simply mirrors [raw].
 */
private data class ActiveTrip(
    val tripId: Long?,
    val raw: List<TrackPointEntity> = emptyList(),
    val presented: PresentedTrack = PresentedTrack.raw(raw),
)

/** Everything one uiState update needs, delivered atomically by the single combine in the init block. */
private data class Snapshot(
    val hist: HistoricalSnapshot,
    val active: ActiveTrip,
    val waypoints: List<WaypointEntity>,
    val hasAnyTripEver: Boolean,
    val liveSummary: TripSummary?,
)

/**
 * Result of the heavy path: DB read + downsample + groupBy over completed (period-filtered) trips.
 * Never includes the active trip's own rows — those are merged back in-memory from [ActiveTrip] in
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
    /** Read-side presentation of stored points (see [TrackPresenter]). Defaults to a presenter with
     *  neither geoid nor DEM so a unit test can build this ViewModel without the Android-backed
     *  elevation sources; production wiring comes from [AppContainer.trackPresenter] via [factory]. */
    private val presenter: TrackPresenter = TrackPresenter(),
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

    /** Which trip, if any, is recording. Changes only on trip start/stop — unlike [activeTrip] below,
     * never re-emits on a point insert — so it's safe to use as a trigger for the heavy [historical] path. */
    private val activeTripId: Flow<Long?> = tripDao.observeActiveTrip().map { it?.id }.distinctUntilChanged()

    /**
     * The trip currently being recorded (if any) and its points, growing live via [TripDao.observePoints].
     * Rate-limited via [sample]: a live GPS fix only needs to update this in-memory merge (see
     * [applySnapshot]), never the heavy DB read below, but re-merging on every single fix (every 1-7s,
     * or 1s in ultra mode) is still unnecessary churn. The very first emission (recording starting/
     * stopping, or the initial value) can lag by up to [SAMPLE_INTERVAL_MS] — acceptable for a live
     * overlay that isn't the primary loading signal (see the default-isLoading note on [uiState]).
     */
    @OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
    private val activeTrip: Flow<ActiveTrip> =
        combine(
            activeTripId.flatMapLatest { id ->
                if (id == null) {
                    flowOf(ActiveTrip(null))
                } else {
                    tripDao.observePoints(id).map { points -> ActiveTrip(id, points) }
                }
            },
            settings.smoothedTracksEnabled,
        ) { active, smoothed -> active to smoothed }
            .sample(SAMPLE_INTERVAL_MS)
            // Presented after the sampling, so a burst of fixes costs one pass and not one per fix,
            // and inside a withContext rather than behind a flowOn: flowOn would move sample()'s own
            // ticker off Dispatchers.Main, which this class's throttling contract (and the test that
            // drives it on a virtual clock) is written against. The active trip is presented like any
            // other so RecordScreen, this screen and the trip detail never disagree about the track
            // that is being recorded right now.
            .map { (active, smoothed) ->
                active.copy(presented = withContext(Dispatchers.Default) { presenter.present(active.raw, smoothed) })
            }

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
     * (distance/elapsed/moving time aren't persisted on [TripEntity] until the trip completes) and
     * [activeTrip]'s own already-sampled points — the same source [tracksByTrip]'s live entry comes
     * from, so this costs nothing beyond what the map overlay already computes.
     */
    val liveSummary: StateFlow<TripSummary?> =
        combine(recordingController.state, activeTrip) { snap, active ->
            if (snap.status != RecordingStatus.RECORDING) {
                null
            } else {
                TripSummaryCalculator.compute(
                    active.raw,
                    active.presented,
                    snap.distanceMeters,
                    snap.elapsedMillis,
                    snap.movingTimeMillis,
                )
            }
        }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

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
            combine(historical, activeTrip, waypoints, hasAnyTripEver, liveSummary) { hist, active, wps, hasAny, live ->
                Snapshot(hist, active, wps, hasAny, live)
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
                // The recording itself still shows (via the always-on activeTrip pipeline merged in
                // by applySnapshot) — this only empties the *historical* side, i.e. everything else.
                TripDisplayFilter.ActiveOnly -> HistoricalSnapshot(emptyMap(), emptyMap(), hudSummary = null)
                is TripDisplayFilter.Selection -> snapshotFrom(tripDao.getPointsForTrips(filter.tripIds), activeId, smoothed)
            }
        }

    /**
     * Shared downsample + groupBy tail for both [TripDisplayFilter.Period] and
     * [TripDisplayFilter.Selection]: the active trip's own rows are excluded here (they're merged
     * back in from the live activeTrip flow instead, see [applySnapshot]), so growth during
     * recording is immediate rather than waiting for the next display-filter/completed-trips/
     * active-id change.
     */
    private fun snapshotFrom(
        raw: List<TrackPointEntity>,
        activeId: Long?,
        smoothed: Boolean,
    ): HistoricalSnapshot {
        // Presented before both downsamples, so the lines drawn and the altitude colour scale describe
        // the same track. Per trip ([TrackPresenter.presentByTrip]): this list is every trip in the
        // filter, concatenated. The raw fixes are kept alongside — the HUD's distance and moving time
        // are the recording's own numbers and must not move with the smoothing toggle.
        val relevant = raw.filter { it.tripId != activeId }
        val presented = presenter.presentByTrip(relevant, smoothed)
        val tracksByTrip = TrackDownsampler.downsample(presented.points).groupBy({ it.tripId }, { it.toTrackPoint() })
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
                .downsample(presented.points, threshold = HEATMAP_POINT_THRESHOLD)
                .groupBy({ it.tripId }, { it.toTrackPoint() })
        return HistoricalSnapshot(tracksByTrip, heatmapByTrip, hudSummary = HudAggregationCalculator.aggregate(relevant, presented))
    }

    /**
     * Merges the heavy [HistoricalSnapshot] with the light, live [ActiveTrip] — no DB access, safe to
     * run often.
     *
     * [historical] and [activeTrip] update independently ([historical] reacts to [activeTripId]
     * immediately via `mapLatest`; [activeTrip] lags it by up to [SAMPLE_INTERVAL_MS] via `sample`),
     * so right around a trip's RECORDING -> COMPLETED transition they can transiently disagree on
     * which trip is "the" active one: [historical] may have already stopped excluding a just-completed
     * trip's points (it's COMPLETED now) while [active] is still delivering a buffered pre-transition
     * value for that same trip. For the Map-keyed [tracksByTrip], that's harmless — `+ (id to points)`
     * *overwrites* the entry, it can't double it. A flat point list has no such protection, which is
     * exactly why [HistoricalSnapshot.heatmapByTrip] stays keyed too: excluding [ActiveTrip.tripId] by
     * key here, unconditionally, is what actually guarantees [allPoints] never double-counts a trip —
     * regardless of whether [loadHistorical]'s own (load-time) exclusion agrees with this [active].
     */
    private fun applySnapshot(snapshot: Snapshot) {
        val (hist, active, waypoints, hasAnyTripEver, liveSummary) = snapshot
        if (hist !== lastHistoricalSnapshot) {
            lastHistoricalSnapshot = hist
            historicalDataVersion++
        }
        // Cheap (at most two TripSummary's worth of arithmetic): the heavy per-point aggregate itself
        // lives in hist.hudSummary, recomputed only on a genuine historical reload — see its own doc.
        _mapHudSummary.value = HudAggregationCalculator.merge(listOfNotNull(hist.hudSummary, liveSummary))
        val activePoints = active.presented.points.map { it.toTrackPoint() }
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
                    )
                }
            }
    }
}
