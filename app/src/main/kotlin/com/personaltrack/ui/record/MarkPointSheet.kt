package com.personaltrack.ui.record

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import coil.compose.rememberAsyncImagePainter
import com.personaltrack.R

/**
 * "Mark point" bottom sheet: name, note, optional photo (system camera via [WaypointPhoto]/FileProvider).
 * [hasFix] gates both the photo/save actions and surfaces the "no GPS fix yet" explanation required by
 * SPECS must-have 6.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MarkPointSheet(
    hasFix: Boolean,
    onDismiss: () -> Unit,
    onPreparePhotoCapture: () -> WaypointPhoto.Capture,
    onSave: (name: String, note: String, photoRelativePath: String?) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var name by rememberSaveable { mutableStateOf("") }
    var note by rememberSaveable { mutableStateOf("") }
    var pendingCapture by remember { mutableStateOf<WaypointPhoto.Capture?>(null) }
    var photoTaken by rememberSaveable { mutableStateOf(false) }

    val takePicture =
        rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { success ->
            photoTaken = success
        }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            Modifier
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            Text(stringResource(R.string.record_mark_title), style = MaterialTheme.typography.titleLarge)
            if (!hasFix) {
                Text(
                    stringResource(R.string.record_mark_no_fix),
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text(stringResource(R.string.record_mark_name_label)) },
                singleLine = true,
                enabled = hasFix,
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
            )
            OutlinedTextField(
                value = note,
                onValueChange = { note = it },
                label = { Text(stringResource(R.string.record_mark_note_label)) },
                minLines = 2,
                enabled = hasFix,
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            )
            Button(
                onClick = {
                    val capture = onPreparePhotoCapture()
                    pendingCapture = capture
                    takePicture.launch(capture.uri)
                },
                enabled = hasFix,
                modifier = Modifier.padding(top = 12.dp),
            ) {
                Text(
                    stringResource(
                        if (photoTaken) R.string.record_mark_retake_photo else R.string.record_mark_take_photo,
                    ),
                )
            }
            val capture = pendingCapture
            if (photoTaken && capture != null) {
                Image(
                    painter = rememberAsyncImagePainter(capture.uri),
                    contentDescription = stringResource(R.string.record_mark_photo_preview_desc),
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxWidth().height(160.dp).padding(top = 8.dp),
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 8.dp),
                horizontalArrangement = Arrangement.End,
            ) {
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.record_mark_cancel)) }
                Button(
                    onClick = {
                        onSave(name.trim(), note.trim(), pendingCapture?.relativePath.takeIf { photoTaken })
                    },
                    enabled = hasFix && name.isNotBlank(),
                    modifier = Modifier.padding(start = 8.dp),
                ) {
                    Text(stringResource(R.string.record_mark_save))
                }
            }
        }
    }
}
