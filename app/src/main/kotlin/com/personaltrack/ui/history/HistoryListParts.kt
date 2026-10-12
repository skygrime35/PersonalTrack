package com.personaltrack.ui.history

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CallMerge
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.personaltrack.R
import com.personaltrack.data.db.TripEntity
import com.personaltrack.data.trips.TripNaming
import com.personaltrack.ui.common.rememberMeasureFormatter

@Composable
internal fun HistoryHeader(
    selectionActive: Boolean,
    selectedCount: Int,
    onCancelSelection: () -> Unit,
    onMergeClick: () -> Unit,
    onDeleteClick: () -> Unit,
    onBack: () -> Unit,
    onImportClick: () -> Unit,
) {
    if (selectionActive) {
        SelectionTopBar(
            count = selectedCount,
            onCancel = onCancelSelection,
            onMergeClick = onMergeClick,
            onDeleteClick = onDeleteClick,
        )
    } else {
        HistoryListTopBar(onBack = onBack, onImportClick = onImportClick)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HistoryListTopBar(
    onBack: () -> Unit,
    onImportClick: () -> Unit,
) {
    TopAppBar(
        title = { Text(stringResource(R.string.history_title)) },
        navigationIcon = {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.history_back))
            }
        },
        actions = {
            TextButton(onClick = onImportClick) {
                Icon(Icons.Filled.FileUpload, contentDescription = null)
                Spacer(Modifier.width(4.dp))
                Text(stringResource(R.string.history_import_gpx))
            }
        },
    )
}

@Composable
internal fun HistoryEmptyState() {
    Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
        Text(
            text = stringResource(R.string.history_empty),
            style = MaterialTheme.typography.bodyLarge,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
internal fun HistoryTripList(
    trips: List<TripEntity>,
    recordingTrip: TripEntity?,
    recordingDistanceMeters: Double,
    recordingElapsedMillis: Long,
    selectedIds: Set<Long>,
    selectionActive: Boolean,
    onOpenRecord: () -> Unit,
    onTripClick: (Long) -> Unit,
    onTripLongClick: (Long) -> Unit,
) {
    LazyColumn(
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (recordingTrip != null) {
            item(key = "recording") {
                RecordingNowCard(
                    trip = recordingTrip,
                    distanceMeters = recordingDistanceMeters,
                    elapsedMillis = recordingElapsedMillis,
                    onClick = onOpenRecord,
                )
            }
        }
        items(trips, key = { it.id }) { trip ->
            TripListItem(
                trip = trip,
                selected = trip.id in selectedIds,
                selectionActive = selectionActive,
                onClick = onTripClick,
                onLongClick = onTripLongClick,
            )
        }
    }
}

@Composable
internal fun DeleteSelectedDialog(
    count: Int,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                pluralStringResource(
                    R.plurals.history_delete_selected_dialog_title,
                    count,
                    count,
                ),
            )
        },
        text = { Text(stringResource(R.string.history_delete_selected_dialog_text)) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(stringResource(R.string.history_delete)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.history_cancel)) } },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SelectionTopBar(
    count: Int,
    onCancel: () -> Unit,
    onMergeClick: () -> Unit,
    onDeleteClick: () -> Unit,
) {
    TopAppBar(
        title = { Text(pluralStringResource(R.plurals.history_selected_count, count, count)) },
        navigationIcon = {
            IconButton(onClick = onCancel) {
                Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.history_selection_cancel))
            }
        },
        actions = {
            IconButton(onClick = onMergeClick, enabled = count >= 2) {
                Icon(Icons.Filled.CallMerge, contentDescription = stringResource(R.string.history_merge))
            }
            IconButton(onClick = onDeleteClick) {
                Icon(Icons.Filled.Delete, contentDescription = stringResource(R.string.history_delete))
            }
        },
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun TripListItem(
    trip: TripEntity,
    selected: Boolean,
    selectionActive: Boolean,
    onClick: (Long) -> Unit,
    onLongClick: (Long) -> Unit,
) {
    val fmt = rememberMeasureFormatter()
    Card(
        modifier =
            Modifier.fillMaxWidth().combinedClickable(onClick = { onClick(trip.id) }, onLongClick = { onLongClick(trip.id) }),
        colors =
            if (selected) {
                CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)
            } else {
                CardDefaults.cardColors()
            },
    ) {
        Row(
            modifier =
                Modifier.padding(16.dp).semantics(mergeDescendants = true) {
                    if (selectionActive) this.selected = selected
                },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (selectionActive) {
                Icon(
                    imageVector = if (selected) Icons.Filled.CheckCircle else Icons.Outlined.RadioButtonUnchecked,
                    contentDescription = null,
                    tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.width(12.dp))
            }
            Column {
                Text(trip.name ?: TripNaming.defaultName(trip.startTs), style = MaterialTheme.typography.titleMedium)
                Text(
                    text = TripNaming.defaultName(trip.startTs),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.padding(top = 4.dp))
                Text(
                    text = "${fmt.distance(trip.distanceMeters)} · ${fmt.duration((trip.endTs ?: trip.startTs) - trip.startTs)}",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }
}

/**
 * Live card for the trip currently RECORDING (feature: in-progress recordings surfaced in
 * History): no long-press, no selection checkbox even while selection mode is active elsewhere —
 * this trip is never a selection candidate, only a shortcut back to the Record screen.
 */
@Composable
internal fun RecordingNowCard(
    trip: TripEntity,
    distanceMeters: Double,
    elapsedMillis: Long,
    onClick: () -> Unit,
) {
    val fmt = rememberMeasureFormatter()
    Card(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer),
    ) {
        Row(modifier = Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier =
                    Modifier.size(10.dp)
                        .background(MaterialTheme.colorScheme.error, CircleShape),
            )
            Spacer(Modifier.width(12.dp))
            Column {
                Text(
                    text = stringResource(R.string.history_recording_now),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                )
                Text(
                    text = trip.name ?: TripNaming.defaultName(trip.startTs),
                    style = MaterialTheme.typography.titleMedium,
                )
                Spacer(Modifier.padding(top = 4.dp))
                Text(
                    text = "${fmt.distance(distanceMeters)} · ${fmt.duration(elapsedMillis)}",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }
}
