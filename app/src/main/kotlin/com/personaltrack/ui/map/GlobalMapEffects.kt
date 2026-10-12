package com.personaltrack.ui.map
import android.Manifest
import android.content.pm.PackageManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.google.android.gms.location.FusedLocationProviderClient
import com.personaltrack.data.settings.MapMode
import com.personaltrack.map.CurrentPositionLayer
import com.personaltrack.map.HillshadeRenderer
import com.personaltrack.map.TrackRenderer
import com.personaltrack.recording.RecordingSnapshot
import com.personaltrack.recording.RecordingStatus
import com.personaltrack.ui.common.TrackMapState
import com.personaltrack.ui.common.rememberWaypointTapEffect
import com.personaltrack.ui.theme.LocalAppDarkTheme
import com.personaltrack.ui.theme.LocationPuckDark
import com.personaltrack.ui.theme.LocationPuckLight
import com.personaltrack.ui.theme.SlateSurfaceDark
import com.personaltrack.ui.theme.SlateSurfaceLight
import com.personaltrack.ui.theme.toMapLibreHex
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng

/** Fallback camera when nothing is displayed yet: roughly the center of continental Europe. */
internal val EUROPE_FALLBACK = LatLng(50.0, 10.0)
internal const val EUROPE_FALLBACK_ZOOM = 3.5

/** Zoom applied when centering the camera on the user's own position. */
internal const val CENTER_ON_ME_ZOOM = 15.0

/** Hillshade is on whenever 3D is enabled, or the base map mode is TERRAIN. */
internal fun GlobalMapUiState.hillshadeActive(): Boolean = map3dEnabled || mapMode == MapMode.TERRAIN

@Composable
internal fun GlobalHillshadeEffect(
    trackMapState: TrackMapState,
    uiState: GlobalMapUiState,
) {
    val style by trackMapState.styleState
    val darkTheme = LocalAppDarkTheme.current
    val hillshadeActive = uiState.hillshadeActive()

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
}

@Composable
internal fun GlobalPuckEffect(
    trackMapState: TrackMapState,
    recordingSnapshot: RecordingSnapshot,
    fusedClient: FusedLocationProviderClient,
) {
    val style by trackMapState.styleState
    val context = LocalContext.current
    val darkTheme = LocalAppDarkTheme.current
    val currentPositionColor = if (darkTheme) LocationPuckDark.toMapLibreHex() else LocationPuckLight.toMapLibreHex()
    val currentPositionStrokeColor = if (darkTheme) SlateSurfaceDark.toMapLibreHex() else SlateSurfaceLight.toMapLibreHex()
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
}

@Composable
internal fun GlobalWaypointEffects(
    trackMapState: TrackMapState,
    uiState: GlobalMapUiState,
    onWaypointTap: (List<Long>) -> Unit,
) {
    val style by trackMapState.styleState
    val map by trackMapState.mapState
    val context = LocalContext.current
    val tapTolerancePx = with(LocalDensity.current) { WaypointTap.TAP_TOLERANCE_DP.dp.toPx() }
    val currentShowWaypoints = rememberUpdatedState(uiState.showWaypoints)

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
    ) { ids -> onWaypointTap(ids) }
}

@Composable
internal fun GlobalCameraFitEffect(
    trackMapState: TrackMapState,
    uiState: GlobalMapUiState,
) {
    val map by trackMapState.mapState
    val style by trackMapState.styleState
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
}
