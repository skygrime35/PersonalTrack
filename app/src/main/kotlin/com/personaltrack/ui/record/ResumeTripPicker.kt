package com.personaltrack.ui.record

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.personaltrack.R
import com.personaltrack.data.db.TripEntity
import com.personaltrack.data.trips.TripNaming
import com.personaltrack.ui.common.rememberMeasureFormatter

/**
 * Opened from [RecordScreen]'s resume-last-trip dialog ("Resume another trip…") and, when there is
 * no last completed trip to prime that dialog with, straight from the Idle screen: lists every
 * completed trip, newest first (mirrors [RecordViewModel.resumableTrips]'s own source query), so the
 * user can reopen any of them — not just the most recent one [ResumeTripDialog][RecordScreen] offers
 * by default. Selecting a row hands its id to [onSelect], which reuses the exact same
 * [com.personaltrack.recording.RecordingController.resume] call the last-trip dialog already makes:
 * that mechanism was always generic over an arbitrary trip id, never limited to "the last trip".
 */
@Composable
fun ResumeTripPicker(
    trips: List<TripEntity>,
    onSelect: (Long) -> Unit,
    onDismiss: () -> Unit,
) {
    val fmt = rememberMeasureFormatter()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.record_resume_picker_title)) },
        text = {
            if (trips.isEmpty()) {
                Text(stringResource(R.string.record_resume_picker_empty))
            } else {
                LazyColumn(
                    modifier = Modifier.heightIn(max = 400.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(trips, key = { it.id }) { trip ->
                        ResumeTripRow(
                            trip = trip,
                            distance = fmt.distance(trip.distanceMeters),
                            onClick = { onSelect(trip.id) },
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.record_mark_cancel)) }
        },
    )
}

@Composable
private fun ResumeTripRow(
    trip: TripEntity,
    distance: String,
    onClick: () -> Unit,
) {
    Card(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
    ) {
        Column(Modifier.padding(12.dp)) {
            Text(trip.name ?: TripNaming.defaultName(trip.startTs), style = MaterialTheme.typography.titleSmall)
            Text(
                text = "${TripNaming.defaultName(trip.startTs)} · $distance",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
