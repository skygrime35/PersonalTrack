package com.personaltrack.ui.record

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.personaltrack.R

/**
 * Opened by [RecordScreen]'s trip-name button (replaces the former always-visible Stop button — see
 * that composable's top row): lets the user rename the trip currently recording/resumed, and carries
 * the "Stop recording" action, which used to live on its own button, as this dialog's single
 * (danger-styled) button. [onStopRecording] must reproduce the former Stop button's behavior exactly
 * (same `onStop`, no added confirmation — the pre-existing button had none either).
 *
 * No separate "Save name" / "Cancel" pair: the trailing check icon inside the field explicitly
 * validates the typed name without closing the dialog (so Stop is still reachable right after), and
 * [onDismissRequest]-triggered closes (back press, tap outside) save it too, whenever it is non-blank
 * and actually changed — [saveIfChanged] is the single place that decides "is this worth a write" for
 * both paths. [RecordViewModel.renameTrip] is still the final authority on "non-blank" (it trims and
 * refuses an all-blank name on its own), this is purely a no-op-write optimization.
 */
@Composable
fun TripNameDialog(
    tripName: String,
    onDismiss: () -> Unit,
    onSaveName: (String) -> Unit,
    onStopRecording: () -> Unit,
) {
    var text by rememberSaveable { mutableStateOf(tripName) }

    fun saveIfChanged() {
        val trimmed = text.trim()
        if (trimmed.isNotEmpty() && trimmed != tripName) onSaveName(trimmed)
    }

    AlertDialog(
        onDismissRequest = {
            saveIfChanged()
            onDismiss()
        },
        title = { Text(stringResource(R.string.record_trip_dialog_title)) },
        text = {
            val saveDesc = stringResource(R.string.record_trip_dialog_save_name)
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                label = { Text(stringResource(R.string.record_trip_dialog_name_label)) },
                singleLine = true,
                trailingIcon = {
                    IconButton(onClick = {
                        saveIfChanged()
                        onDismiss()
                    }) {
                        Icon(Icons.Filled.Check, contentDescription = saveDesc)
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            Button(
                onClick = {
                    saveIfChanged()
                    onStopRecording()
                },
                colors =
                    ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
            ) {
                Text(stringResource(R.string.record_trip_dialog_stop))
            }
        },
    )
}
