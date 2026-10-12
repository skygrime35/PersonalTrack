package com.personaltrack.ui.record

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.personaltrack.data.db.WaypointEntity
import com.personaltrack.data.settings.HeatmapMode
import com.personaltrack.data.settings.MapMode
import com.personaltrack.map.CurrentPositionLayer
import com.personaltrack.map.DirectionRenderer
import com.personaltrack.map.HillshadeRenderer
import com.personaltrack.map.TrackRenderer
import com.personaltrack.recording.RecordingSnapshot
import com.personaltrack.ui.map.WaypointMarkerRenderer
import com.personaltrack.ui.map.WaypointTap
import com.personaltrack.ui.theme.LocalAppDarkTheme
import com.personaltrack.ui.theme.LocationPuckDark
import com.personaltrack.ui.theme.LocationPuckLight
import com.personaltrack.ui.theme.SlateSurfaceDark
import com.personaltrack.ui.theme.SlateSurfaceLight
import com.personaltrack.ui.theme.toMapLibreHex
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap

/** Effects that keep the live map in sync, in the order the former single composable ran them. */
@Composable
internal fun RecordMapEffects(
    state: RecordMapState,
    live: RecordLiveState,
    trackPoints: List<TrackRenderer.TrackPoint>,
    snapshot: RecordingSnapshot,
    hillshadeActive: Boolean,
    onWaypointsTapped: (List<Long>) -> Unit,
) {
    RecordHillshadeEffect(state, live.map3dEnabled, live.mapMode, hillshadeActive)
    RecordTrackEffects(state, live, trackPoints, snapshot.tripId, hillshadeActive)
    RecordPositionEffect(state, snapshot)
    RecordWaypointEffects(state, live.waypoints, live.showWaypoints, onWaypointsTapped)
}

// Hillshade relief: added/removed before the track layers so tracks always render on
// top of it, regardless of which order these effects happen to run in on a given frame.
@Composable
private fun RecordHillshadeEffect(
    state: RecordMapState,
    map3dEnabled: Boolean,
    mapMode: MapMode,
    hillshadeActive: Boolean,
) {
    val darkTheme = LocalAppDarkTheme.current
    LaunchedEffect(state.style, map3dEnabled, mapMode, darkTheme) {
        val s = state.style ?: return@LaunchedEffect
        if (hillshadeActive) {
            HillshadeRenderer.ensure(s, darkTheme)
        } else {
            HillshadeRenderer.remove(s)
        }
    }
}

@Composable
private fun RecordTrackEffects(
    state: RecordMapState,
    live: RecordLiveState,
    trackPoints: List<TrackRenderer.TrackPoint>,
    tripId: Long?,
    hillshadeActive: Boolean,
) {
    val gates = rememberLiveRenderGates(state.style)
    val memo = remember { RenderMemo() }

    // Flips true the first time TrackRenderer.updateTripTrack actually draws for the CURRENT
    // trip — i.e. once TrackRenderer.TRIP_SOURCE_ID exists in the style — which is what
    // DirectionRenderer.apply needs to attach chevrons to (see the DisposableEffect below).
    // Reset (remember re-keyed) on style AND tripId change: a style reload has no source yet,
    // and stop+clear followed by a new recording gets a fresh tripId with an empty trip until
    // its own first draw, so a stale "ready" from the previous trip must not leak into it.
    var tripSourceReady by remember(state.style, tripId) { mutableStateOf(false) }

    LaunchedEffect(state.style, live.points, live.tracesAboveRoads, live.heatmapMode, hillshadeActive) {
        val s = state.style ?: return@LaunchedEffect
        LiveTrackRender(
            style = s,
            state = state,
            trackPoints = trackPoints,
            heatmapMode = live.heatmapMode,
            tracesAboveRoads = live.tracesAboveRoads,
            hillshadeActive = hillshadeActive,
            gates = gates,
            memo = memo,
            onTripSourceDrawn = { tripSourceReady = true },
        ).render()
    }

    RecordDirectionEffect(state, live, tripSourceReady)
}

// Direction-of-travel overlay: shares TrackRenderer's live source, so it redraws itself
// whenever that source's geojson changes — no separate points sync needed here (that's why
// `points`/`trackPoints` aren't a key: keying on the full live track, which changes on
// nearly every GPS fix, would tear down and recreate this animated overlay every few
// seconds instead of just leaving it alone). `tripSourceReady` IS a key though — on a fresh
// Record screen this effect's other keys (style, tracesAboveRoads, directionDisplay,
// heatmapMode) are all already stable by the time the points-driven effect creates
// TrackRenderer.TRIP_SOURCE_ID, so without this key DirectionRenderer.apply's own
// "source may not exist yet" bail-out (see its doc) would never get a chance to re-run once
// the source actually exists — chevrons would just never show up on that first trip.
// tripSourceReady resets to false on every style/tripId change, so a stop+clear followed by
// a new recording re-arms this the same way. Applies in TRACES and CLASSIC modes: the
// chevrons reference the trip source, which is absent in every other mode.
@Composable
private fun RecordDirectionEffect(
    state: RecordMapState,
    live: RecordLiveState,
    tripSourceReady: Boolean,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val heatmapMode = live.heatmapMode
    DisposableEffect(state.style, live.tracesAboveRoads, live.directionDisplay, heatmapMode, tripSourceReady) {
        val s = state.style
        val animator =
            if (s != null &&
                (heatmapMode == HeatmapMode.TRACES || heatmapMode == HeatmapMode.CLASSIC) &&
                tripSourceReady
            ) {
                DirectionRenderer.apply(
                    context,
                    s,
                    live.directionDisplay,
                    TrackRenderer.DEFAULT_OVERLAY_COLOR,
                    aboveRoads = live.tracesAboveRoads,
                )
            } else {
                s?.let { DirectionRenderer.clear(it) }
                null
            }
        val observer =
            LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_PAUSE -> animator?.pause()
                    Lifecycle.Event.ON_RESUME -> animator?.resume()
                    else -> Unit
                }
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            animator?.cancel()
            s?.let { DirectionRenderer.clear(it) }
        }
    }
}

@Composable
private fun RecordPositionEffect(
    state: RecordMapState,
    snapshot: RecordingSnapshot,
) {
    val darkTheme = LocalAppDarkTheme.current
    // Depends only on darkTheme, not on any per-fix state — remembered so the hex conversion doesn't
    // re-run on every GPS fix's recomposition (~1/s while recording).
    val currentPositionColor =
        remember(darkTheme) { if (darkTheme) LocationPuckDark.toMapLibreHex() else LocationPuckLight.toMapLibreHex() }
    val currentPositionStrokeColor =
        remember(darkTheme) { if (darkTheme) SlateSurfaceDark.toMapLibreHex() else SlateSurfaceLight.toMapLibreHex() }
    LaunchedEffect(state.style, snapshot.lastLat, snapshot.lastLon) {
        val s = state.style
        val lat = snapshot.lastLat
        val lon = snapshot.lastLon
        if (s != null && lat != null && lon != null) {
            CurrentPositionLayer.update(s, lat, lon, currentPositionColor, currentPositionStrokeColor)
            if (state.followEnabled) {
                state.map?.easeCamera(CameraUpdateFactory.newLatLngZoom(LatLng(lat, lon), LIVE_POSITION_ZOOM))
            }
        }
    }
}

@Composable
private fun RecordWaypointEffects(
    state: RecordMapState,
    waypoints: List<WaypointEntity>,
    showWaypoints: Boolean,
    onWaypointsTapped: (List<Long>) -> Unit,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val tapTolerancePx = with(density) { WaypointTap.TAP_TOLERANCE_DP.dp.toPx() }
    val currentShowWaypoints = rememberUpdatedState(showWaypoints)

    // Full rebuild only when the waypoint list itself (or the style) changes — not on a pure
    // visibility toggle, which the effect below handles via a cheap layer-property flip.
    LaunchedEffect(state.style, waypoints) {
        val s = state.style ?: return@LaunchedEffect
        WaypointMarkerRenderer.addOrUpdate(context, s, waypoints, showWaypoints)
    }

    LaunchedEffect(state.style, showWaypoints) {
        val s = state.style ?: return@LaunchedEffect
        WaypointMarkerRenderer.setVisible(s, showWaypoints)
    }

    // Waypoint tap-to-open: DisposableEffect(map), not onMapReady — onMapReady refires on every
    // style reload (mode/theme switch), which would stack duplicate click listeners. A tap that
    // hits a marker doesn't move the camera (no easeCamera here), so it never interferes with
    // auto-follow or REASON_API_GESTURE.
    DisposableEffect(state.map) {
        val currentMap = state.map ?: return@DisposableEffect onDispose {}
        val listener =
            MapLibreMap.OnMapClickListener { latLng ->
                if (!currentShowWaypoints.value) return@OnMapClickListener false
                val ids = WaypointTap.findWaypointIds(currentMap, latLng, tapTolerancePx)
                if (ids.isNotEmpty()) {
                    onWaypointsTapped(ids)
                    true
                } else {
                    false
                }
            }
        currentMap.addOnMapClickListener(listener)
        onDispose { currentMap.removeOnMapClickListener(listener) }
    }
}
