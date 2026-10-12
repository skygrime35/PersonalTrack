package com.personaltrack.ui.common

import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.personaltrack.R
import com.personaltrack.data.db.WaypointEntity
import com.personaltrack.data.db.WaypointMediaType
import com.personaltrack.data.settings.MapMode
import com.personaltrack.ui.record.WaypointCapture

@Composable
internal fun SheetViewContent(
    state: WaypointSheetState,
    currentWaypoint: WaypointEntity,
) {
    val hasMultiple = state.currentIds.size > 1
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        if (hasMultiple) {
            IconButton(onClick = { state.currentIndex-- }, enabled = state.currentIndex > 0) {
                Icon(
                    Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                    contentDescription = stringResource(R.string.waypoint_sheet_previous),
                )
            }
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                currentWaypoint.name.ifBlank { stringResource(R.string.waypoint_sheet_untitled) },
                style = MaterialTheme.typography.titleLarge,
            )
            if (hasMultiple) {
                Text(
                    stringResource(R.string.waypoint_sheet_counter, state.currentIndex + 1, state.currentIds.size),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        IconButton(onClick = state::enterEditMode) {
            Icon(Icons.Filled.Edit, contentDescription = stringResource(R.string.waypoint_sheet_edit))
        }
        IconButton(onClick = { state.showDeleteDialog = true }) {
            Icon(Icons.Filled.Delete, contentDescription = stringResource(R.string.waypoint_sheet_delete))
        }
        if (hasMultiple) {
            IconButton(
                onClick = { state.currentIndex++ },
                enabled = state.currentIndex < state.currentIds.size - 1,
            ) {
                Icon(
                    Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = stringResource(R.string.waypoint_sheet_next),
                )
            }
        }
    }
    Text(
        formatWaypointDateTime(currentWaypoint.ts, rememberAppLocale()),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 4.dp),
    )
    Text(
        stringResource(R.string.waypoint_coordinates, currentWaypoint.lat, currentWaypoint.lon),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 2.dp),
    )
    if (currentWaypoint.note.isNotBlank()) {
        Text(
            currentWaypoint.note,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(top = 8.dp, bottom = 8.dp),
        )
    }
    state.media.forEach { item ->
        MediaItem(item, onOpen = { state.viewerTarget = ViewerTarget(item.type, item.path) })
    }
}

@Composable
internal fun SheetEditContent(
    state: WaypointSheetState,
    mapMode: MapMode,
    launchTakePicture: (Uri) -> Unit,
    launchCaptureVideo: (Uri) -> Unit,
    launchPickFromGallery: () -> Unit,
) {
    SheetEditFields(state)
    SheetEditableMediaList(state)
    SheetAddMediaButtons(state, launchTakePicture, launchCaptureVideo, launchPickFromGallery)
    SheetAdvancedAndActions(state, mapMode)
}

@Composable
private fun SheetEditFields(state: WaypointSheetState) {
    OutlinedTextField(
        value = state.editName,
        onValueChange = { state.editName = it },
        label = { Text(stringResource(R.string.waypoint_sheet_name_label)) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
    )
    OutlinedTextField(
        value = state.editNote,
        onValueChange = { state.editNote = it },
        label = { Text(stringResource(R.string.waypoint_sheet_note_label)) },
        minLines = 2,
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
    )
    WaypointStyleButton(
        colorHex = state.editColorHex,
        shape = state.editShape,
        emoji = state.editEmoji,
        onChange = { newColorHex, newShape, newEmoji ->
            state.editColorHex = newColorHex
            state.editShape = newShape
            state.editEmoji = newEmoji
        },
    )
}

@Composable
private fun SheetEditableMediaList(state: WaypointSheetState) {
    val context = LocalContext.current
    state.existingEdits.forEachIndexed { index, edit ->
        if (!edit.removed) {
            EditableMediaRow(
                type = edit.original.type,
                path = edit.original.path,
                title = edit.title,
                description = edit.description,
                onOpen = { state.viewerTarget = ViewerTarget(edit.original.type, edit.original.path) },
                onTitleChange = { value ->
                    state.existingEdits = state.existingEdits.mapIndexed { i, e -> if (i == index) e.copy(title = value) else e }
                },
                onDescriptionChange = { value ->
                    state.existingEdits = state.existingEdits.mapIndexed { i, e -> if (i == index) e.copy(description = value) else e }
                },
                onRemove = {
                    state.existingEdits = state.existingEdits.mapIndexed { i, e -> if (i == index) e.copy(removed = true) else e }
                },
            )
        }
    }
    state.newDrafts.forEachIndexed { index, draft ->
        EditableMediaRow(
            type = draft.type,
            path = draft.relativePath,
            title = draft.title,
            description = draft.description,
            onOpen = { state.viewerTarget = ViewerTarget(draft.type, draft.relativePath) },
            onTitleChange = { value ->
                state.newDrafts = state.newDrafts.mapIndexed { i, d -> if (i == index) d.copy(title = value) else d }
            },
            onDescriptionChange = { value ->
                state.newDrafts = state.newDrafts.mapIndexed { i, d -> if (i == index) d.copy(description = value) else d }
            },
            onRemove = {
                WaypointCapture.discard(context, draft.relativePath)
                state.newDrafts = state.newDrafts.filterIndexed { i, _ -> i != index }
            },
        )
    }
}

@Composable
private fun SheetAddMediaButtons(
    state: WaypointSheetState,
    launchTakePicture: (Uri) -> Unit,
    launchCaptureVideo: (Uri) -> Unit,
    launchPickFromGallery: () -> Unit,
) {
    val context = LocalContext.current
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        OutlinedButton(onClick = {
            val capture = WaypointCapture.preparePhoto(context)
            state.pendingCapture = PendingCapture(WaypointMediaType.PHOTO, capture.relativePath)
            launchTakePicture(capture.uri)
        }) {
            Text(stringResource(R.string.waypoint_media_add_photo))
        }
        OutlinedButton(onClick = {
            val capture = WaypointCapture.prepareVideo(context)
            state.pendingCapture = PendingCapture(WaypointMediaType.VIDEO, capture.relativePath)
            launchCaptureVideo(capture.uri)
        }) {
            Text(stringResource(R.string.waypoint_media_add_video))
        }
        OutlinedButton(onClick = {
            launchPickFromGallery()
        }) {
            Text(stringResource(R.string.waypoint_media_from_gallery))
        }
    }
}

@Composable
private fun SheetAdvancedAndActions(
    state: WaypointSheetState,
    mapMode: MapMode,
) {
    WaypointAdvancedSection(
        timestamp = state.editTs,
        onTimestampChange = { state.editTs = it },
        lat = state.editLat,
        lon = state.editLon,
        pinStyle = PinStyle(state.editColorHex, state.editShape, state.editEmoji),
        mapMode = mapMode,
        onLocationChange = { newLat, newLon ->
            state.editLat = newLat
            state.editLon = newLon
        },
        modifier = Modifier.padding(top = 8.dp),
    )
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 8.dp),
        horizontalArrangement = Arrangement.End,
    ) {
        TextButton(onClick = state::cancelEdit) { Text(stringResource(R.string.waypoint_sheet_cancel)) }
        Button(
            onClick = state::saveEdit,
            enabled = state.editName.isNotBlank(),
            modifier = Modifier.padding(start = 8.dp),
        ) {
            Text(stringResource(R.string.waypoint_sheet_save))
        }
    }
}
