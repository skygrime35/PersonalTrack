package com.personaltrack.ui.common

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import coil.decode.VideoFrameDecoder
import coil.request.ImageRequest
import com.personaltrack.R
import com.personaltrack.data.AppContainer
import com.personaltrack.data.db.WaypointEntity
import com.personaltrack.data.db.WaypointMediaEntity
import com.personaltrack.data.db.WaypointMediaType
import com.personaltrack.data.db.WaypointShape
import com.personaltrack.data.settings.MapMode
import com.personaltrack.ui.record.WaypointCapture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private enum class SheetMode { VIEW, EDIT }

/** One media item newly added during an edit session, not yet persisted (mirrors [com.personaltrack.ui.record.MediaDraft]). */
private data class NewMediaDraft(
    val type: WaypointMediaType,
    val relativePath: String,
    val title: String,
    val description: String,
)

/** In-flight capture handed to the system camera/camcorder, not yet resolved into a [NewMediaDraft]. */
private data class PendingCapture(val type: WaypointMediaType, val relativePath: String)

/** Working copy of an existing [WaypointMediaEntity] being edited: title/description text plus a removal flag. */
private data class ExistingMediaEdit(
    val original: WaypointMediaEntity,
    val title: String,
    val description: String,
    val removed: Boolean = false,
)

/** What [MediaViewerOverlay] should show — resolved from either an existing media row or an in-session draft. */
private data class ViewerTarget(val type: WaypointMediaType, val path: String)

private val NewMediaDraftListSaver: Saver<List<NewMediaDraft>, List<String>> =
    Saver(
        save = { drafts -> drafts.flatMap { listOf(it.type.name, it.relativePath, it.title, it.description) } },
        restore = { flat ->
            flat.chunked(4).map { (type, path, title, description) ->
                NewMediaDraft(WaypointMediaType.valueOf(type), path, title, description)
            }
        },
    )

private val PendingCaptureSaver: Saver<PendingCapture?, List<String>> =
    Saver(
        save = { pending -> pending?.let { listOf(it.type.name, it.relativePath) } ?: emptyList() },
        restore = { flat -> if (flat.isEmpty()) null else PendingCapture(WaypointMediaType.valueOf(flat[0]), flat[1]) },
    )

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

    // Local, mutable copy of the incoming stack: Delete shrinks it in place (dropping the removed id,
    // adjusting currentIndex) without needing the caller to recompose the sheet with a new id list.
    var currentIds by remember { mutableStateOf(waypointIds) }
    var currentIndex by rememberSaveable { mutableStateOf(initialIndex) }
    var mode by rememberSaveable { mutableStateOf(SheetMode.VIEW) }

    var waypoint by remember { mutableStateOf<WaypointEntity?>(null) }
    var media by remember { mutableStateOf<List<WaypointMediaEntity>>(emptyList()) }
    var viewerTarget by remember { mutableStateOf<ViewerTarget?>(null) }

    var editName by rememberSaveable { mutableStateOf("") }
    var editNote by rememberSaveable { mutableStateOf("") }
    var editColorHex by rememberSaveable { mutableStateOf<String?>(null) }
    var editShape by rememberSaveable(stateSaver = WaypointShapeSaver) { mutableStateOf(WaypointShape.CIRCLE) }
    var editEmoji by rememberSaveable { mutableStateOf<String?>(null) }
    var editTs by rememberSaveable { mutableStateOf(0L) }
    var editLat by rememberSaveable { mutableStateOf(0.0) }
    var editLon by rememberSaveable { mutableStateOf(0.0) }
    var existingEdits by remember { mutableStateOf<List<ExistingMediaEdit>>(emptyList()) }
    var newDrafts by rememberSaveable(stateSaver = NewMediaDraftListSaver) { mutableStateOf(emptyList()) }
    var pendingCapture by rememberSaveable(stateSaver = PendingCaptureSaver) { mutableStateOf(null) }
    var showDeleteDialog by rememberSaveable { mutableStateOf(false) }

    val currentId = currentIds.getOrNull(currentIndex) ?: currentIds.firstOrNull()

    LaunchedEffect(currentId) {
        viewerTarget = null
        if (currentId == null) return@LaunchedEffect
        withContext(Dispatchers.IO) {
            waypoint = container.waypointDao.get(currentId)
            media = container.waypointDao.getMediaForWaypoint(currentId)
        }
    }

    fun discardNewDrafts() {
        newDrafts.forEach { WaypointCapture.discard(context, it.relativePath) }
        pendingCapture?.let { WaypointCapture.discard(context, it.relativePath) }
    }

    fun enterEditMode() {
        val current = waypoint ?: return
        editName = current.name
        editNote = current.note
        editColorHex = current.colorHex
        editShape = current.shape
        editEmoji = current.emoji
        editTs = current.ts
        editLat = current.lat
        editLon = current.lon
        existingEdits = media.map { ExistingMediaEdit(it, it.title, it.description) }
        newDrafts = emptyList()
        pendingCapture = null
        mode = SheetMode.EDIT
    }

    fun cancelEdit() {
        discardNewDrafts()
        newDrafts = emptyList()
        pendingCapture = null
        mode = SheetMode.VIEW
    }

    fun saveEdit() {
        val current = waypoint ?: return
        val id = current.id
        val keptExisting = existingEdits.filterNot { it.removed }
        val removedMedia = existingEdits.filter { it.removed }.map { it.original }
        val updatedMedia =
            keptExisting
                .filter { it.title.trim() != it.original.title || it.description.trim() != it.original.description }
                .map { it.original.copy(title = it.title.trim(), description = it.description.trim()) }
        val newMedia =
            newDrafts.mapIndexed { index, draft ->
                WaypointMediaEntity(
                    waypointId = id,
                    type = draft.type,
                    path = draft.relativePath,
                    title = draft.title.trim(),
                    description = draft.description.trim(),
                    sortOrder = keptExisting.size + index,
                )
            }
        val updatedWaypoint =
            current.copy(
                name = editName.trim(),
                note = editNote.trim(),
                colorHex = editColorHex,
                shape = editShape,
                emoji = editEmoji,
                ts = editTs,
                lat = editLat,
                lon = editLon,
            )
        scope.launch {
            withContext(Dispatchers.IO) {
                container.waypointDao.updateWithMedia(updatedWaypoint, newMedia, updatedMedia, removedMedia)
                removedMedia.forEach { File(context.filesDir, it.path).delete() }
                waypoint = updatedWaypoint
                media = container.waypointDao.getMediaForWaypoint(id)
            }
            newDrafts = emptyList()
            pendingCapture = null
            mode = SheetMode.VIEW
        }
    }

    /**
     * Deletes the current waypoint's media files then its DB rows (waypoint + `waypoint_media`, via
     * [com.personaltrack.data.db.WaypointDao.deleteWithMedia]). If other waypoints remain in
     * [currentIds], drops the removed id and lets [currentId] resolve to the next one (chevron/counter
     * visibility follows [currentIds]'s new size automatically); otherwise dismisses the sheet. The
     * map's own waypoint pins refresh on their own via each caller's `observeAll`/`observeForTrip` flow.
     */
    fun deleteWaypoint() {
        val current = waypoint ?: return
        val mediaToDelete = media
        scope.launch {
            withContext(Dispatchers.IO) {
                mediaToDelete.forEach { File(context.filesDir, it.path).delete() }
                container.waypointDao.deleteWithMedia(current)
            }
            val remaining = currentIds.filterNot { it == current.id }
            currentIds = remaining
            if (remaining.isEmpty()) {
                onDismiss()
            } else {
                currentIndex = currentIndex.coerceIn(0, remaining.size - 1)
            }
        }
    }

    fun onCaptureResult(success: Boolean) {
        val pending = pendingCapture ?: return
        pendingCapture = null
        if (success) {
            newDrafts = newDrafts + NewMediaDraft(pending.type, pending.relativePath, "", "")
        } else {
            // The provider may have created an empty file for the cancelled/failed capture — no orphan left behind.
            WaypointCapture.discard(context, pending.relativePath)
        }
    }

    val takePicture = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture(), ::onCaptureResult)
    val captureVideo = rememberLauncherForActivityResult(ActivityResultContracts.CaptureVideo(), ::onCaptureResult)
    val pickFromGallery =
        rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris ->
            if (uris.isEmpty()) return@rememberLauncherForActivityResult
            scope.launch {
                val imported =
                    withContext(Dispatchers.IO) {
                        uris.mapNotNull { WaypointCapture.importFromUri(context, it) }
                    }
                newDrafts = newDrafts + imported.map { NewMediaDraft(it.type, it.relativePath, "", "") }
            }
        }

    fun dismiss() {
        if (mode == SheetMode.EDIT) discardNewDrafts()
        onDismiss()
    }

    BackHandler(enabled = mode == SheetMode.EDIT) { cancelEdit() }

    val currentWaypoint = waypoint ?: return

    ModalBottomSheet(onDismissRequest = ::dismiss, sheetState = sheetState) {
        Column(
            Modifier
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            if (mode == SheetMode.VIEW) {
                val hasMultiple = currentIds.size > 1
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    if (hasMultiple) {
                        IconButton(onClick = { currentIndex-- }, enabled = currentIndex > 0) {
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
                                stringResource(R.string.waypoint_sheet_counter, currentIndex + 1, currentIds.size),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    IconButton(onClick = ::enterEditMode) {
                        Icon(Icons.Filled.Edit, contentDescription = stringResource(R.string.waypoint_sheet_edit))
                    }
                    IconButton(onClick = { showDeleteDialog = true }) {
                        Icon(Icons.Filled.Delete, contentDescription = stringResource(R.string.waypoint_sheet_delete))
                    }
                    if (hasMultiple) {
                        IconButton(
                            onClick = { currentIndex++ },
                            enabled = currentIndex < currentIds.size - 1,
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
                media.forEach { item ->
                    MediaItem(item, onOpen = { viewerTarget = ViewerTarget(item.type, item.path) })
                }
            } else {
                OutlinedTextField(
                    value = editName,
                    onValueChange = { editName = it },
                    label = { Text(stringResource(R.string.waypoint_sheet_name_label)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                )
                OutlinedTextField(
                    value = editNote,
                    onValueChange = { editNote = it },
                    label = { Text(stringResource(R.string.waypoint_sheet_note_label)) },
                    minLines = 2,
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                )
                WaypointStyleButton(
                    colorHex = editColorHex,
                    shape = editShape,
                    emoji = editEmoji,
                    onChange = { newColorHex, newShape, newEmoji ->
                        editColorHex = newColorHex
                        editShape = newShape
                        editEmoji = newEmoji
                    },
                )
                existingEdits.forEachIndexed { index, edit ->
                    if (!edit.removed) {
                        EditableMediaRow(
                            type = edit.original.type,
                            path = edit.original.path,
                            title = edit.title,
                            description = edit.description,
                            onOpen = { viewerTarget = ViewerTarget(edit.original.type, edit.original.path) },
                            onTitleChange = { value ->
                                existingEdits = existingEdits.mapIndexed { i, e -> if (i == index) e.copy(title = value) else e }
                            },
                            onDescriptionChange = { value ->
                                existingEdits = existingEdits.mapIndexed { i, e -> if (i == index) e.copy(description = value) else e }
                            },
                            onRemove = {
                                existingEdits = existingEdits.mapIndexed { i, e -> if (i == index) e.copy(removed = true) else e }
                            },
                        )
                    }
                }
                newDrafts.forEachIndexed { index, draft ->
                    EditableMediaRow(
                        type = draft.type,
                        path = draft.relativePath,
                        title = draft.title,
                        description = draft.description,
                        onOpen = { viewerTarget = ViewerTarget(draft.type, draft.relativePath) },
                        onTitleChange = { value ->
                            newDrafts = newDrafts.mapIndexed { i, d -> if (i == index) d.copy(title = value) else d }
                        },
                        onDescriptionChange = { value ->
                            newDrafts = newDrafts.mapIndexed { i, d -> if (i == index) d.copy(description = value) else d }
                        },
                        onRemove = {
                            WaypointCapture.discard(context, draft.relativePath)
                            newDrafts = newDrafts.filterIndexed { i, _ -> i != index }
                        },
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(onClick = {
                        val capture = WaypointCapture.preparePhoto(context)
                        pendingCapture = PendingCapture(WaypointMediaType.PHOTO, capture.relativePath)
                        takePicture.launch(capture.uri)
                    }) {
                        Text(stringResource(R.string.waypoint_media_add_photo))
                    }
                    OutlinedButton(onClick = {
                        val capture = WaypointCapture.prepareVideo(context)
                        pendingCapture = PendingCapture(WaypointMediaType.VIDEO, capture.relativePath)
                        captureVideo.launch(capture.uri)
                    }) {
                        Text(stringResource(R.string.waypoint_media_add_video))
                    }
                    OutlinedButton(onClick = {
                        pickFromGallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
                    }) {
                        Text(stringResource(R.string.waypoint_media_from_gallery))
                    }
                }
                WaypointAdvancedSection(
                    timestamp = editTs,
                    onTimestampChange = { editTs = it },
                    lat = editLat,
                    lon = editLon,
                    pinStyle = PinStyle(editColorHex, editShape, editEmoji),
                    mapMode = mapMode,
                    onLocationChange = { newLat, newLon ->
                        editLat = newLat
                        editLon = newLon
                    },
                    modifier = Modifier.padding(top = 8.dp),
                )
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 8.dp),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TextButton(onClick = ::cancelEdit) { Text(stringResource(R.string.waypoint_sheet_cancel)) }
                    Button(
                        onClick = ::saveEdit,
                        enabled = editName.isNotBlank(),
                        modifier = Modifier.padding(start = 8.dp),
                    ) {
                        Text(stringResource(R.string.waypoint_sheet_save))
                    }
                }
            }
        }
    }

    viewerTarget?.let { target ->
        MediaViewerOverlay(type = target.type, path = target.path, onDismiss = { viewerTarget = null })
    }

    if (showDeleteDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteDialog = false },
            title = { Text(stringResource(R.string.waypoint_delete_dialog_title)) },
            text = { Text(stringResource(R.string.waypoint_delete_dialog_text)) },
            confirmButton = {
                TextButton(onClick = {
                    showDeleteDialog = false
                    deleteWaypoint()
                }) { Text(stringResource(R.string.waypoint_sheet_delete)) }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteDialog = false }) { Text(stringResource(R.string.waypoint_sheet_cancel)) }
            },
        )
    }
}

@Composable
private fun EditableMediaRow(
    type: WaypointMediaType,
    path: String,
    title: String,
    description: String,
    onOpen: () -> Unit,
    onTitleChange: (String) -> Unit,
    onDescriptionChange: (String) -> Unit,
    onRemove: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(top = 12.dp)) {
        MediaThumbnail(type = type, path = path, onOpen = onOpen)
        OutlinedTextField(
            value = title,
            onValueChange = onTitleChange,
            label = { Text(stringResource(R.string.waypoint_media_title_label)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
        )
        OutlinedTextField(
            value = description,
            onValueChange = onDescriptionChange,
            label = { Text(stringResource(R.string.waypoint_media_description_label)) },
            minLines = 2,
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
        )
        TextButton(onClick = onRemove, modifier = Modifier.padding(top = 4.dp)) {
            Text(stringResource(R.string.waypoint_sheet_remove_media))
        }
    }
}

@Composable
private fun MediaItem(
    media: WaypointMediaEntity,
    onOpen: () -> Unit,
) {
    MediaThumbnail(type = media.type, path = media.path, onOpen = onOpen, modifier = Modifier.padding(top = 8.dp))
    if (media.title.isNotBlank()) {
        Text(media.title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 4.dp))
    }
    if (media.description.isNotBlank()) {
        Text(media.description, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun MediaThumbnail(
    type: WaypointMediaType,
    path: String,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val file = remember(path) { File(context.filesDir, path) }
    val viewFullScreenLabel = stringResource(R.string.waypoint_sheet_view_full_screen)

    Box(modifier.fillMaxWidth()) {
        when (type) {
            WaypointMediaType.PHOTO ->
                AsyncImage(
                    model = file,
                    contentDescription = stringResource(R.string.waypoint_sheet_photo_desc),
                    contentScale = ContentScale.Crop,
                    modifier =
                        Modifier.fillMaxWidth().height(200.dp)
                            .clickable(onClickLabel = viewFullScreenLabel, role = Role.Button, onClick = onOpen),
                )
            WaypointMediaType.VIDEO -> {
                val request =
                    remember(path) {
                        ImageRequest.Builder(context)
                            .data(file)
                            .decoderFactory(VideoFrameDecoder.Factory())
                            .build()
                    }
                AsyncImage(
                    model = request,
                    contentDescription = stringResource(R.string.waypoint_sheet_video_thumb_desc),
                    contentScale = ContentScale.Crop,
                    modifier =
                        Modifier.fillMaxWidth().height(200.dp)
                            .clickable(onClickLabel = viewFullScreenLabel, role = Role.Button, onClick = onOpen),
                )
                val playDesc = stringResource(R.string.waypoint_sheet_play_video)
                Box(
                    modifier =
                        Modifier
                            .align(Alignment.Center)
                            .size(48.dp)
                            .background(Color.Black.copy(alpha = 0.35f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    IconButton(onClick = onOpen) {
                        Icon(Icons.Filled.PlayArrow, contentDescription = playDesc, tint = Color.White)
                    }
                }
            }
        }
    }
}
