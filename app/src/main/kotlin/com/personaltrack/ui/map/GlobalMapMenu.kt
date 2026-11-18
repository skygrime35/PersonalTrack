package com.personaltrack.ui.map
import android.content.Context
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Timeline
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.stateDescription
import androidx.lifecycle.viewmodel.compose.viewModel
import com.personaltrack.R
import com.personaltrack.map.TrackRenderer
import com.personaltrack.ui.common.FeedbackHintState
import com.personaltrack.ui.common.MapMenuItem
import com.personaltrack.ui.common.TrackMapState
import com.personaltrack.ui.common.heatmapModeHintRes
import com.personaltrack.ui.common.heatmapModeLabelRes
import com.personaltrack.ui.common.mapModeHintRes
import com.personaltrack.ui.common.mapModeLabelRes
import com.personaltrack.ui.common.nextHeatmapMode
import com.personaltrack.ui.common.nextMapMode
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.maps.MapLibreMap

/**
 * Items of the map FAB menu. The list is memoized, so every click handler reads the live uiState and map through
 * their State holders at invocation time instead of capturing the values the list was built with.
 */
@Composable
internal fun rememberGlobalMapActionItems(
    uiStateState: State<GlobalMapUiState>,
    trackMapState: TrackMapState,
    viewModel: GlobalMapViewModel,
    feedbackHints: FeedbackHintState,
    centering: MapCentering,
): List<MapMenuItem> {
    val uiState by uiStateState
    val context = LocalContext.current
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
    return remember(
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
            resetViewItem(resetViewLabel, uiStateState, trackMapState.mapState),
            waypointsItem(waypointsMenuLabel, waypointsStateDescription, uiStateState, viewModel, feedbackHints, context),
            mapModeItem(mapModeMenuLabel, currentMapModeLabel, uiStateState, viewModel, feedbackHints, context),
            trackModeItem(trackMenuLabel, currentModeLabel, uiStateState, viewModel, feedbackHints, context),
            MapMenuItem(icon = Icons.Filled.MyLocation, label = centerOnMeLabel, onClick = { centering.centerOnMe() }),
        )
    }
}

private fun resetViewItem(
    label: String,
    uiStateState: State<GlobalMapUiState>,
    mapState: State<MapLibreMap?>,
) = MapMenuItem(
    icon = Icons.Filled.RestartAlt,
    label = label,
    onClick = {
        // `mapState` is read at click time, so a map that finishes loading after this list was last built is never stale.
        val currentMap = mapState.value
        val allPoints = uiStateState.value.allPoints
        if (currentMap != null) {
            if (allPoints.isEmpty()) {
                val flat =
                    CameraPosition.Builder()
                        .target(EUROPE_FALLBACK)
                        .zoom(EUROPE_FALLBACK_ZOOM)
                        .bearing(0.0)
                        .tilt(0.0)
                        .build()
                currentMap.easeCamera(CameraUpdateFactory.newCameraPosition(flat))
            } else {
                TrackRenderer.cameraToBounds(currentMap, allPoints, bearing = 0.0, tilt = 0.0)
            }
        }
    },
)

private fun waypointsItem(
    label: String,
    stateDescription: String,
    uiStateState: State<GlobalMapUiState>,
    viewModel: GlobalMapViewModel,
    feedbackHints: FeedbackHintState,
    context: Context,
) = MapMenuItem(
    icon = if (uiStateState.value.showWaypoints) Icons.Filled.PushPin else Icons.Outlined.PushPin,
    label = label,
    stateDescription = stateDescription,
    onClick = {
        viewModel.toggleWaypoints()
        val hint =
            if (uiStateState.value.showWaypoints) {
                R.string.global_map_hint_waypoints_hidden
            } else {
                R.string.global_map_hint_waypoints_shown
            }
        feedbackHints.show(context.getString(hint))
    },
)

private fun mapModeItem(
    label: String,
    currentMapModeLabel: String,
    uiStateState: State<GlobalMapUiState>,
    viewModel: GlobalMapViewModel,
    feedbackHints: FeedbackHintState,
    context: Context,
) = MapMenuItem(
    icon = Icons.Filled.Map,
    label = label,
    stateDescription = currentMapModeLabel,
    onClick = {
        viewModel.cycleMapMode()
        feedbackHints.show(context.getString(mapModeHintRes(nextMapMode(uiStateState.value.mapMode))))
    },
)

private fun trackModeItem(
    label: String,
    currentModeLabel: String,
    uiStateState: State<GlobalMapUiState>,
    viewModel: GlobalMapViewModel,
    feedbackHints: FeedbackHintState,
    context: Context,
) = MapMenuItem(
    icon = Icons.Filled.Timeline,
    label = label,
    stateDescription = currentModeLabel,
    onClick = {
        viewModel.toggleHeatmapMode()
        feedbackHints.show(context.getString(heatmapModeHintRes(nextHeatmapMode(uiStateState.value.heatmapMode))))
    },
)
