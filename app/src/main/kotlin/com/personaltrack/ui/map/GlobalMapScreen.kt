package com.personaltrack.ui.map

import android.Manifest
import android.content.pm.PackageManager
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Terrain
import androidx.compose.material.icons.filled.Whatshot
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.Terrain
import androidx.compose.material.icons.outlined.Whatshot
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DateRangePicker
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.google.android.gms.location.LocationServices
import com.personaltrack.R
import com.personaltrack.data.AppContainer
import com.personaltrack.data.settings.HeatmapMode
import com.personaltrack.data.settings.MapMode
import com.personaltrack.map.CurrentPositionLayer
import com.personaltrack.map.HillshadeRenderer
import com.personaltrack.map.Map3dSpec
import com.personaltrack.map.SpeedColorScale
import com.personaltrack.map.SpeedTrackCalculator
import com.personaltrack.map.SpeedTrackRenderer
import com.personaltrack.map.TrackMap
import com.personaltrack.map.TrackRenderer
import com.personaltrack.recording.RecordingStatus
import com.personaltrack.ui.common.FeedbackHintHost
import com.personaltrack.ui.common.MapActionsMenu
import com.personaltrack.ui.common.MapMenuItem
import com.personaltrack.ui.common.mapModeHintRes
import com.personaltrack.ui.common.mapModeLabelRes
import com.personaltrack.ui.common.nextMapMode
import com.personaltrack.ui.common.rememberFeedbackHintState
import com.personaltrack.ui.theme.LocalAppDarkTheme
import com.personaltrack.ui.theme.LocationPuckDark
import com.personaltrack.ui.theme.LocationPuckLight
import com.personaltrack.ui.theme.SlateSurfaceDark
import com.personaltrack.ui.theme.SlateSurfaceLight
import com.personaltrack.ui.theme.hexToComposeColor
import com.personaltrack.ui.theme.toMapLibreHex
import kotlinx.coroutines.launch
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import kotlin.math.roundToInt

/** Fallback camera when nothing is displayed yet: roughly the center of continental Europe. */
private val EUROPE_FALLBACK = LatLng(50.0, 10.0)
private const val EUROPE_FALLBACK_ZOOM = 3.5

/** Zoom applied when centering the camera on the user's own position. */
private const val CENTER_ON_ME_ZOOM = 15.0

/**
 * Global map screen (must-have #8): every recorded trace, switchable between overlaid TRACES and
 * a density HALO, with a period filter chip row applying to both modes.
 */
@Composable
fun GlobalMapScreen(container: AppContainer) {
    val viewModel: GlobalMapViewModel = viewModel(factory = GlobalMapViewModel.factory(container))
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val tracesAboveRoads by container.settings.tracesAboveRoads.collectAsStateWithLifecycle(initialValue = true)
    val recordingSnapshot by container.recordingController.state.collectAsStateWithLifecycle()

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val fusedClient = remember { LocationServices.getFusedLocationProviderClient(context) }
    val snackbarHostState = remember { SnackbarHostState() }
    val feedbackHints = rememberFeedbackHintState(container.settings)
    val darkTheme = LocalAppDarkTheme.current
    val currentPositionColor = if (darkTheme) LocationPuckDark.toMapLibreHex() else LocationPuckLight.toMapLibreHex()
    val currentPositionStrokeColor = if (darkTheme) SlateSurfaceDark.toMapLibreHex() else SlateSurfaceLight.toMapLibreHex()

    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    var style by remember { mutableStateOf<Style?>(null) }
    var showCustomRangePicker by remember { mutableStateOf(false) }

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
            onStyleLoading = { style = null },
            onMapReady = { readyMap, readyStyle ->
                map = readyMap
                style = readyStyle
            },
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
        // Forces a clear + re-add whenever hillshade presence flips (3D toggle, or entering/leaving
        // TERRAIN mode): the hillshade layer above adds/removes itself on the same style, and the
        // track layers must be re-added afterwards to stay on top of it.
        var lastRenderHillshadeActive by remember { mutableStateOf<Boolean?>(null) }

        // Pure math (no MapLibre types): SPEED mode's per-pair segments and the legend/ramp bounds
        // derived from them (single source of truth shared with SpeedTrackRenderer's color
        // expression — see SpeedColorScale's doc), always computed together so the map's ramp and
        // the legend can never disagree for even one frame.
        //
        // REGRESSION (found while investigating "SPEED is bugged / very slow to load"): a plain
        // `remember(uiState.tracksByTrip, uiState.heatmapMode)` here — the previous, "audit #3" fix —
        // only keeps ONE remembered slot, for the single most-recently-seen key combination. The
        // Display FAB cycles TRACES -> HALO -> SPEED -> TRACES -> ... on repeated taps, so every tap
        // changes the `heatmapMode` key; by the time SPEED comes back around, the slot last held
        // (tracksByTrip, HALO) — the intervening tap — which has already evicted the
        // (tracksByTrip, SPEED) result computed just one tap earlier, even though tracksByTrip itself
        // never changed. So *every* re-entry into SPEED re-pays the full O(n) walk over every point of
        // every trip (speedSegments) plus the O(n log n) sort behind SpeedColorScale.bounds — and both
        // run synchronously in the composable body, with no suspension point, so they block the
        // UI/composition thread for their whole duration. On a history of any real size that is a
        // multi-frame (potentially multi-second) freeze on *every single tap into SPEED* — which is
        // exactly what reads as "very very slow to load", and, if long enough, as "doesn't display /
        // bugged" (the user taps away before the frozen frame ever resolves).
        //
        // Fix: cache the computation by tracksByTrip's identity alone, independent of mode, in state
        // that survives across mode changes (a plain remember cannot express "recompute only when
        // *this* input changes, ignore that other input's history" — it has only one slot). Entering
        // SPEED still costs nothing extra beyond the FIRST time for a given tracksByTrip; cycling
        // through the other modes and back is then free, matching the FAB's actual usage pattern.
        // TRACES/HALO still never pay this walk at all — audit #3's fix is preserved unchanged.
        var speedCacheSourceTracks by remember { mutableStateOf<Map<Long, List<TrackRenderer.TrackPoint>>?>(null) }
        var speedCacheSegments by remember { mutableStateOf<List<SpeedTrackCalculator.SpeedSegment>>(emptyList()) }
        var speedCacheBounds by remember { mutableStateOf(SpeedColorScale.bounds(emptyList())) }
        if (uiState.heatmapMode == HeatmapMode.SPEED && speedCacheSourceTracks !== uiState.tracksByTrip) {
            val freshSegments = SpeedTrackCalculator.speedSegments(uiState.tracksByTrip)
            speedCacheSegments = freshSegments
            speedCacheBounds = SpeedColorScale.bounds(freshSegments.map { it.speedMps })
            speedCacheSourceTracks = uiState.tracksByTrip
        }
        val speedSegments = if (uiState.heatmapMode == HeatmapMode.SPEED) speedCacheSegments else emptyList()
        val speedBounds = if (uiState.heatmapMode == HeatmapMode.SPEED) speedCacheBounds else SpeedColorScale.bounds(emptyList())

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
            hillshadeActive,
        ) {
            val currentStyle = style ?: return@LaunchedEffect
            // The SPEED layer's color ramp is baked into the layer at creation time (MapLibre has no
            // "update just the paint expression" call exposed here), so a full clear+rebuild is also
            // needed whenever the adaptive upper bound itself moves — not only on a mode/anchor switch.
            val speedRampChanged = uiState.heatmapMode == HeatmapMode.SPEED && lastSpeedRampMaxMps != speedBounds.maxMps
            if (lastRenderMode != uiState.heatmapMode ||
                (lastRenderAboveRoads != null && lastRenderAboveRoads != tracesAboveRoads) ||
                speedRampChanged ||
                (lastRenderHillshadeActive != null && lastRenderHillshadeActive != hillshadeActive)
            ) {
                TrackRenderer.clear(currentStyle)
            }
            lastRenderMode = uiState.heatmapMode
            lastRenderAboveRoads = tracesAboveRoads
            lastRenderHillshadeActive = hillshadeActive
            if (uiState.heatmapMode == HeatmapMode.SPEED) lastSpeedRampMaxMps = speedBounds.maxMps
            when (uiState.heatmapMode) {
                HeatmapMode.TRACES ->
                    TrackRenderer.updateAllTracksOverlay(currentStyle, uiState.tracksByTrip, aboveRoads = tracesAboveRoads)
                HeatmapMode.HALO ->
                    TrackRenderer.updateHeatmapHalo(currentStyle, uiState.allPoints, aboveRoads = tracesAboveRoads)
                HeatmapMode.SPEED ->
                    SpeedTrackRenderer.updateSpeedTracks(currentStyle, speedSegments, speedBounds, aboveRoads = tracesAboveRoads)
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
            WaypointMarkerRenderer.addOrUpdate(currentStyle, uiState.waypoints, uiState.showWaypoints)
        }

        LaunchedEffect(style, uiState.showWaypoints) {
            val currentStyle = style ?: return@LaunchedEffect
            WaypointMarkerRenderer.setVisible(currentStyle, uiState.showWaypoints)
        }

        // Initial + per-filter camera fit: bounds of what is displayed, Europe fallback when empty.
        // Keyed on the set of trip ids shown (not on uiState.allPoints itself): a trip's own growth
        // — the active trip gaining fixes every few seconds — must not keep yanking the camera back
        // to a full re-fit, only a trip appearing/disappearing (period filter change, a trip
        // completing, recording starting) should.
        LaunchedEffect(style, uiState.periodFilter, uiState.tracksByTrip.keys) {
            val currentMap = map ?: return@LaunchedEffect
            if (style == null) return@LaunchedEffect
            if (uiState.allPoints.isEmpty()) {
                currentMap.easeCamera(CameraUpdateFactory.newLatLngZoom(EUROPE_FALLBACK, EUROPE_FALLBACK_ZOOM))
            } else if (uiState.map3dEnabled) {
                // Preserves the user's current orientation instead of snapping back to north-up/flat,
                // which a plain cameraToBounds() call would otherwise do on every filter/trip change.
                TrackRenderer.cameraToBounds(
                    currentMap,
                    uiState.allPoints,
                    bearing = currentMap.cameraPosition.bearing,
                    tilt = currentMap.cameraPosition.tilt,
                )
            } else {
                TrackRenderer.cameraToBounds(currentMap, uiState.allPoints)
            }
        }

        // 3D entry/exit camera motion: eases to the default pitch when 3D turns on, and back to a
        // flat north-up view when it turns off. lastApplied3d starts null so the very first
        // composition (3D already on from a restored setting) also gets its pitch applied.
        var lastApplied3d by remember { mutableStateOf<Boolean?>(null) }
        LaunchedEffect(map, uiState.map3dEnabled) {
            val currentMap = map ?: return@LaunchedEffect
            if (lastApplied3d == uiState.map3dEnabled) return@LaunchedEffect
            lastApplied3d = uiState.map3dEnabled
            if (uiState.map3dEnabled) {
                currentMap.easeCamera(CameraUpdateFactory.tiltTo(Map3dSpec.DEFAULT_PITCH), 600)
            } else {
                val flat = CameraPosition.Builder(currentMap.cameraPosition).tilt(0.0).bearing(0.0).build()
                currentMap.easeCamera(CameraUpdateFactory.newCameraPosition(flat), 600)
            }
        }

        PeriodFilterRow(
            modifier =
                Modifier
                    .align(Alignment.TopCenter)
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .padding(top = 8.dp),
            selected = uiState.periodFilter,
            onSelect = { filter ->
                if (filter is PeriodFilter.Custom) {
                    showCustomRangePicker = true
                } else {
                    viewModel.setPeriodFilter(filter)
                }
            },
        )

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
                onAction = viewModel::resetPeriodFilter,
            )
        }

        val currentModeLabel = stringResource(heatmapModeLabelRes(uiState.heatmapMode))
        val currentMapModeLabel = stringResource(mapModeLabelRes(uiState.mapMode))
        MapActionsMenu(
            modifier = Modifier.fillMaxSize(),
            fabModifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing).padding(16.dp),
            items =
                listOf(
                    MapMenuItem(
                        icon = Icons.Filled.RestartAlt,
                        label = stringResource(R.string.map3d_reset_view),
                        visible = uiState.map3dEnabled,
                        onClick = {
                            val currentMap = map
                            if (currentMap != null) {
                                if (uiState.allPoints.isEmpty()) {
                                    val flat =
                                        CameraPosition.Builder()
                                            .target(EUROPE_FALLBACK)
                                            .zoom(EUROPE_FALLBACK_ZOOM)
                                            .bearing(0.0)
                                            .tilt(Map3dSpec.DEFAULT_PITCH)
                                            .build()
                                    currentMap.easeCamera(CameraUpdateFactory.newCameraPosition(flat))
                                } else {
                                    TrackRenderer.cameraToBounds(
                                        currentMap,
                                        uiState.allPoints,
                                        bearing = 0.0,
                                        tilt = Map3dSpec.DEFAULT_PITCH,
                                    )
                                }
                            }
                        },
                    ),
                    MapMenuItem(
                        icon = if (uiState.map3dEnabled) Icons.Filled.Terrain else Icons.Outlined.Terrain,
                        label = stringResource(if (uiState.map3dEnabled) R.string.map3d_toggle_off else R.string.map3d_toggle_on),
                        stateDescription = stringResource(if (uiState.map3dEnabled) R.string.state_on else R.string.state_off),
                        onClick = {
                            viewModel.toggleMap3d()
                            val hint = if (uiState.map3dEnabled) R.string.map3d_hint_off else R.string.map3d_hint_on
                            feedbackHints.show(context.getString(hint))
                        },
                    ),
                    MapMenuItem(
                        icon = if (uiState.showWaypoints) Icons.Filled.PushPin else Icons.Outlined.PushPin,
                        label = stringResource(R.string.global_map_menu_waypoints),
                        stateDescription =
                            stringResource(
                                if (uiState.showWaypoints) {
                                    R.string.global_map_state_waypoints_shown
                                } else {
                                    R.string.global_map_state_waypoints_hidden
                                },
                            ),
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
                        label = stringResource(R.string.global_map_menu_map_mode, currentMapModeLabel),
                        stateDescription = currentMapModeLabel,
                        dismissOnClick = false,
                        onClick = {
                            viewModel.cycleMapMode()
                            feedbackHints.show(context.getString(mapModeHintRes(nextMapMode(uiState.mapMode))))
                        },
                    ),
                    MapMenuItem(
                        icon = heatmapModeIcon(uiState.heatmapMode),
                        label = stringResource(R.string.global_map_menu_mode, currentModeLabel),
                        stateDescription = currentModeLabel,
                        dismissOnClick = false,
                        onClick = {
                            viewModel.toggleHeatmapMode()
                            feedbackHints.show(context.getString(heatmapModeHintRes(nextHeatmapMode(uiState.heatmapMode))))
                        },
                    ),
                    MapMenuItem(
                        icon = Icons.Filled.MyLocation,
                        label = stringResource(R.string.global_map_center_on_me),
                        onClick = { centerOnMe() },
                    ),
                ),
        )

        if (uiState.heatmapMode == HeatmapMode.SPEED) {
            SpeedLegend(
                bounds = speedBounds,
                modifier =
                    Modifier
                        .align(Alignment.BottomStart)
                        .windowInsetsPadding(WindowInsets.safeDrawing)
                        .padding(start = 16.dp, bottom = 40.dp),
            )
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
                viewModel.setPeriodFilter(PeriodFilter.Custom(fromTs, toTs))
                showCustomRangePicker = false
            },
        )
    }
}

/** The mode the FAB switches *to* on the next tap — cycle mirrors [GlobalMapViewModel.toggleHeatmapMode]. */
private fun nextHeatmapMode(mode: HeatmapMode): HeatmapMode =
    when (mode) {
        HeatmapMode.TRACES -> HeatmapMode.HALO
        HeatmapMode.HALO -> HeatmapMode.SPEED
        HeatmapMode.SPEED -> HeatmapMode.TRACES
    }

private fun heatmapModeHintRes(mode: HeatmapMode): Int =
    when (mode) {
        HeatmapMode.TRACES -> R.string.global_map_hint_mode_traces
        HeatmapMode.HALO -> R.string.global_map_hint_mode_halo
        HeatmapMode.SPEED -> R.string.global_map_hint_mode_speed
    }

private fun heatmapModeLabelRes(mode: HeatmapMode): Int =
    when (mode) {
        HeatmapMode.TRACES -> R.string.global_map_mode_traces
        HeatmapMode.HALO -> R.string.global_map_mode_halo
        HeatmapMode.SPEED -> R.string.global_map_mode_speed
    }

private fun heatmapModeIcon(mode: HeatmapMode) =
    when (mode) {
        HeatmapMode.TRACES -> Icons.Outlined.Whatshot
        HeatmapMode.HALO -> Icons.Filled.Whatshot
        HeatmapMode.SPEED -> Icons.Filled.Speed
    }

/**
 * SPEED mode's on-screen legend: a gradient bar plus min/mid/max labels, built from the exact same
 * [SpeedColorScale.STOPS]/[bounds] the MapLibre ramp uses (see [SpeedTrackRenderer]) — a color on
 * the map always matches the same speed range shown here.
 */
@Composable
private fun SpeedLegend(
    bounds: SpeedColorScale.Bounds,
    modifier: Modifier = Modifier,
) {
    val gradientColors = remember { SpeedColorScale.STOPS.map { it.colorHex.hexToComposeColor() } }
    Surface(
        modifier = modifier,
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.9f),
        shape = MaterialTheme.shapes.medium,
    ) {
        Column(modifier = Modifier.padding(8.dp)) {
            Box(
                modifier =
                    Modifier
                        .width(SPEED_LEGEND_WIDTH)
                        .height(8.dp)
                        .background(Brush.horizontalGradient(gradientColors), shape = MaterialTheme.shapes.small),
            )
            Row(
                modifier = Modifier.width(SPEED_LEGEND_WIDTH).padding(top = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                // Compact integer labels: three full "12.4 km/h" strings overlap on a narrow bar.
                Text(compactKmh(bounds.minMps), style = MaterialTheme.typography.labelSmall)
                Text(compactKmh((bounds.minMps + bounds.maxMps) / 2.0), style = MaterialTheme.typography.labelSmall)
                Text(compactKmh(bounds.maxMps) + " km/h", style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

private fun compactKmh(mps: Double): String = (mps * 3.6).roundToInt().toString()

private val SPEED_LEGEND_WIDTH = 172.dp

@Composable
private fun PeriodFilterRow(
    selected: PeriodFilter,
    onSelect: (PeriodFilter) -> Unit,
    modifier: Modifier = Modifier,
) {
    val chips =
        listOf(
            PeriodFilter.AllTime to stringResource(R.string.global_map_filter_all_time),
            PeriodFilter.ThisYear to stringResource(R.string.global_map_filter_this_year),
            PeriodFilter.ThisMonth to stringResource(R.string.global_map_filter_this_month),
            PeriodFilter.ThisWeek to stringResource(R.string.global_map_filter_this_week),
        )
    val customLabel = stringResource(R.string.global_map_filter_custom)

    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.9f),
    ) {
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            chips.forEach { (filter, label) ->
                FilterChip(
                    selected = selected == filter,
                    onClick = { onSelect(filter) },
                    label = { Text(label) },
                )
            }
            FilterChip(
                selected = selected is PeriodFilter.Custom,
                onClick = { onSelect(PeriodFilter.Custom(0L, 0L)) },
                label = { Text(customLabel) },
            )
        }
    }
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
