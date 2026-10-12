package com.personaltrack.ui.map
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Button
import androidx.compose.material3.DateRangePicker
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDateRangePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.personaltrack.R
import com.personaltrack.data.AppContainer
import com.personaltrack.data.db.TripEntity
import com.personaltrack.ui.common.WaypointDetailSheet

/** Open/closed flags of the three stacked filter dialogs (custom range picker, filter chooser, trip chooser). */
@Stable
internal class GlobalFilterDialogState {
    var showCustomRangePicker by mutableStateOf(false)
    var showFilterDialog by mutableStateOf(false)
    var showChooseTripsDialog by mutableStateOf(false)
}

@Composable
internal fun GlobalMapDialogs(
    dialogs: GlobalFilterDialogState,
    uiState: GlobalMapUiState,
    completedTrips: List<TripEntity>,
    recordingActive: Boolean,
    container: AppContainer,
    selectedWaypointIds: List<Long>?,
    onSetFilter: (TripDisplayFilter) -> Unit,
    onDismissWaypoint: () -> Unit,
) {
    if (dialogs.showCustomRangePicker) {
        CustomRangePickerDialog(
            onDismiss = { dialogs.showCustomRangePicker = false },
            onConfirm = { fromTs, toTs ->
                onSetFilter(TripDisplayFilter.Period(PeriodFilter.Custom(fromTs, toTs)))
                dialogs.showCustomRangePicker = false
            },
        )
    }

    if (dialogs.showFilterDialog) {
        TripDisplayFilterDialog(
            current = uiState.displayFilter,
            recordingActive = recordingActive,
            onDismiss = { dialogs.showFilterDialog = false },
            onSelectPeriod = { period ->
                onSetFilter(TripDisplayFilter.Period(period))
                dialogs.showFilterDialog = false
            },
            onSelectCustomRange = {
                dialogs.showFilterDialog = false
                dialogs.showCustomRangePicker = true
            },
            onSelectActiveOnly = {
                onSetFilter(TripDisplayFilter.ActiveOnly)
                dialogs.showFilterDialog = false
            },
            onSelectChooseTrips = {
                dialogs.showFilterDialog = false
                dialogs.showChooseTripsDialog = true
            },
        )
    }

    if (dialogs.showChooseTripsDialog) {
        ChooseTripsDialog(
            trips = completedTrips,
            initiallySelected = (uiState.displayFilter as? TripDisplayFilter.Selection)?.tripIds ?: emptySet(),
            onDismiss = { dialogs.showChooseTripsDialog = false },
            onApplySingle = { id ->
                onSetFilter(TripDisplayFilter.Selection(setOf(id)))
                dialogs.showChooseTripsDialog = false
            },
            onApplyMulti = { ids ->
                onSetFilter(TripDisplayFilter.Selection(ids))
                dialogs.showChooseTripsDialog = false
            },
        )
    }

    selectedWaypointIds?.let { ids ->
        WaypointDetailSheet(waypointIds = ids, container = container, onDismiss = onDismissWaypoint)
    }
}

@Composable
internal fun EmptyOverlay(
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
