package com.personaltrack.ui.record

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.EditLocation
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Timeline
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.personaltrack.R
import com.personaltrack.core.HudMetric
import com.personaltrack.data.settings.HeatmapMode
import com.personaltrack.data.settings.MapMode
import com.personaltrack.map.AltitudeColorScale
import com.personaltrack.map.SpeedColorScale
import com.personaltrack.map.TrackRenderer
import com.personaltrack.recording.RecordingSnapshot
import com.personaltrack.stats.TripSummary
import com.personaltrack.ui.common.AltitudeLegend
import com.personaltrack.ui.common.FeedbackHintHost
import com.personaltrack.ui.common.FeedbackHintState
import com.personaltrack.ui.common.MAP_CONTROL_HEIGHT
import com.personaltrack.ui.common.MapActionsMenu
import com.personaltrack.ui.common.MapMenuItem
import com.personaltrack.ui.common.RecordingIndicatorDot
import com.personaltrack.ui.common.SpeedLegend
import com.personaltrack.ui.common.StatsHud
import com.personaltrack.ui.common.heatmapModeHintRes
import com.personaltrack.ui.common.heatmapModeLabelRes
import com.personaltrack.ui.common.mapModeHintRes
import com.personaltrack.ui.common.mapModeLabelRes
import com.personaltrack.ui.common.nextHeatmapMode
import com.personaltrack.ui.common.nextMapMode

private const val SNACKBAR_GAP_DP = 16

// HUD (start) and the trip-name button (end) share one row so they always sit on the same
// baseline, at the same inset/padding/height (MAP_CONTROL_HEIGHT) — mirrors GlobalMapScreen's
// own HUD+filter-chip row. The HUD's own horizontalScroll (an owner-picked, unbounded metric
// count) is capped by weight(1f, fill = false) so a wide selection never grows under the
// trip-name button. That button replaces the former always-visible Stop button: it now opens
// [TripNameDialog], which carries Stop as its own (unchanged) danger action.
@Composable
internal fun BoxScope.RecordTopRow(
    liveSummary: TripSummary?,
    hudMetrics: List<HudMetric>,
    snapshot: RecordingSnapshot,
    tripName: String,
    onOpenTripNameDialog: () -> Unit,
    onOpenStats: (Long) -> Unit,
) {
    Row(
        modifier = Modifier.align(Alignment.TopStart).fillMaxWidth().statusBarsPadding().padding(12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(modifier = Modifier.weight(1f, fill = false)) {
            liveSummary?.let { summary ->
                StatsHud(
                    summary = summary,
                    metrics = hudMetrics,
                    // null, not snapshot.autoPaused: TripNameButton (end of this same row) already
                    // carries the recording/auto-paused dot on this screen — StatsHud's own dot (kept
                    // for GlobalMapScreen, which has no TripNameButton) would be a redundant second
                    // indicator here.
                    autoPaused = null,
                    onClick = { snapshot.tripId?.let(onOpenStats) },
                )
            }
        }
        TripNameButton(tripName = tripName, autoPaused = snapshot.autoPaused, onClick = onOpenTripNameDialog)
    }
}

/** Display strings of the map-actions menu, resolved once per composition. */
private data class RecordMenuLabels(
    val currentMapMode: String,
    val currentMode: String,
    val resetView: String,
    val waypoints: String,
    val waypointsShownDescription: String,
    val waypointsHiddenDescription: String,
    val waypointsShownHint: String,
    val waypointsHiddenHint: String,
    val mapModeMenu: String,
    val trackMenu: String,
    val centerOnMe: String,
)

@Composable
private fun rememberRecordMenuLabels(
    mapMode: MapMode,
    heatmapMode: HeatmapMode,
): RecordMenuLabels {
    val currentMapModeLabel = stringResource(mapModeLabelRes(mapMode))
    val currentModeLabel = stringResource(heatmapModeLabelRes(heatmapMode))
    return RecordMenuLabels(
        currentMapMode = currentMapModeLabel,
        currentMode = currentModeLabel,
        resetView = stringResource(R.string.map3d_reset_view),
        waypoints = stringResource(R.string.global_map_menu_waypoints),
        waypointsShownDescription = stringResource(R.string.global_map_state_waypoints_shown),
        waypointsHiddenDescription = stringResource(R.string.global_map_state_waypoints_hidden),
        waypointsShownHint = stringResource(R.string.global_map_hint_waypoints_shown),
        waypointsHiddenHint = stringResource(R.string.global_map_hint_waypoints_hidden),
        mapModeMenu = stringResource(R.string.global_map_menu_map_mode, currentMapModeLabel),
        trackMenu = stringResource(R.string.global_map_menu_track, currentModeLabel),
        centerOnMe = stringResource(R.string.global_map_center_on_me),
    )
}

/** Callbacks the map-actions menu items trigger on the view model. */
internal class RecordMenuActions(
    val onToggleWaypoints: () -> Unit,
    val onCycleMapMode: () -> Unit,
    val onCycleHeatmapMode: () -> Unit,
)

@Composable
internal fun RecordMapActionsMenu(
    state: RecordMapState,
    live: RecordLiveState,
    trackPoints: List<TrackRenderer.TrackPoint>,
    camera: RecordCameraActions,
    feedbackHints: FeedbackHintState,
    actions: RecordMenuActions,
) {
    val context = LocalContext.current
    val labels = rememberRecordMenuLabels(live.mapMode, live.heatmapMode)
    // Rebuilt only when one of these actually changes the menu's content (icon/label/state), not
    // on every recomposition — this list was previously reconstructed (5 items + closures) on
    // every single GPS fix (~1/s while recording).
    val items =
        remember(state.map, trackPoints, state.followEnabled, live.showWaypoints, live.mapMode, live.heatmapMode, labels) {
            listOf(
                MapMenuItem(icon = Icons.Filled.RestartAlt, label = labels.resetView, onClick = { camera.resetView() }),
                waypointsMenuItem(live.showWaypoints, labels, feedbackHints, actions.onToggleWaypoints),
                MapMenuItem(
                    icon = Icons.Filled.Map,
                    label = labels.mapModeMenu,
                    stateDescription = labels.currentMapMode,
                    onClick = {
                        actions.onCycleMapMode()
                        feedbackHints.show(context.getString(mapModeHintRes(nextMapMode(live.mapMode))))
                    },
                ),
                MapMenuItem(
                    icon = Icons.Filled.Timeline,
                    label = labels.trackMenu,
                    stateDescription = labels.currentMode,
                    onClick = {
                        actions.onCycleHeatmapMode()
                        feedbackHints.show(context.getString(heatmapModeHintRes(nextHeatmapMode(live.heatmapMode))))
                    },
                ),
                MapMenuItem(icon = Icons.Filled.MyLocation, label = labels.centerOnMe, onClick = { camera.recenterOnMe() }),
            )
        }
    MapActionsMenu(
        modifier = Modifier.fillMaxSize(),
        fabModifier =
            Modifier.windowInsetsPadding(WindowInsets.safeDrawing).padding(start = 12.dp, end = 12.dp, bottom = 8.dp),
        items = items,
    )
}

private fun waypointsMenuItem(
    showWaypoints: Boolean,
    labels: RecordMenuLabels,
    feedbackHints: FeedbackHintState,
    onToggleWaypoints: () -> Unit,
) = MapMenuItem(
    icon = if (showWaypoints) Icons.Filled.PushPin else Icons.Outlined.PushPin,
    label = labels.waypoints,
    stateDescription = if (showWaypoints) labels.waypointsShownDescription else labels.waypointsHiddenDescription,
    onClick = {
        onToggleWaypoints()
        feedbackHints.show(if (showWaypoints) labels.waypointsHiddenHint else labels.waypointsShownHint)
    },
)

// Legend (when present) and the mark-point action share this bottom-start row, both bottom-
// aligned within it so a taller RecordingActions column (its "waiting for fix" label) never
// shifts the legend's own baseline. `end` reserves exactly the MapActionsMenu FAB's own
// corner footprint (its 12.dp margin + MAP_CONTROL_HEIGHT + the 12.dp gap before it) so
// this row never runs under the FAB, even when fully expanded.
@Composable
internal fun BoxScope.RecordLegendAndActions(
    state: RecordMapState,
    heatmapMode: HeatmapMode,
    legendShowUnits: Boolean,
    hasFix: Boolean,
    onMarkPoint: () -> Unit,
) {
    Box(
        modifier =
            Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(start = 12.dp, end = 12.dp + MAP_CONTROL_HEIGHT + 12.dp, bottom = 8.dp)
                .onGloballyPositioned { state.actionsHeightPx = it.size.height },
    ) {
        RecordLegend(heatmapMode, state.speedBounds, state.altitudeBounds, legendShowUnits)
        RecordingActions(hasFix = hasFix, onMarkPoint = onMarkPoint, modifier = Modifier.align(Alignment.BottomEnd))
    }
}

@Composable
private fun BoxScope.RecordLegend(
    heatmapMode: HeatmapMode,
    speedBounds: SpeedColorScale.Bounds,
    altitudeBounds: AltitudeColorScale.Bounds?,
    legendShowUnits: Boolean,
) {
    if (heatmapMode == HeatmapMode.SPEED) {
        SpeedLegend(bounds = speedBounds, showUnits = legendShowUnits, modifier = Modifier.align(Alignment.BottomStart))
    } else if (heatmapMode == HeatmapMode.ALTITUDE) {
        if (altitudeBounds != null) {
            AltitudeLegend(
                bounds = altitudeBounds,
                showUnits = legendShowUnits,
                modifier = Modifier.align(Alignment.BottomStart),
            )
        } else {
            Surface(
                modifier = Modifier.align(Alignment.BottomStart),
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
}

// Single shared anchor for both bottom-center overlays — previously each computed its own
// offset independently (measured actions height + gap vs. a fixed 96.dp guess), which could
// overlap at large font scale once the measured offset grew past the fixed one. Stacking them
// in one Column keeps them mutually exclusive of overlap regardless of either's real size.
@Composable
internal fun BoxScope.RecordBottomOverlays(
    state: RecordMapState,
    snackbarHostState: SnackbarHostState,
    feedbackHints: FeedbackHintState,
) {
    val bottomOverlayAnchor = with(LocalDensity.current) { state.actionsHeightPx.toDp() } + SNACKBAR_GAP_DP.dp
    Column(
        modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = bottomOverlayAnchor),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(SNACKBAR_GAP_DP.dp),
    ) {
        SnackbarHost(hostState = snackbarHostState) { data -> Snackbar(data) }
        FeedbackHintHost(state = feedbackHints)
    }
}

@Composable
private fun RecordingActions(
    hasFix: Boolean,
    onMarkPoint: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        if (!hasFix) {
            // Width-capped (wraps rather than growing sideways): this column sits bottom-end in the
            // same row as the legend (see the Box above) — an unbounded single line here could, on a
            // long translation, widen this column enough to crowd a SPEED/ALTITUDE legend shown at
            // the same time on a narrow screen.
            Text(
                stringResource(R.string.record_waiting_for_fix),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.widthIn(max = 88.dp).padding(bottom = 4.dp),
            )
        }
        FilledTonalIconButton(onClick = onMarkPoint, enabled = hasFix, modifier = Modifier.size(MAP_CONTROL_HEIGHT)) {
            Icon(Icons.Filled.EditLocation, contentDescription = stringResource(R.string.record_mark_point))
        }
    }
}

/**
 * Replaces the former always-visible Stop button (top row, end): opens [TripNameDialog] on tap,
 * where Stop now lives. Same footprint/style as [GlobalMapScreen][com.personaltrack.ui.map.GlobalMapScreen]'s
 * period-filter chip — opaque `surface` background (instead of a near-transparent default), 4.dp
 * elevation so it reads over every base map including SATELLITE, [MAP_CONTROL_HEIGHT] tall, capped
 * width with a single truncated+ellipsized line so a long trip name never grows past the HUD.
 *
 * Carries a small REC indicator ([RecordingIndicatorDot]) to the right of the name, inside the same
 * frame: blinking red while actively recording, a fixed (non-blinking) outline-colored dot while
 * [autoPaused] — this composable is only ever shown while [snapshot's status][RecordingSnapshot.status]
 * is RECORDING (see [RecordingContent]'s IDLE/RECORDING split), so [autoPaused] alone decides which.
 */
@Composable
private fun TripNameButton(
    tripName: String,
    autoPaused: Boolean,
    onClick: () -> Unit,
) {
    val statusDescription =
        stringResource(if (autoPaused) R.string.record_paused_indicator else R.string.record_recording_indicator)
    val contentDescription = stringResource(R.string.record_trip_name_button_desc, tripName) + " $statusDescription."
    Surface(
        onClick = onClick,
        modifier =
            Modifier
                .height(MAP_CONTROL_HEIGHT)
                .widthIn(max = 160.dp)
                .semantics { this.contentDescription = contentDescription },
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surface,
        shadowElevation = 4.dp,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                tripName,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.weight(1f, fill = false),
            )
            Spacer(Modifier.width(6.dp))
            RecordingIndicatorDot(autoPaused = autoPaused)
        }
    }
}
