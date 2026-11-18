package com.personaltrack.ui.history

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.Crop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.personaltrack.R
import com.personaltrack.data.db.TrackPointEntity

/** Which edit overlay is open under the map; [NONE] shows the plain detail view. */
internal enum class EditMode { NONE, SPLIT, CROP }

/** Ordinal/name-based saver: [EditMode] is a plain enum, so [rememberSaveable] needs an explicit saver. */
internal val EditModeSaver: Saver<EditMode, String> =
    Saver(
        save = { it.name },
        restore = { EditMode.valueOf(it) },
    )

/**
 * A mode toggle is enabled unless it is the active mode: while a mode is open, its Confirm/Cancel row
 * is the one way out, so the active toggle must not offer a second Cancel.
 */
internal fun editModeButtonEnabled(
    canEdit: Boolean,
    editMode: EditMode,
    target: EditMode,
): Boolean = canEdit && editMode != target

@Composable
internal fun EditActionsRow(
    editMode: EditMode,
    canEdit: Boolean,
    onSelectMode: (EditMode) -> Unit,
) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(
            onClick = { onSelectMode(EditMode.SPLIT) },
            enabled = editModeButtonEnabled(canEdit, editMode, EditMode.SPLIT),
        ) {
            Icon(Icons.Filled.ContentCut, contentDescription = null)
            Text(stringResource(R.string.history_split))
        }
        TextButton(
            onClick = { onSelectMode(EditMode.CROP) },
            enabled = editModeButtonEnabled(canEdit, editMode, EditMode.CROP),
        ) {
            Icon(Icons.Filled.Crop, contentDescription = null)
            Text(stringResource(R.string.history_crop))
        }
    }
}

@Composable
private fun SplitControls(
    fraction: Float,
    onFractionChange: (Float) -> Unit,
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(16.dp)) {
        Text(stringResource(R.string.history_split_instructions), style = MaterialTheme.typography.bodySmall)
        val splitDesc = stringResource(R.string.history_split_slider_desc)
        Slider(
            value = fraction,
            onValueChange = onFractionChange,
            modifier = Modifier.semantics { contentDescription = splitDesc },
        )
        ConfirmCancelRow(onCancel = onCancel, onConfirm = onConfirm)
    }
}

@Composable
private fun CropControls(
    range: ClosedFloatingPointRange<Float>,
    valueRange: ClosedFloatingPointRange<Float>,
    onRangeChange: (ClosedFloatingPointRange<Float>) -> Unit,
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(16.dp)) {
        Text(stringResource(R.string.history_crop_instructions), style = MaterialTheme.typography.bodySmall)
        val cropDesc = stringResource(R.string.history_crop_slider_desc)
        RangeSlider(
            value = range,
            onValueChange = onRangeChange,
            valueRange = valueRange,
            modifier = Modifier.semantics { contentDescription = cropDesc },
        )
        ConfirmCancelRow(onCancel = onCancel, onConfirm = onConfirm)
    }
}

@Composable
private fun ConfirmCancelRow(
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
        TextButton(onClick = onCancel) { Text(stringResource(R.string.history_cancel)) }
        TextButton(onClick = onConfirm) { Text(stringResource(R.string.history_confirm)) }
    }
}

@Composable
internal fun RenameDialog(
    initialName: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var text by rememberSaveable { mutableStateOf(initialName) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.history_rename_dialog_title)) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                label = { Text(stringResource(R.string.history_rename_dialog_label)) },
                singleLine = true,
            )
        },
        confirmButton = { TextButton(onClick = { onConfirm(text) }) { Text(stringResource(R.string.history_confirm)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.history_cancel)) } },
    )
}

/**
 * Saveable split/crop edit state of the trip detail. Each field keeps its own [rememberSaveable] entry (same
 * keys and savers as when they were plain locals of the screen); the holder only groups them.
 */
@Stable
internal class TripEditState(
    private val editModeState: MutableState<EditMode>,
    private val splitFractionState: MutableFloatState,
    private val cropStartState: MutableIntState,
    private val cropEndState: MutableIntState,
) {
    var editMode by editModeState
    var splitFraction by splitFractionState
    var cropStartIndex by cropStartState
    var cropEndIndex by cropEndState

    fun splitIndexFor(pointCount: Int): Int =
        TripEditMath.clampSplitIndex(TripEditMath.indexForFraction(pointCount, splitFraction), pointCount)
}

@Composable
internal fun rememberTripEditState(points: List<TrackPointEntity>): TripEditState {
    val editMode = rememberSaveable(stateSaver = EditModeSaver) { mutableStateOf(EditMode.NONE) }
    val splitFraction = rememberSaveable { mutableFloatStateOf(0.5f) }
    val cropStart = rememberSaveable { mutableIntStateOf(0) }
    val cropEnd = rememberSaveable { mutableIntStateOf(0) }
    LaunchedEffect(points) {
        cropStart.intValue = 0
        cropEnd.intValue = (points.size - 1).coerceAtLeast(0)
    }
    return remember { TripEditState(editMode, splitFraction, cropStart, cropEnd) }
}

/** Split/crop slider panel for the active edit mode; confirm callbacks resolve timestamps off the untouched [points]. */
@Composable
internal fun TripEditControls(
    edit: TripEditState,
    points: List<TrackPointEntity>,
    splitIndex: Int,
    onSplit: (atTs: Long, onDone: (Boolean) -> Unit) -> Unit,
    onCrop: (startTs: Long, endTs: Long, onDone: (Boolean) -> Unit) -> Unit,
) {
    val exitEdit = { edit.editMode = EditMode.NONE }
    when (edit.editMode) {
        EditMode.SPLIT ->
            SplitControls(
                fraction = edit.splitFraction,
                onFractionChange = { edit.splitFraction = it },
                onCancel = exitEdit,
                onConfirm = {
                    val atTs = points.getOrNull(splitIndex)?.ts
                    if (atTs != null) {
                        onSplit(atTs) { success -> if (success) exitEdit() }
                    }
                },
            )
        EditMode.CROP ->
            CropControls(
                range = edit.cropStartIndex.toFloat()..edit.cropEndIndex.toFloat(),
                valueRange = 0f..(points.size - 1).coerceAtLeast(0).toFloat(),
                onRangeChange = { range ->
                    edit.cropStartIndex = TripEditMath.clampCropStart(range.start.toInt(), edit.cropEndIndex)
                    edit.cropEndIndex = TripEditMath.clampCropEnd(range.endInclusive.toInt(), edit.cropStartIndex, points.size)
                },
                onCancel = exitEdit,
                onConfirm = {
                    val startTs = points.getOrNull(edit.cropStartIndex)?.ts
                    val endTs = points.getOrNull(edit.cropEndIndex)?.ts
                    if (startTs != null && endTs != null) {
                        onCrop(startTs, endTs) { success -> if (success) exitEdit() }
                    }
                },
            )
        EditMode.NONE -> Unit
    }
}

@Composable
internal fun DeleteTripDialog(
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.history_delete_dialog_title)) },
        text = { Text(stringResource(R.string.history_delete_dialog_text)) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(stringResource(R.string.history_delete)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.history_cancel)) } },
    )
}
