package com.personaltrack.ui.record

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.google.android.gms.location.LocationServices
import com.personaltrack.R
import com.personaltrack.data.AppContainer
import com.personaltrack.data.settings.MapMode
import com.personaltrack.map.TrackMap
import com.personaltrack.map.toTrackPoint
import com.personaltrack.recording.RecordingSnapshot
import com.personaltrack.ui.common.FeedbackHintState
import com.personaltrack.ui.common.WaypointDetailSheet
import org.maplibre.android.maps.MapLibreMap

private val SelectedWaypointIdsSaver: Saver<List<Long>?, Any> =
    listSaver(
        save = { it ?: emptyList() },
        restore = { it.takeIf { ids -> ids.isNotEmpty() } },
    )

@Composable
internal fun RecordingContent(
    container: AppContainer,
    snapshot: RecordingSnapshot,
    live: RecordLiveState,
    feedbackHints: FeedbackHintState,
    tripName: String,
    onOpenTripNameDialog: () -> Unit,
    onMarkPoint: () -> Unit,
    menuActions: RecordMenuActions,
    onOpenStats: (Long) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val fusedClient = remember { LocationServices.getFusedLocationProviderClient(context) }
    val snackbarHostState = remember { SnackbarHostState() }
    val state = remember { RecordMapState() }
    var selectedWaypointIds by rememberSaveable(stateSaver = SelectedWaypointIdsSaver) { mutableStateOf<List<Long>?>(null) }
    // recenterOnMe()/resetView() are captured into MapActionsMenu's `items`, which is memoized on keys
    // that deliberately don't include every GPS fix — reading through this indirection keeps both
    // seeing the truly latest fix even when the item list itself wasn't rebuilt for it.
    val currentSnapshot = rememberUpdatedState(snapshot)

    // Single conversion shared by the trip track, camera bounds, and SPEED/ALTITUDE computation —
    // mirrors GlobalMapViewModel's own TrackPointEntity -> TrackRenderer.TrackPoint mapping.
    val trackPoints = remember(live.points) { live.points.map { it.toTrackPoint() } }

    // Hillshade is on whenever 3D relief is enabled, or the base map mode is TERRAIN (relief at a
    // flat camera — see MapMode's doc): both drive the exact same DEM layer, so they're ORed here.
    // Deliberately never drives the camera (owner's decision, see AGENTS.md) — it is a pure hillshade
    // switch, the live auto-follow camera is completely untouched by it.
    val hillshadeActive = live.map3dEnabled || live.mapMode == MapMode.TERRAIN
    val camera =
        RecordCameraActions(context, scope, snackbarHostState, fusedClient, feedbackHints, state, currentSnapshot, trackPoints)

    Box(Modifier.fillMaxSize()) {
        RecordTrackMap(state, live.mapMode, feedbackHints)
        RecordMapEffects(state, live, trackPoints, snapshot, hillshadeActive) { selectedWaypointIds = it }
        RecordTopRow(live.liveSummary, live.hudMetrics, snapshot, tripName, onOpenTripNameDialog, onOpenStats)
        RecordMapActionsMenu(state, live, trackPoints, camera, feedbackHints, menuActions)
        RecordLegendAndActions(
            state = state,
            heatmapMode = live.heatmapMode,
            legendShowUnits = live.legendShowUnits,
            hasFix = snapshot.lastLat != null && snapshot.lastLon != null,
            onMarkPoint = onMarkPoint,
        )
        RecordBottomOverlays(state, snackbarHostState, feedbackHints)
    }

    selectedWaypointIds?.let { ids ->
        WaypointDetailSheet(waypointIds = ids, container = container, onDismiss = { selectedWaypointIds = null })
    }
}

@Composable
private fun RecordTrackMap(
    state: RecordMapState,
    mapMode: MapMode,
    feedbackHints: FeedbackHintState,
) {
    val context = LocalContext.current
    TrackMap(
        modifier = Modifier.fillMaxSize(),
        mapMode = mapMode,
        // See TrackMap's onStyleLoading doc: drops the stale Style before a mode-triggered
        // reload starts so the track effect (already `style?.let { }` guarded) doesn't
        // race to mutate an instance MapLibre has already superseded.
        onStyleLoading = { state.style = null },
        onMapReady = { readyMap, readyStyle ->
            state.map = readyMap
            state.style = readyStyle
            readyMap.addOnCameraMoveStartedListener { reason ->
                if (reason == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE && state.followEnabled) {
                    state.followEnabled = false
                    feedbackHints.show(context.getString(R.string.record_hint_follow_paused))
                }
            }
        },
    )
}
