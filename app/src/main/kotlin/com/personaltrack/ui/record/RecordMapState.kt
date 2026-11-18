package com.personaltrack.ui.record

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.personaltrack.core.HudMetric
import com.personaltrack.data.AppContainer
import com.personaltrack.data.db.TrackPointEntity
import com.personaltrack.data.db.WaypointEntity
import com.personaltrack.data.settings.DirectionDisplay
import com.personaltrack.data.settings.HeatmapMode
import com.personaltrack.data.settings.MapMode
import com.personaltrack.data.settings.SettingsRepository
import com.personaltrack.map.AltitudeColorScale
import com.personaltrack.map.SpeedColorScale
import com.personaltrack.stats.TripSummary
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style

/** Live-map state of the RECORDING screen: the MapLibre handles plus the few values effects and overlays share. */
@Stable
internal class RecordMapState {
    var map by mutableStateOf<MapLibreMap?>(null)
    var style by mutableStateOf<Style?>(null)

    // Auto-follow is on by default; a manual pan/zoom (REASON_API_GESTURE) suspends it so the user's
    // framing isn't overridden by the next fix. The FAB re-enables it and snaps back to the last fix.
    var followEnabled by mutableStateOf(true)
    var speedBounds by mutableStateOf(SpeedColorScale.bounds(emptyList()))
    var altitudeBounds by mutableStateOf<AltitudeColorScale.Bounds?>(null)

    // Measured live so the Snackbar sits just above the actual action-row height instead of a
    // magic constant — important once large font scale or nav-bar insets grow that row.
    var actionsHeightPx by mutableIntStateOf(0)
}

/** Snapshot of every state the RECORDING content reads from [RecordViewModel] and the settings. */
internal class RecordLiveState(
    val points: List<TrackPointEntity>,
    val tracesAboveRoads: Boolean,
    val directionDisplay: DirectionDisplay,
    val mapMode: MapMode,
    val map3dEnabled: Boolean,
    val heatmapMode: HeatmapMode,
    val showWaypoints: Boolean,
    val waypoints: List<WaypointEntity>,
    val hudMetrics: List<HudMetric>,
    val legendShowUnits: Boolean,
    val liveSummary: TripSummary?,
)

@Composable
internal fun rememberRecordLiveState(
    viewModel: RecordViewModel,
    container: AppContainer,
): RecordLiveState {
    val points by viewModel.tripPoints.collectAsStateWithLifecycle()
    val tracesAboveRoads by container.settings.tracesAboveRoads.collectAsStateWithLifecycle(initialValue = true)
    val directionDisplay by container.settings.directionDisplay.collectAsStateWithLifecycle(initialValue = DirectionDisplay.OFF)
    val mapMode by viewModel.mapMode.collectAsStateWithLifecycle()
    val map3dEnabled by viewModel.map3dEnabled.collectAsStateWithLifecycle()
    val heatmapMode by viewModel.heatmapMode.collectAsStateWithLifecycle()
    val showWaypoints by viewModel.showWaypoints.collectAsStateWithLifecycle()
    val waypoints by viewModel.waypoints.collectAsStateWithLifecycle()
    val hudMetrics by viewModel.hudMetrics.collectAsStateWithLifecycle(initialValue = SettingsRepository.DEFAULT_HUD_METRICS)
    val legendShowUnits by viewModel.legendShowUnits.collectAsStateWithLifecycle(initialValue = true)
    val liveSummary by viewModel.liveSummary.collectAsStateWithLifecycle()
    return RecordLiveState(
        points, tracesAboveRoads, directionDisplay, mapMode, map3dEnabled, heatmapMode,
        showWaypoints, waypoints, hudMetrics, legendShowUnits, liveSummary,
    )
}
