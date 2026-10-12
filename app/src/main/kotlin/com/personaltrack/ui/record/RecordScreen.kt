package com.personaltrack.ui.record

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.personaltrack.data.AppContainer
import com.personaltrack.recording.RecordingStatus
import com.personaltrack.ui.common.rememberFeedbackHintState

/**
 * Record tab (SPECS must-haves 5, 6): IDLE shows a big Start button plus the last trip summary;
 * RECORDING shows the live map with the growing track, a stats banner and Stop/Mark-point actions.
 * The first Start without location permission drives fine-then-background requests via
 * [RecordPermissionFlow]; a denial routes to the system app-settings screen.
 */
@Composable
fun RecordScreen(
    container: AppContainer,
    onOpenStats: (Long) -> Unit,
) {
    val context = LocalContext.current
    val viewModel: RecordViewModel =
        viewModel(factory = remember { RecordViewModelFactory(container, context.applicationContext) })

    val snapshot by viewModel.snapshot.collectAsStateWithLifecycle()
    val lastTripState = viewModel.lastCompletedTrip.collectAsStateWithLifecycle()
    val lastTrip by lastTripState
    val live = rememberRecordLiveState(viewModel, container)
    val currentTripName by viewModel.currentTripName.collectAsStateWithLifecycle()
    val resumableTrips by viewModel.resumableTrips.collectAsStateWithLifecycle()
    val feedbackHints = rememberFeedbackHintState(container.settings)

    val flags = rememberRecordFlags()
    val startFlow = rememberRecordStartFlow(viewModel, flags, lastTripState)
    RecordDialogs(
        flags,
        viewModel,
        snapshot,
        live.mapMode,
        lastTrip,
        resumableTrips,
        currentTripName,
        startFlow.beginPermissionFlow,
    )

    Box(Modifier.fillMaxSize()) {
        if (snapshot.status == RecordingStatus.RECORDING) {
            RecordingContent(
                container = container,
                snapshot = snapshot,
                live = live,
                feedbackHints = feedbackHints,
                tripName = currentTripName ?: "",
                onOpenTripNameDialog = { flags.showTripNameDialog = true },
                onMarkPoint = { flags.showMarkSheet = true },
                menuActions =
                    RecordMenuActions(viewModel::toggleWaypoints, viewModel::cycleMapMode, viewModel::cycleHeatmapMode),
                onOpenStats = onOpenStats,
            )
        } else {
            IdleContent(
                lastTrip = lastTrip,
                permissions = startFlow.permissions,
                onStart = startFlow.onStart,
                onResumeOther = { flags.showResumeOtherPicker = true },
            )
        }
    }
}
