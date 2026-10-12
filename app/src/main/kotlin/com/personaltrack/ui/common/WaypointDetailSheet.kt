package com.personaltrack.ui.common

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.personaltrack.R
import com.personaltrack.data.AppContainer
import com.personaltrack.data.settings.MapMode
import com.personaltrack.ui.record.WaypointCapture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Waypoint detail / edit sheet. [waypointIds] is the stack of waypoints under a single tap (see
 * [com.personaltrack.ui.map.WaypointTap.findWaypointIds]), sorted ascending by id by the caller;
 * [initialIndex] picks which one opens first. When more than one id is stacked, VIEW mode shows
 * Previous/Next chevrons to walk the stack. Shared between the record flow's marker tap, the global
 * map's marker tap and history's per-trip marker tap — see
 * [com.personaltrack.ui.map.GlobalMapScreen], [com.personaltrack.ui.record.RecordScreen] and
 * [com.personaltrack.ui.history.TripDetailScreen].
 *
 * Two modes: VIEW (read-only, the default; name, date/time, coordinates, note and media) and EDIT
 * (name/note/pin-style fields, per-media title/description editing, add via camera/camcorder or the
 * Photo Picker, remove, plus a collapsed [WaypointAdvancedSection] holding the waypoint's timestamp
 * and position). EDIT keeps its own working copy of every field and only writes through
 * [com.personaltrack.data.db.WaypointDao.updateWithMedia] on Save; Cancel (button or system back)
 * discards it. Newly captured media files for the current edit session are tracked in
 * `rememberSaveable` so a trip to the system camera app surviving process death doesn't orphan them;
 * existing media edits are plain in-memory state, reloaded from the database if the process is
 * recreated mid-edit.
 *
 * VIEW mode also offers Delete (with confirmation): removes the media files then the waypoint (and
 * its `waypoint_media` rows) via [com.personaltrack.data.db.WaypointDao.deleteWithMedia]. If other
 * waypoints remain in the stack, the sheet drops the deleted id and shows the next one; otherwise it
 * dismisses.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WaypointDetailSheet(
    waypointIds: List<Long>,
    initialIndex: Int = 0,
    container: AppContainer,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val mapMode by container.settings.mapMode.collectAsStateWithLifecycle(initialValue = MapMode.STANDARD)
    val state = rememberWaypointSheetState(waypointIds, initialIndex, container, onDismiss)

    LaunchedEffect(state.currentId) { state.load(state.currentId) }

    val takePicture = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture(), state::onCaptureResult)
    val captureVideo = rememberLauncherForActivityResult(ActivityResultContracts.CaptureVideo(), state::onCaptureResult)
    val pickFromGallery =
        rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris ->
            if (uris.isEmpty()) return@rememberLauncherForActivityResult
            scope.launch {
                val imported =
                    withContext(Dispatchers.IO) {
                        uris.mapNotNull { WaypointCapture.importFromUri(context, it) }
                    }
                state.newDrafts = state.newDrafts + imported.map { NewMediaDraft(it.type, it.relativePath, "", "") }
            }
        }

    BackHandler(enabled = state.mode == SheetMode.EDIT) { state.cancelEdit() }

    val currentWaypoint = state.waypoint ?: return

    ModalBottomSheet(onDismissRequest = state::dismiss, sheetState = sheetState) {
        Column(
            Modifier
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            if (state.mode == SheetMode.VIEW) {
                SheetViewContent(state, currentWaypoint)
            } else {
                SheetEditContent(
                    state = state,
                    mapMode = mapMode,
                    launchTakePicture = { takePicture.launch(it) },
                    launchCaptureVideo = { captureVideo.launch(it) },
                    launchPickFromGallery = {
                        pickFromGallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
                    },
                )
            }
        }
    }

    state.viewerTarget?.let { target ->
        MediaViewerOverlay(type = target.type, path = target.path, onDismiss = { state.viewerTarget = null })
    }

    if (state.showDeleteDialog) DeleteWaypointDialog(state)
}

@Composable
private fun DeleteWaypointDialog(state: WaypointSheetState) {
    AlertDialog(
        onDismissRequest = { state.showDeleteDialog = false },
        title = { Text(stringResource(R.string.waypoint_delete_dialog_title)) },
        text = { Text(stringResource(R.string.waypoint_delete_dialog_text)) },
        confirmButton = {
            TextButton(onClick = {
                state.showDeleteDialog = false
                state.deleteWaypoint()
            }) { Text(stringResource(R.string.waypoint_sheet_delete)) }
        },
        dismissButton = {
            TextButton(onClick = { state.showDeleteDialog = false }) { Text(stringResource(R.string.waypoint_sheet_cancel)) }
        },
    )
}
