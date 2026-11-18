package com.personaltrack.ui.map
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.google.android.gms.location.LocationServices
import com.personaltrack.data.AppContainer
import com.personaltrack.data.settings.SettingsRepository
import com.personaltrack.map.TrackMap
import com.personaltrack.recording.RecordingStatus
import com.personaltrack.ui.common.MapActionsMenu
import com.personaltrack.ui.common.WaypointSelectionSaver
import com.personaltrack.ui.common.rememberFeedbackHintState
import com.personaltrack.ui.common.rememberTrackMapState
import com.personaltrack.ui.offline.CameraIdleBoundsEffect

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
    val uiStateState = viewModel.uiState.collectAsStateWithLifecycle()
    val uiState by uiStateState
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

    val trackMapState = rememberTrackMapState()
    val dialogs = remember { GlobalFilterDialogState() }
    var selectedWaypointIds by rememberSaveable(stateSaver = WaypointSelectionSaver) { mutableStateOf<List<Long>?>(null) }
    // `by`, not `=`: see TrackMapState's doc — read at click time through the State object, never frozen.
    val map by trackMapState.mapState
    val centering =
        remember { MapCentering(context, scope, fusedClient, snackbarHostState, viewModel, { map }, { recordingSnapshot }) }

    Box(Modifier.fillMaxSize()) {
        TrackMap(
            modifier = Modifier.fillMaxSize(),
            mapMode = uiState.mapMode,
            // See TrackMap's onStyleLoading doc: a mode switch invalidates the old Style the instant
            // the reload starts, well before a new one is ready — every effect already guards
            // on `style == null`, so dropping the stale reference here is what keeps them from
            // racing to mutate a style MapLibre has already superseded.
            onStyleLoading = trackMapState.onStyleLoading,
            onMapReady = trackMapState.onMapReady,
        )

        // Effect order matters: the hillshade layer is added/removed before the track layers, which
        // must stay on top of it (see GlobalHillshadeEffect).
        GlobalHillshadeEffect(trackMapState, uiState)
        val gradient = rememberGlobalGradientData(uiState)
        GlobalTrackRenderEffect(trackMapState, uiState, tracesAboveRoads, uiState.hillshadeActive(), gradient)
        GlobalPuckEffect(trackMapState, recordingSnapshot, fusedClient)
        GlobalWaypointEffects(trackMapState, uiState) { ids -> selectedWaypointIds = ids }
        GlobalCameraFitEffect(trackMapState, uiState)
        // Levels of detail (LevelOfDetail): the lines refine for the area in view once the camera rests.
        CameraIdleBoundsEffect(map) { b ->
            map?.let { viewModel.onCameraIdle(MapViewport(it.cameraPosition.zoom, GeoBox(b.minLat, b.minLon, b.maxLat, b.maxLon))) }
        }

        GlobalMapTopBar(uiState, completedTrips, mapHudSummary, hudMetrics, recordingSnapshot, onOpenStats) {
            dialogs.showFilterDialog = true
        }
        GlobalMapStateOverlay(uiState, onResetFilter = viewModel::resetDisplayFilter)

        MapActionsMenu(
            modifier = Modifier.fillMaxSize(),
            fabModifier =
                Modifier.windowInsetsPadding(WindowInsets.safeDrawing).padding(start = 12.dp, end = 12.dp, bottom = 8.dp),
            items = rememberGlobalMapActionItems(uiStateState, trackMapState, viewModel, feedbackHints, centering),
        )
        GlobalMapLegend(uiState, gradient, legendShowUnits)
        GlobalMapMessageHosts(snackbarHostState, feedbackHints)
    }

    val recordingActive = recordingSnapshot.status == RecordingStatus.RECORDING
    GlobalMapDialogs(dialogs, uiState, completedTrips, recordingActive, container, selectedWaypointIds, viewModel::setDisplayFilter) {
        selectedWaypointIds = null
    }
}
