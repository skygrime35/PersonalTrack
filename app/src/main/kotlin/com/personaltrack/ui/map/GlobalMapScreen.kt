package com.personaltrack.ui.map

import android.Manifest
import android.content.pm.PackageManager
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Timeline
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DateRangePicker
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDateRangePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.google.android.gms.location.LocationServices
import com.personaltrack.R
import com.personaltrack.data.AppContainer
import com.personaltrack.data.db.TripEntity
import com.personaltrack.data.settings.HeatmapMode
import com.personaltrack.data.settings.MapMode
import com.personaltrack.data.settings.SettingsRepository
import com.personaltrack.data.trips.TripNaming
import com.personaltrack.map.AltitudeColorScale
import com.personaltrack.map.AltitudeTrackCalculator
import com.personaltrack.map.AltitudeTrackRenderer
import com.personaltrack.map.CurrentPositionLayer
import com.personaltrack.map.GradientTrackRenderer
import com.personaltrack.map.HillshadeRenderer
import com.personaltrack.map.SpeedColorScale
import com.personaltrack.map.SpeedTrackCalculator
import com.personaltrack.map.SpeedTrackRenderer
import com.personaltrack.map.TrackMap
import com.personaltrack.map.TrackRenderer
import com.personaltrack.recording.RecordingStatus
import com.personaltrack.ui.common.AltitudeLegend
import com.personaltrack.ui.common.FeedbackHintHost
import com.personaltrack.ui.common.MAP_CONTROL_HEIGHT
import com.personaltrack.ui.common.MapActionsMenu
import com.personaltrack.ui.common.MapMenuItem
import com.personaltrack.ui.common.SpeedLegend
import com.personaltrack.ui.common.StatsHud
import com.personaltrack.ui.common.WaypointDetailSheet
import com.personaltrack.ui.common.WaypointSelectionSaver
import com.personaltrack.ui.common.heatmapModeHintRes
import com.personaltrack.ui.common.heatmapModeLabelRes
import com.personaltrack.ui.common.mapModeHintRes
import com.personaltrack.ui.common.mapModeLabelRes
import com.personaltrack.ui.common.nextHeatmapMode
import com.personaltrack.ui.common.nextMapMode
import com.personaltrack.ui.common.rememberFeedbackHintState
import com.personaltrack.ui.common.rememberTrackMapState
import com.personaltrack.ui.common.rememberWaypointTapEffect
import com.personaltrack.ui.theme.LocalAppDarkTheme
import com.personaltrack.ui.theme.LocationPuckDark
import com.personaltrack.ui.theme.LocationPuckLight
import com.personaltrack.ui.theme.SlateSurfaceDark
import com.personaltrack.ui.theme.SlateSurfaceLight
import com.personaltrack.ui.theme.toMapLibreHex
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.Style

/** Fallback camera when nothing is displayed yet: roughly the center of continental Europe. */
private val EUROPE_FALLBACK = LatLng(50.0, 10.0)
private const val EUROPE_FALLBACK_ZOOM = 3.5

/** Zoom applied when centering the camera on the user's own position. */
private const val CENTER_ON_ME_ZOOM = 15.0

/**
 * Minimum interval between SPEED/ALTITUDE segment-cache recomputes that are triggered by a live GPS
 * tick alone (the active trip growing) rather than by a genuine historical change — see the
 * LIVE-TICK THROTTLE comment further down. Mirrors [com.personaltrack.map.LiveGradientGate]'s
 * default, applied here to the merged multi-trip history instead of a single live trip.
 */
private const val LIVE_GRADIENT_RECOMPUTE_MIN_INTERVAL_MS = 5_000L

/**
 * Generic per-mode cache for a heavy `tracksByTrip -> (segments, bounds)` computation — backs both
 * SPEED ([SpeedTrackCalculator]/[SpeedColorScale]) and ALTITUDE ([AltitudeTrackCalculator]/
 * [AltitudeColorScale]) in [GlobalMapScreen], which used to each keep an almost-identical copy of
 * this whole cache.
 *
 * REGRESSION this fixes (found while investigating "SPEED is bugged / very slow to load"): a plain
 * `remember(tracksByTrip, heatmapMode)` keeps only ONE remembered slot, for the single
 * most-recently-seen key combination. The Display FAB cycles TRACES -> HALO -> SPEED -> TRACES ->
 * ... on repeated taps, so every tap changes the `heatmapMode` key; by the time SPEED comes back
 * around, the slot last held (tracksByTrip, HALO) has already evicted the (tracksByTrip, SPEED)
 * result computed just one tap earlier, even though `tracksByTrip` itself never changed — so *every*
 * re-entry into SPEED/ALTITUDE re-paid the full O(n) walk over every point of every trip (up to
 * ~200k), synchronously, blocking the UI/composition thread for a multi-frame (potentially
 * multi-second) freeze on *every single tap*.
 *
 * Two fixes, combined: (1) cache the computation by [tracksByTrip]'s identity alone, independent of
 * [active] mode, in state that survives across mode changes — entering the mode costs nothing extra
 * beyond the FIRST time for a given [tracksByTrip]; cycling through the other modes and back is then
 * free, matching the FAB's actual usage pattern. (2) run the heavy [compute] itself off the main
 * thread ([Dispatchers.Default]) inside a [LaunchedEffect] instead of synchronously in the
 * composable body, so entering the mode never blocks a frame even on the very first computation —
 * there is a brief window where the cache still shows the previous mode's leftover value until the
 * async compute lands, which the previous synchronous version didn't have, traded here for never
 * freezing the UI thread.
 *
 * LIVE-TICK THROTTLE (same underlying walk): [tracksByTrip] also gets a brand new identity on every
 * ~1s live GPS tick while recording ([GlobalMapViewModel.applySnapshot] merges the active trip's
 * growing points into a fresh map every time), so the cache-by-identity fix above would still re-pay
 * the SAME full O(n) walk over the WHOLE history once per second while a recording is in progress —
 * exactly the pattern [com.personaltrack.map.LiveGradientGate] throttles for the single-trip Record
 * screen. Telling "the history actually changed" (filter/trip added/removed — must recompute
 * immediately) apart from "only the active trip grew" (must throttle) needs a signal the merged
 * [tracksByTrip] map can't provide by itself, since both cases change its identity the same way —
 * [historicalDataVersion] is that signal, bumped by the ViewModel only on a genuine historical
 * reload. A live-tick-only identity change instead waits for [LIVE_GRADIENT_RECOMPUTE_MIN_INTERVAL_MS]
 * since the last recompute before paying the walk again, using whatever [tracksByTrip] has grown to
 * by then.
 */
@Composable
private fun <S, B> rememberSegmentCache(
    active: Boolean,
    tracksByTrip: Map<Long, List<TrackRenderer.TrackPoint>>,
    historicalDataVersion: Int,
    emptyBounds: B,
    compute: (Map<Long, List<TrackRenderer.TrackPoint>>) -> Pair<List<S>, B>,
): Pair<List<S>, B> {
    var cacheSourceTracks by remember { mutableStateOf<Map<Long, List<TrackRenderer.TrackPoint>>?>(null) }
    var cacheHistoricalVersion by remember { mutableStateOf<Int?>(null) }
    var cacheRecomputedAtMs by remember { mutableStateOf(0L) }
    var cacheSegments by remember { mutableStateOf<List<S>>(emptyList()) }
    var cacheBounds by remember { mutableStateOf(emptyBounds) }

    // A cheap `!==` identity check (mirrors the original synchronous version's own check) bumps this
    // counter, which is what LaunchedEffect actually keys on below — NOT `tracksByTrip` itself.
    // Keying directly on the map would make Compose's key-changed check call `Map.equals()` on every
    // recomposition just to decide whether to relaunch the effect: an O(n) structural walk over up
    // to ~200k points, on EVERY recomposition (not just a mode entry) — exactly the cost this whole
    // cache exists to avoid paying outside the throttle window.
    var recomputeTrigger by remember { mutableStateOf(0) }
    if (active && cacheSourceTracks !== tracksByTrip) {
        recomputeTrigger++
    }

    LaunchedEffect(active, recomputeTrigger) {
        if (!active || cacheSourceTracks === tracksByTrip) return@LaunchedEffect
        val historicalChanged = cacheHistoricalVersion != historicalDataVersion
        val liveTickThrottled =
            cacheSourceTracks != null && !historicalChanged &&
                System.currentTimeMillis() - cacheRecomputedAtMs < LIVE_GRADIENT_RECOMPUTE_MIN_INTERVAL_MS
        if (liveTickThrottled) return@LaunchedEffect
        val (freshSegments, freshBounds) = withContext(Dispatchers.Default) { compute(tracksByTrip) }
        cacheSegments = freshSegments
        cacheBounds = freshBounds
        cacheSourceTracks = tracksByTrip
        cacheHistoricalVersion = historicalDataVersion
        cacheRecomputedAtMs = System.currentTimeMillis()
    }

    return if (active) cacheSegments to cacheBounds else emptyList<S>() to emptyBounds
}

/**
 * Global map screen (must-have #8): every recorded trace, switchable between overlaid TRACES and
 * a density HALO, with a period filter chip row applying to both modes.
 */
@Composable
fun GlobalMapScreen(
    container: AppContainer,
    onOpenStats: (Long) -> Unit,
) {
    val viewModel: GlobalMapViewModel = viewModel(factory = GlobalMapViewModel.factory(container))
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val tracesAboveRoads by container.settings.tracesAboveRoads.collectAsStateWithLifecycle(initialValue = true)
    val recordingSnapshot by container.recordingController.state.collectAsStateWithLifecycle()
    val completedTrips by viewModel.completedTrips.collectAsStateWithLifecycle()
    val hudMetrics by viewModel.hudMetrics.collectAsStateWithLifecycle(initialValue = SettingsRepository.DEFAULT_HUD_METRICS)
    val legendShowUnits by viewModel.legendShowUnits.collectAsStateWithLifecycle(initialValue = true)
    val mapHudSummary by viewModel.mapHudSummary.collectAsStateWithLifecycle()

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val fusedClient = remember { LocationServices.getFusedLocationProviderClient(context) }
    val snackbarHostState = remember { SnackbarHostState() }
    val feedbackHints = rememberFeedbackHintState(container.settings)
    val darkTheme = LocalAppDarkTheme.current
    val currentPositionColor = if (darkTheme) LocationPuckDark.toMapLibreHex() else LocationPuckLight.toMapLibreHex()
    val currentPositionStrokeColor = if (darkTheme) SlateSurfaceDark.toMapLibreHex() else SlateSurfaceLight.toMapLibreHex()

    val trackMapState = rememberTrackMapState()
    // `by`, not `=`: see TrackMapState's doc — every effect below reads these through the State
    // object at the moment it runs, so its `?: return@...` guard sees the live value rather than a
    // Style frozen at composition time and superseded since.
    val map by trackMapState.mapState
    val style by trackMapState.styleState
    var showCustomRangePicker by remember { mutableStateOf(false) }
    var showFilterDialog by remember { mutableStateOf(false) }
    var showChooseTripsDialog by remember { mutableStateOf(false) }
    var selectedWaypointIds by rememberSaveable(stateSaver = WaypointSelectionSaver) { mutableStateOf<List<Long>?>(null) }
    val tapTolerancePx = with(LocalDensity.current) { WaypointTap.TAP_TOLERANCE_DP.dp.toPx() }
    val currentShowWaypoints = rememberUpdatedState(uiState.showWaypoints)

    // `map` is a State-delegate read (see its declaration), so this keeps working correctly even
    // when called from inside a `remember`-memoized click handler built before the map finished
    // loading — see the MapActionsMenu items below.
    fun centerOn(
        lat: Double,
        lon: Double,
    ) {
        map?.easeCamera(CameraUpdateFactory.newLatLngZoom(LatLng(lat, lon), CENTER_ON_ME_ZOOM))
    }

    suspend fun centerOnLastKnownPointOrWarn() {
        val last = viewModel.lastKnownTrackPoint()
        if (last != null) {
            centerOn(last.lat, last.lon)
        } else {
            snackbarHostState.showSnackbar(context.getString(R.string.global_map_no_known_position))
        }
    }

    fun centerOnMe() {
        // While recording, the live anchored fix from RecordingController is more current than a
        // fresh one-shot fused-location call would be, and avoids a redundant lookup.
        val liveLat = recordingSnapshot.lastLat
        val liveLon = recordingSnapshot.lastLon
        if (recordingSnapshot.status == RecordingStatus.RECORDING && liveLat != null && liveLon != null) {
            centerOn(liveLat, liveLon)
            return
        }
        val hasFineLocation =
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED
        if (!hasFineLocation) {
            scope.launch { snackbarHostState.showSnackbar(context.getString(R.string.global_map_location_permission_denied)) }
            return
        }
        fusedClient.lastLocation
            .addOnSuccessListener { location ->
                if (location != null) {
                    centerOn(location.latitude, location.longitude)
                } else {
                    scope.launch { centerOnLastKnownPointOrWarn() }
                }
            }
            .addOnFailureListener {
                scope.launch { centerOnLastKnownPointOrWarn() }
            }
    }

    Box(Modifier.fillMaxSize()) {
        TrackMap(
            modifier = Modifier.fillMaxSize(),
            mapMode = uiState.mapMode,
            // See TrackMap's onStyleLoading doc: a mode switch invalidates the old Style the instant
            // the reload starts, well before a new one is ready — every effect below already guards
            // on `style == null`, so dropping the stale reference here is what keeps them from
            // racing to mutate a style MapLibre has already superseded.
            onStyleLoading = trackMapState.onStyleLoading,
            onMapReady = trackMapState.onMapReady,
        )

        // Hillshade is on whenever 3D is enabled, or the base map mode is TERRAIN (relief at a flat
        // camera — see MapMode's doc): both drive the exact same DEM layer, so they're ORed here.
        val hillshadeActive = uiState.map3dEnabled || uiState.mapMode == MapMode.TERRAIN

        // Hillshade relief: added/removed before the track layers below so tracks always render on
        // top of it, regardless of which order these effects happen to run in on a given frame.
        LaunchedEffect(style, uiState.map3dEnabled, uiState.mapMode, darkTheme) {
            val currentStyle = style ?: return@LaunchedEffect
            if (hillshadeActive) {
                HillshadeRenderer.ensure(currentStyle, darkTheme)
            } else {
                HillshadeRenderer.remove(currentStyle)
            }
        }

        // Tracks the inputs that force a full clear + re-add (switching mode, or the anchor setting
        // flipping — both change which layer/kind is on the style, which a plain setGeoJson can't
        // express). A pure data change (the active trip growing, the period filter narrowing/widening,
        // a trip completing) instead goes through TrackRenderer.updateAllTracksOverlay/updateHeatmapHalo,
        // which reuse the existing source via setGeoJson — this is what keeps the live trip's growth
        // cheap instead of a full source rebuild on every GPS fix.
        var lastRenderMode by remember { mutableStateOf<HeatmapMode?>(null) }
        var lastRenderAboveRoads by remember { mutableStateOf<Boolean?>(null) }
        var lastSpeedRampMaxMps by remember { mutableStateOf<Double?>(null) }
        var lastAltitudeRampBounds by remember { mutableStateOf<AltitudeColorScale.Bounds?>(null) }
        // Forces a clear + re-add whenever hillshade presence flips (3D toggle, or entering/leaving
        // TERRAIN mode): the hillshade layer above adds/removes itself on the same style, and the
        // track layers must be re-added afterwards to stay on top of it.
        var lastRenderHillshadeActive by remember { mutableStateOf<Boolean?>(null) }
        // Companion to the LIVE-TICK THROTTLE below: the render effect re-fires on every ~1s live
        // tick (tracksByTrip's identity changes), but the throttled caches only produce a fresh
        // segment list every LIVE_GRADIENT_RECOMPUTE_MIN_INTERVAL_MS — in between, the SPEED/ALTITUDE
        // branches would re-upload the exact same features via setGeoJson, which is the dominant cost
        // (LiveGradientGate's doc). Guarded by the segment list's identity AND the Style instance
        // (a reloaded style has lost its sources and must be re-fed even with identical segments);
        // any pass through TrackRenderer.clear voids the guard so the rebuild always re-uploads.
        var lastUploadedSpeedSegments by remember { mutableStateOf<List<SpeedTrackCalculator.SpeedSegment>?>(null) }
        var lastUploadedAltitudeSegments by remember { mutableStateOf<List<AltitudeTrackCalculator.AltitudeSegment>?>(null) }
        var lastUploadedGradientStyle by remember { mutableStateOf<Style?>(null) }

        // Pure math (no MapLibre types): SPEED/ALTITUDE modes' per-pair segments and the legend/ramp
        // bounds derived from them (single source of truth shared with SpeedTrackRenderer/
        // AltitudeTrackRenderer's color expressions), always computed together so the map's ramp and
        // the legend can never disagree for even one frame. See [rememberSegmentCache]'s own doc for
        // the REGRESSION this cache-by-tracksByTrip-identity + LIVE-TICK THROTTLE scheme fixes (was
        // "SPEED is bugged / very slow to load" — a synchronous O(n) walk on every mode re-entry) —
        // both modes used to duplicate this whole cache near-identically; this is the single copy.
        val (speedSegments, speedBounds) =
            rememberSegmentCache<SpeedTrackCalculator.SpeedSegment, SpeedColorScale.Bounds>(
                active = uiState.heatmapMode == HeatmapMode.SPEED,
                tracksByTrip = uiState.tracksByTrip,
                historicalDataVersion = uiState.historicalDataVersion,
                emptyBounds = SpeedColorScale.bounds(emptyList()),
            ) { tracks ->
                val segments = SpeedTrackCalculator.speedSegments(tracks)
                segments to SpeedColorScale.bounds(segments.map { it.speedMps })
            }

        // Null (not a zero-span Bounds, unlike SPEED): distinguishes "ALTITUDE mode but no point
        // carries an altitude" from "a real, if narrow, altitude spread" — see the "No altitude
        // data" placard below, which reads this same value.
        val (altitudeSegments, altitudeBounds) =
            rememberSegmentCache<AltitudeTrackCalculator.AltitudeSegment, AltitudeColorScale.Bounds?>(
                active = uiState.heatmapMode == HeatmapMode.ALTITUDE,
                tracksByTrip = uiState.tracksByTrip,
                historicalDataVersion = uiState.historicalDataVersion,
                emptyBounds = null,
            ) { tracks ->
                val segments = AltitudeTrackCalculator.altitudeSegments(tracks)
                segments to AltitudeColorScale.bounds(segments.map { it.altitudeM })
            }

        // Not wrapped in withContext(Dispatchers.Default): TrackRenderer's add*/update* calls build
        // their FeatureCollection and mutate the MapLibre Style (addSource/addLayer/setGeoJson) in
        // the same call, with no split point exposed by that API. MapLibre's Style/GeoJsonSource
        // objects are main-thread-bound (native JNI handles, not documented as thread-safe), so
        // offloading the whole call to Dispatchers.Default would touch them off Main — unsafe.
        // Splitting geometry-prep from style-mutation would require changing TrackRenderer's
        // contract, which is out of scope here.
        LaunchedEffect(
            style,
            uiState.tracksByTrip,
            uiState.allPoints,
            uiState.heatmapMode,
            tracesAboveRoads,
            speedBounds,
            altitudeBounds,
            hillshadeActive,
        ) {
            val currentStyle = style ?: return@LaunchedEffect
            // The SPEED/ALTITUDE layers' color ramps are baked into the layer at creation time
            // (MapLibre has no "update just the paint expression" call exposed here), so a full
            // clear+rebuild is also needed whenever the adaptive bounds themselves move — not only
            // on a mode/anchor switch.
            val speedRampChanged = uiState.heatmapMode == HeatmapMode.SPEED && lastSpeedRampMaxMps != speedBounds.maxMps
            // Unlike SPEED (which only ever moves its upper bound — the lower bound is pinned to 0),
            // ALTITUDE's lower bound moves too (a climb's floor shifts as much as its ceiling), so the
            // ramp key must be the whole Bounds, not just one field — comparing maxM alone would miss
            // a min-only shift and leave the ramp's absolute stop values stale.
            val altitudeRampChanged = uiState.heatmapMode == HeatmapMode.ALTITUDE && lastAltitudeRampBounds != altitudeBounds
            if (lastRenderMode != uiState.heatmapMode ||
                (lastRenderAboveRoads != null && lastRenderAboveRoads != tracesAboveRoads) ||
                speedRampChanged ||
                altitudeRampChanged ||
                (lastRenderHillshadeActive != null && lastRenderHillshadeActive != hillshadeActive)
            ) {
                TrackRenderer.clear(currentStyle)
                lastUploadedSpeedSegments = null
                lastUploadedAltitudeSegments = null
            }
            lastRenderMode = uiState.heatmapMode
            lastRenderAboveRoads = tracesAboveRoads
            lastRenderHillshadeActive = hillshadeActive
            if (uiState.heatmapMode == HeatmapMode.SPEED) lastSpeedRampMaxMps = speedBounds.maxMps
            if (uiState.heatmapMode == HeatmapMode.ALTITUDE) lastAltitudeRampBounds = altitudeBounds
            when (uiState.heatmapMode) {
                HeatmapMode.TRACES ->
                    TrackRenderer.updateAllTracksOverlay(currentStyle, uiState.tracksByTrip, aboveRoads = tracesAboveRoads)
                HeatmapMode.CLASSIC ->
                    TrackRenderer.updateAllTracksOverlay(
                        currentStyle,
                        uiState.tracksByTrip,
                        aboveRoads = tracesAboveRoads,
                        colorHex = TrackRenderer.CLASSIC_COLOR,
                        opacity = 1f,
                    )
                HeatmapMode.HALO ->
                    TrackRenderer.updateHeatmapHalo(currentStyle, uiState.allPoints, aboveRoads = tracesAboveRoads)
                HeatmapMode.SPEED ->
                    if (lastUploadedSpeedSegments !== speedSegments || lastUploadedGradientStyle !== currentStyle) {
                        SpeedTrackRenderer.updateSpeedTracks(currentStyle, speedSegments, speedBounds, aboveRoads = tracesAboveRoads)
                        lastUploadedSpeedSegments = speedSegments
                        lastUploadedGradientStyle = currentStyle
                    }
                HeatmapMode.ALTITUDE ->
                    if (altitudeBounds != null) {
                        if (lastUploadedAltitudeSegments !== altitudeSegments || lastUploadedGradientStyle !== currentStyle) {
                            AltitudeTrackRenderer.update(
                                currentStyle,
                                altitudeSegments.map {
                                    GradientTrackRenderer.Segment(it.fromLat, it.fromLon, it.toLat, it.toLon, it.altitudeM)
                                },
                                AltitudeColorScale.STOPS.map { stopSpec ->
                                    val altitudeAtStop =
                                        altitudeBounds.minM + stopSpec.fraction * (altitudeBounds.maxM - altitudeBounds.minM)
                                    altitudeAtStop.toFloat() to stopSpec.colorHex
                                },
                                altitudeBounds.minM,
                                altitudeBounds.maxM,
                                aboveRoads = tracesAboveRoads,
                            )
                            lastUploadedAltitudeSegments = altitudeSegments
                            lastUploadedGradientStyle = currentStyle
                        }
                    } else {
                        AltitudeTrackRenderer.remove(currentStyle)
                        lastUploadedAltitudeSegments = null
                    }
            }
        }

        // Current-position puck: while recording, follows RecordingController's live (anti-jitter
        // anchored) fix continuously — same rendering as the Record screen. Otherwise a silent,
        // static one-shot fused-location fix; no permission request happens here, and the puck is
        // simply absent if location isn't available.
        LaunchedEffect(style, recordingSnapshot.status, recordingSnapshot.lastLat, recordingSnapshot.lastLon) {
            val currentStyle = style ?: return@LaunchedEffect
            if (recordingSnapshot.status == RecordingStatus.RECORDING) {
                val lat = recordingSnapshot.lastLat
                val lon = recordingSnapshot.lastLon
                if (lat != null && lon != null) {
                    CurrentPositionLayer.update(currentStyle, lat, lon, currentPositionColor, currentPositionStrokeColor)
                }
            } else {
                val hasFineLocation =
                    ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
                        PackageManager.PERMISSION_GRANTED
                if (hasFineLocation) {
                    fusedClient.lastLocation.addOnSuccessListener { location ->
                        val currentStyleForCallback = style ?: return@addOnSuccessListener
                        if (location != null) {
                            CurrentPositionLayer.update(
                                currentStyleForCallback,
                                location.latitude,
                                location.longitude,
                                currentPositionColor,
                                currentPositionStrokeColor,
                            )
                        }
                    }
                }
            }
        }

        // Full rebuild only when the waypoint list itself (or the style) changes — not on a pure
        // visibility toggle, which the effect below handles via a cheap layer-property flip.
        LaunchedEffect(style, uiState.waypoints) {
            val currentStyle = style ?: return@LaunchedEffect
            WaypointMarkerRenderer.addOrUpdate(context, currentStyle, uiState.waypoints, uiState.showWaypoints)
        }

        LaunchedEffect(style, uiState.showWaypoints) {
            val currentStyle = style ?: return@LaunchedEffect
            WaypointMarkerRenderer.setVisible(currentStyle, uiState.showWaypoints)
        }

        // Waypoint tap-to-open: shared with TripDetailScreen's identical effect (see its own doc for
        // why it keys on `map` alone, not onMapReady). Gated on the waypoints toggle — TripDetailScreen
        // has no such toggle, hence the default-true [enabled] there.
        rememberWaypointTapEffect(
            map = map,
            tapTolerancePx = tapTolerancePx,
            enabled = { currentShowWaypoints.value },
        ) { ids -> selectedWaypointIds = ids }

        // Initial + per-filter camera fit: bounds of what is displayed, Europe fallback when empty.
        // Keyed on the set of trip ids shown (not on uiState.allPoints itself): a trip's own growth
        // — the active trip gaining fixes every few seconds — must not keep yanking the camera back
        // to a full re-fit, only a trip appearing/disappearing (period filter change, a trip
        // completing, recording starting) should.
        LaunchedEffect(style, uiState.displayFilter, uiState.tracksByTrip.keys) {
            val currentMap = map ?: return@LaunchedEffect
            if (style == null) return@LaunchedEffect
            if (uiState.allPoints.isEmpty()) {
                currentMap.easeCamera(CameraUpdateFactory.newLatLngZoom(EUROPE_FALLBACK, EUROPE_FALLBACK_ZOOM))
            } else {
                // Always preserves the user's current orientation instead of snapping back to
                // north-up/flat, which a plain cameraToBounds() call would otherwise do on every
                // filter/trip change — same behavior whether or not 3D is on (see TripDetailScreen's
                // identical camera-fit effect).
                TrackRenderer.cameraToBounds(
                    currentMap,
                    uiState.allPoints,
                    bearing = currentMap.cameraPosition.bearing,
                    tilt = currentMap.cameraPosition.tilt,
                )
            }
        }

        // stringResource/pluralStringResource must be called directly from composition (Compose
        // disallows composable calls inside a `remember` calculation), so every possible label is
        // resolved here first; the selection among them below is what's actually remembered.
        val allTimeLabel = stringResource(R.string.global_map_filter_all_time)
        val thisYearLabel = stringResource(R.string.global_map_filter_this_year)
        val thisMonthLabel = stringResource(R.string.global_map_filter_this_month)
        val thisWeekLabel = stringResource(R.string.global_map_filter_this_week)
        val customPeriodLabel = stringResource(R.string.global_map_filter_custom)
        val activeOnlyLabel = stringResource(R.string.global_map_filter_button_recording)
        val selectionFilter = uiState.displayFilter as? TripDisplayFilter.Selection
        val selectionTripsLabel =
            selectionFilter?.let {
                pluralStringResource(R.plurals.global_map_filter_button_trips, it.tripIds.size, it.tripIds.size)
            }
        val currentFilterLabel =
            remember(
                uiState.displayFilter,
                completedTrips,
                allTimeLabel,
                thisYearLabel,
                thisMonthLabel,
                thisWeekLabel,
                customPeriodLabel,
                activeOnlyLabel,
                selectionTripsLabel,
            ) {
                when (val filter = uiState.displayFilter) {
                    is TripDisplayFilter.Period ->
                        when (filter.period) {
                            PeriodFilter.AllTime -> allTimeLabel
                            PeriodFilter.ThisYear -> thisYearLabel
                            PeriodFilter.ThisMonth -> thisMonthLabel
                            PeriodFilter.ThisWeek -> thisWeekLabel
                            is PeriodFilter.Custom -> customPeriodLabel
                        }
                    TripDisplayFilter.ActiveOnly -> activeOnlyLabel
                    is TripDisplayFilter.Selection -> {
                        val singleTripId = filter.tripIds.singleOrNull()
                        val singleTrip = singleTripId?.let { id -> completedTrips.find { it.id == id } }
                        singleTrip?.let { it.name ?: TripNaming.defaultName(it.startTs) } ?: selectionTripsLabel.orEmpty()
                    }
                }
            }
        // HUD (start) and the period filter (end) share one row, at the same inset/padding/height
        // (MAP_CONTROL_HEIGHT) as RecordScreen's own HUD+Stop row — mirrors that screen's fix for
        // the same top-row alignment. The HUD's own horizontalScroll (an owner-picked, unbounded
        // metric count) is capped by weight(1f, fill = false) so a wide selection never grows under
        // the filter chip. The chip gets an opaque surface + elevation (instead of the M3 default's
        // near-transparent unselected style) so it reads clearly over every base map, including
        // SATELLITE.
        Row(
            modifier = Modifier.align(Alignment.TopStart).fillMaxWidth().statusBarsPadding().padding(12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(modifier = Modifier.weight(1f, fill = false)) {
                // Aggregated over the current display filter (all HudMetrics aggregate: sum/max/min,
                // never an average-of-averages — see HudAggregationCalculator), not the single-trip
                // live summary RecordScreen's own HUD shows. null, not false, when nothing is
                // recording: StatsHud then hides its dot entirely rather than showing a fixed one.
                mapHudSummary?.let { summary ->
                    StatsHud(
                        summary = summary,
                        metrics = hudMetrics,
                        autoPaused = if (recordingSnapshot.status == RecordingStatus.RECORDING) recordingSnapshot.autoPaused else null,
                        onClick = { recordingSnapshot.tripId?.let(onOpenStats) },
                    )
                }
            }
            FilterChip(
                modifier = Modifier.height(MAP_CONTROL_HEIGHT),
                selected = uiState.displayFilter != TripDisplayFilter.Period(PeriodFilter.AllTime),
                onClick = { showFilterDialog = true },
                leadingIcon = { Icon(Icons.Filled.FilterList, contentDescription = null) },
                label = { Text(currentFilterLabel) },
                colors =
                    FilterChipDefaults.filterChipColors(
                        containerColor = MaterialTheme.colorScheme.surface,
                        labelColor = MaterialTheme.colorScheme.onSurface,
                        iconColor = MaterialTheme.colorScheme.onSurface,
                    ),
                elevation = FilterChipDefaults.filterChipElevation(elevation = 4.dp),
            )
        }

        if (uiState.isLoading) {
            CircularProgressIndicator(Modifier.align(Alignment.Center))
        } else if (!uiState.hasAnyTripEver) {
            EmptyOverlay(
                title = stringResource(R.string.global_map_empty_no_trips_title),
                body = stringResource(R.string.global_map_empty_no_trips_body),
                modifier = Modifier.align(Alignment.Center),
            )
        } else if (uiState.allPoints.isEmpty()) {
            EmptyOverlay(
                title = stringResource(R.string.global_map_empty_no_points_in_period_title),
                body = stringResource(R.string.global_map_empty_no_points_in_period_body),
                modifier = Modifier.align(Alignment.Center),
                actionLabel = stringResource(R.string.global_map_reset_filter),
                onAction = viewModel::resetDisplayFilter,
            )
        }

        val currentModeLabel = stringResource(heatmapModeLabelRes(uiState.heatmapMode))
        val currentMapModeLabel = stringResource(mapModeLabelRes(uiState.mapMode))
        // stringResource must be called directly from composition, so every label/description this
        // list needs is resolved here first — the list itself (with its onClick closures) is what's
        // remembered below, only rebuilt when one of the content-affecting keys actually changes.
        val resetViewLabel = stringResource(R.string.map3d_reset_view)
        val waypointsMenuLabel = stringResource(R.string.global_map_menu_waypoints)
        val waypointsStateDescription =
            stringResource(
                if (uiState.showWaypoints) R.string.global_map_state_waypoints_shown else R.string.global_map_state_waypoints_hidden,
            )
        val mapModeMenuLabel = stringResource(R.string.global_map_menu_map_mode, currentMapModeLabel)
        val trackMenuLabel = stringResource(R.string.global_map_menu_track, currentModeLabel)
        val centerOnMeLabel = stringResource(R.string.global_map_center_on_me)
        val mapActionsItems =
            remember(
                uiState.showWaypoints,
                currentMapModeLabel,
                currentModeLabel,
                resetViewLabel,
                waypointsMenuLabel,
                waypointsStateDescription,
                mapModeMenuLabel,
                trackMenuLabel,
                centerOnMeLabel,
            ) {
                listOf(
                    MapMenuItem(
                        icon = Icons.Filled.RestartAlt,
                        label = resetViewLabel,
                        onClick = {
                            // `map` reads through its State delegate (see `centerOn`'s own doc), so a
                            // map that finishes loading after this list was last built is never stale.
                            val currentMap = map
                            if (currentMap != null) {
                                if (uiState.allPoints.isEmpty()) {
                                    val flat =
                                        CameraPosition.Builder()
                                            .target(EUROPE_FALLBACK)
                                            .zoom(EUROPE_FALLBACK_ZOOM)
                                            .bearing(0.0)
                                            .tilt(0.0)
                                            .build()
                                    currentMap.easeCamera(CameraUpdateFactory.newCameraPosition(flat))
                                } else {
                                    TrackRenderer.cameraToBounds(
                                        currentMap,
                                        uiState.allPoints,
                                        bearing = 0.0,
                                        tilt = 0.0,
                                    )
                                }
                            }
                        },
                    ),
                    MapMenuItem(
                        icon = if (uiState.showWaypoints) Icons.Filled.PushPin else Icons.Outlined.PushPin,
                        label = waypointsMenuLabel,
                        stateDescription = waypointsStateDescription,
                        onClick = {
                            viewModel.toggleWaypoints()
                            val hint =
                                if (uiState.showWaypoints) {
                                    R.string.global_map_hint_waypoints_hidden
                                } else {
                                    R.string.global_map_hint_waypoints_shown
                                }
                            feedbackHints.show(context.getString(hint))
                        },
                    ),
                    MapMenuItem(
                        icon = Icons.Filled.Map,
                        label = mapModeMenuLabel,
                        stateDescription = currentMapModeLabel,
                        onClick = {
                            viewModel.cycleMapMode()
                            feedbackHints.show(context.getString(mapModeHintRes(nextMapMode(uiState.mapMode))))
                        },
                    ),
                    MapMenuItem(
                        icon = Icons.Filled.Timeline,
                        label = trackMenuLabel,
                        stateDescription = currentModeLabel,
                        onClick = {
                            viewModel.toggleHeatmapMode()
                            feedbackHints.show(context.getString(heatmapModeHintRes(nextHeatmapMode(uiState.heatmapMode))))
                        },
                    ),
                    MapMenuItem(
                        icon = Icons.Filled.MyLocation,
                        label = centerOnMeLabel,
                        onClick = { centerOnMe() },
                    ),
                )
            }
        MapActionsMenu(
            modifier = Modifier.fillMaxSize(),
            fabModifier =
                Modifier.windowInsetsPadding(WindowInsets.safeDrawing).padding(start = 12.dp, end = 12.dp, bottom = 8.dp),
            items = mapActionsItems,
        )

        val legendModifier =
            Modifier
                .align(Alignment.BottomStart)
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(start = 12.dp, end = 12.dp, bottom = 8.dp)
        if (uiState.heatmapMode == HeatmapMode.SPEED) {
            SpeedLegend(bounds = speedBounds, showUnits = legendShowUnits, modifier = legendModifier)
        } else if (uiState.heatmapMode == HeatmapMode.ALTITUDE) {
            if (altitudeBounds != null) {
                AltitudeLegend(bounds = altitudeBounds, showUnits = legendShowUnits, modifier = legendModifier)
            } else {
                Surface(
                    modifier = legendModifier,
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.9f),
                    shape = MaterialTheme.shapes.medium,
                ) {
                    Text(
                        stringResource(R.string.altitude_no_data),
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.padding(8.dp),
                    )
                }
            }
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier.align(Alignment.BottomCenter).windowInsetsPadding(WindowInsets.safeDrawing).padding(bottom = 96.dp),
        ) { data -> Snackbar(data) }

        FeedbackHintHost(
            state = feedbackHints,
            modifier = Modifier.align(Alignment.BottomCenter).windowInsetsPadding(WindowInsets.safeDrawing).padding(bottom = 96.dp),
        )
    }

    if (showCustomRangePicker) {
        CustomRangePickerDialog(
            onDismiss = { showCustomRangePicker = false },
            onConfirm = { fromTs, toTs ->
                viewModel.setDisplayFilter(TripDisplayFilter.Period(PeriodFilter.Custom(fromTs, toTs)))
                showCustomRangePicker = false
            },
        )
    }

    if (showFilterDialog) {
        TripDisplayFilterDialog(
            current = uiState.displayFilter,
            recordingActive = recordingSnapshot.status == RecordingStatus.RECORDING,
            onDismiss = { showFilterDialog = false },
            onSelectPeriod = { period ->
                viewModel.setDisplayFilter(TripDisplayFilter.Period(period))
                showFilterDialog = false
            },
            onSelectCustomRange = {
                showFilterDialog = false
                showCustomRangePicker = true
            },
            onSelectActiveOnly = {
                viewModel.setDisplayFilter(TripDisplayFilter.ActiveOnly)
                showFilterDialog = false
            },
            onSelectChooseTrips = {
                showFilterDialog = false
                showChooseTripsDialog = true
            },
        )
    }

    if (showChooseTripsDialog) {
        ChooseTripsDialog(
            trips = completedTrips,
            initiallySelected = (uiState.displayFilter as? TripDisplayFilter.Selection)?.tripIds ?: emptySet(),
            onDismiss = { showChooseTripsDialog = false },
            onApplySingle = { id ->
                viewModel.setDisplayFilter(TripDisplayFilter.Selection(setOf(id)))
                showChooseTripsDialog = false
            },
            onApplyMulti = { ids ->
                viewModel.setDisplayFilter(TripDisplayFilter.Selection(ids))
                showChooseTripsDialog = false
            },
        )
    }

    selectedWaypointIds?.let { ids ->
        WaypointDetailSheet(waypointIds = ids, container = container, onDismiss = { selectedWaypointIds = null })
    }
}

/**
 * Single entry point for what the map shows (must-have #8): a time period, only the trip
 * currently recording, or an explicit set of completed trips. Replaces the former standalone
 * period-filter chip row — the map's [FilterChip] button above opens this.
 */
@Composable
private fun TripDisplayFilterDialog(
    current: TripDisplayFilter,
    recordingActive: Boolean,
    onDismiss: () -> Unit,
    onSelectPeriod: (PeriodFilter) -> Unit,
    onSelectCustomRange: () -> Unit,
    onSelectActiveOnly: () -> Unit,
    onSelectChooseTrips: () -> Unit,
) {
    val currentPeriod = (current as? TripDisplayFilter.Period)?.period
    val selectionCount = (current as? TripDisplayFilter.Selection)?.tripIds?.size
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.global_map_filter_dialog_title)) },
        text = {
            Column(modifier = Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterOptionSurface(
                    selected = currentPeriod == PeriodFilter.AllTime,
                    onClick = { onSelectPeriod(PeriodFilter.AllTime) },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(stringResource(R.string.global_map_filter_all_time))
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    FilterOptionSurface(
                        selected = currentPeriod == PeriodFilter.ThisYear,
                        onClick = { onSelectPeriod(PeriodFilter.ThisYear) },
                        modifier = Modifier.weight(1f),
                        horizontalPadding = 2.dp,
                    ) {
                        Text(
                            stringResource(R.string.global_map_filter_year_short),
                            maxLines = 1,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    FilterOptionSurface(
                        selected = currentPeriod == PeriodFilter.ThisMonth,
                        onClick = { onSelectPeriod(PeriodFilter.ThisMonth) },
                        modifier = Modifier.weight(1f),
                        horizontalPadding = 2.dp,
                    ) {
                        Text(
                            stringResource(R.string.global_map_filter_month_short),
                            maxLines = 1,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    FilterOptionSurface(
                        selected = currentPeriod == PeriodFilter.ThisWeek,
                        onClick = { onSelectPeriod(PeriodFilter.ThisWeek) },
                        modifier = Modifier.weight(1f),
                        horizontalPadding = 2.dp,
                    ) {
                        Text(
                            stringResource(R.string.global_map_filter_week_short),
                            maxLines = 1,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    FilterOptionSurface(
                        selected = currentPeriod is PeriodFilter.Custom,
                        onClick = onSelectCustomRange,
                        modifier = Modifier.weight(1f),
                        horizontalPadding = 2.dp,
                    ) {
                        Text(
                            stringResource(R.string.global_map_filter_custom),
                            maxLines = 1,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
                FilterOptionSurface(
                    selected = current is TripDisplayFilter.Selection,
                    onClick = onSelectChooseTrips,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        if (selectionCount != null) {
                            pluralStringResource(R.plurals.global_map_filter_button_trips, selectionCount, selectionCount)
                        } else {
                            stringResource(R.string.global_map_filter_choose_trips)
                        },
                    )
                }
                FilterOptionSurface(
                    selected = current is TripDisplayFilter.ActiveOnly,
                    enabled = recordingActive,
                    onClick = onSelectActiveOnly,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(stringResource(R.string.global_map_filter_current_recording))
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.global_map_date_range_cancel)) }
        },
    )
}

/**
 * Selectable option surface shared by the trip-display filter and the choose-trips dialogs:
 * selection is conveyed by a color tint on the surface itself, never by a checkbox or radio mark —
 * that rendering is a deliberate, unchanged visual choice. [asCheckbox] only changes what TalkBack
 * announces: false (default, [TripDisplayFilterDialog]) exposes a mutually-exclusive
 * [Role.RadioButton] via [Modifier.selectable]; true ([ChooseTripsDialog]'s multi-select mode)
 * exposes a [Role.Checkbox] via [Modifier.toggleable] for its independent multi-selection. Either
 * way the click itself is carried by that selection modifier, not by [Surface], so it isn't
 * handled twice.
 *
 * [onLongClick] opts a row into [Modifier.combinedClickable] instead — used only by
 * [ChooseTripsDialog]'s single-tap-mode rows, where a plain click applies that trip immediately
 * and a long-press enters multi-select ([onLongClickLabel] is what TalkBack announces for that
 * long-press action). [stateDescription], when non-null, is read by TalkBack alongside the row's
 * own role/checked state — see call sites for what each mode conveys with it.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FilterOptionSurface(
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    horizontalPadding: Dp = 12.dp,
    asCheckbox: Boolean = false,
    onLongClick: (() -> Unit)? = null,
    onLongClickLabel: String? = null,
    stateDescription: String? = null,
    content: @Composable RowScope.() -> Unit,
) {
    val selectionModifier =
        when {
            onLongClick != null ->
                Modifier.combinedClickable(
                    enabled = enabled,
                    role = if (asCheckbox) Role.Checkbox else Role.Button,
                    onLongClickLabel = onLongClickLabel,
                    onLongClick = onLongClick,
                    onClick = onClick,
                )
            asCheckbox -> Modifier.toggleable(value = selected, enabled = enabled, role = Role.Checkbox, onValueChange = { onClick() })
            else -> Modifier.selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
        }
    val stateDescriptionModifier =
        if (stateDescription != null) Modifier.semantics { this.stateDescription = stateDescription } else Modifier
    Surface(
        modifier = modifier.alpha(if (enabled) 1f else 0.38f).then(selectionModifier).then(stateDescriptionModifier),
        shape = RoundedCornerShape(12.dp),
        color =
            if (selected) {
                MaterialTheme.colorScheme.secondaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
            },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = horizontalPadding, vertical = 10.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
            content = content,
        )
    }
}

/**
 * Second-level dialog opened from "Choose trips...": a tinted list row per completed trip.
 * One click applies that trip alone and closes the dialog (see [TripSelectionState] doc); a
 * long-press switches the whole list into multi-select mode instead, where a click toggles a
 * checkbox and an explicit Apply button is needed. Reopens directly in multi-select mode, with
 * those trips checked, whenever [initiallySelected] is already a multi-trip selection.
 */
@Composable
private fun ChooseTripsDialog(
    trips: List<TripEntity>,
    initiallySelected: Set<Long>,
    onDismiss: () -> Unit,
    onApplySingle: (Long) -> Unit,
    onApplyMulti: (Set<Long>) -> Unit,
) {
    var state by remember(trips) { mutableStateOf(TripSelectionState.initial(initiallySelected)) }
    val multiSelectLabel = stringResource(R.string.global_map_filter_multi_select_label)
    // Reused verbatim as the row-level stateDescription for a checked trip in multi-select mode
    // (see FilterOptionSurface's doc) — the same "N selected" phrasing the dialog title uses for
    // the whole list, just instantiated at N=1 to describe a single row's own checked state.
    val checkedRowDescription = pluralStringResource(R.plurals.history_selected_count, 1, 1)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                if (state.multiSelect) {
                    pluralStringResource(R.plurals.history_selected_count, state.selectedIds.size, state.selectedIds.size)
                } else {
                    stringResource(R.string.global_map_filter_choose_trips)
                },
            )
        },
        text = {
            Column {
                LazyColumn(
                    modifier = Modifier.heightIn(max = 400.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(trips, key = { it.id }) { trip ->
                        val label = trip.name ?: TripNaming.defaultName(trip.startTs)
                        val checked = trip.id in state.selectedIds
                        FilterOptionSurface(
                            selected = checked,
                            onClick = {
                                if (state.multiSelect) {
                                    state = state.toggle(trip.id)
                                } else {
                                    onApplySingle(trip.id)
                                }
                            },
                            onLongClick = if (state.multiSelect) null else ({ state = state.enterMulti(trip.id) }),
                            onLongClickLabel = if (state.multiSelect) null else multiSelectLabel,
                            stateDescription = if (state.multiSelect && checked) checkedRowDescription else null,
                            modifier = Modifier.fillMaxWidth(),
                            asCheckbox = state.multiSelect,
                        ) {
                            Text(label, modifier = Modifier.padding(start = 4.dp))
                        }
                    }
                }
                if (!state.multiSelect) {
                    Text(
                        stringResource(R.string.global_map_filter_multi_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 8.dp, start = 4.dp),
                    )
                }
            }
        },
        confirmButton = {
            if (state.multiSelect) {
                TextButton(enabled = state.selectedIds.isNotEmpty(), onClick = { onApplyMulti(state.selectedIds) }) {
                    Text(stringResource(R.string.global_map_filter_apply))
                }
            } else {
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.global_map_date_range_cancel)) }
            }
        },
        dismissButton =
            if (state.multiSelect) {
                { TextButton(onClick = onDismiss) { Text(stringResource(R.string.global_map_date_range_cancel)) } }
            } else {
                null
            },
    )
}

@Composable
private fun EmptyOverlay(
    title: String,
    body: String,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    Surface(
        modifier = modifier.padding(32.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f),
        shape = MaterialTheme.shapes.large,
    ) {
        Column(
            modifier = Modifier.padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(body, style = MaterialTheme.typography.bodyMedium)
            if (actionLabel != null && onAction != null) {
                Button(onClick = onAction) { Text(actionLabel) }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CustomRangePickerDialog(
    onDismiss: () -> Unit,
    onConfirm: (fromTs: Long, toTs: Long) -> Unit,
) {
    val state = rememberDateRangePickerState()
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            modifier = Modifier.fillMaxWidth().fillMaxHeight(0.85f).windowInsetsPadding(WindowInsets.safeDrawing),
            shape = MaterialTheme.shapes.large,
        ) {
            Column {
                DateRangePicker(state = state, modifier = Modifier.weight(1f))
                Row(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TextButton(onClick = onDismiss) { Text(stringResource(R.string.global_map_date_range_cancel)) }
                    TextButton(
                        modifier = Modifier.padding(start = 8.dp),
                        onClick = {
                            val from = state.selectedStartDateMillis
                            val to = state.selectedEndDateMillis
                            if (from != null && to != null) onConfirm(from, to)
                        },
                        enabled = state.selectedStartDateMillis != null && state.selectedEndDateMillis != null,
                    ) { Text(stringResource(R.string.global_map_date_range_confirm)) }
                }
            }
        }
    }
}
