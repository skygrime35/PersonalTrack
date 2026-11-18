package com.personaltrack.ui.common

import android.content.Context
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.personaltrack.data.AppContainer
import com.personaltrack.data.db.WaypointEntity
import com.personaltrack.data.db.WaypointMediaEntity
import com.personaltrack.data.db.WaypointShape
import com.personaltrack.ui.record.WaypointCapture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * State and operations of [WaypointDetailSheet]: the stack of waypoint ids, the VIEW/EDIT mode, the
 * edit session's working copy, and the database writes behind Save and Delete. The saveable fields
 * are handed in as the [MutableState]s `rememberSaveable` produced; the rest is plain in-memory state.
 */
internal class WaypointSheetState(
    waypointIds: List<Long>,
    private val context: Context,
    private val scope: CoroutineScope,
    private val container: AppContainer,
    private val currentOnDismiss: State<() -> Unit>,
    currentIndexState: MutableState<Int>,
    modeState: MutableState<SheetMode>,
    editNameState: MutableState<String>,
    editNoteState: MutableState<String>,
    editColorHexState: MutableState<String?>,
    editShapeState: MutableState<WaypointShape>,
    editEmojiState: MutableState<String?>,
    editTsState: MutableState<Long>,
    editLatState: MutableState<Double>,
    editLonState: MutableState<Double>,
    newDraftsState: MutableState<List<NewMediaDraft>>,
    pendingCaptureState: MutableState<PendingCapture?>,
    showDeleteDialogState: MutableState<Boolean>,
) {
    // Local, mutable copy of the incoming stack: Delete shrinks it in place (dropping the removed id,
    // adjusting currentIndex) without needing the caller to recompose the sheet with a new id list.
    var currentIds by mutableStateOf(waypointIds)
    var currentIndex by currentIndexState
    var mode by modeState

    var waypoint by mutableStateOf<WaypointEntity?>(null)
    var media by mutableStateOf<List<WaypointMediaEntity>>(emptyList())
    var viewerTarget by mutableStateOf<ViewerTarget?>(null)

    var editName by editNameState
    var editNote by editNoteState
    var editColorHex by editColorHexState
    var editShape by editShapeState
    var editEmoji by editEmojiState
    var editTs by editTsState
    var editLat by editLatState
    var editLon by editLonState
    var existingEdits by mutableStateOf<List<ExistingMediaEdit>>(emptyList())
    var newDrafts by newDraftsState
    var pendingCapture by pendingCaptureState
    var showDeleteDialog by showDeleteDialogState

    val currentId: Long? get() = currentIds.getOrNull(currentIndex) ?: currentIds.firstOrNull()

    /** Loads the waypoint [id] and its media; run from a `LaunchedEffect(currentId)`. */
    suspend fun load(id: Long?) {
        viewerTarget = null
        if (id == null) return
        withContext(Dispatchers.IO) {
            waypoint = container.waypointDao.get(id)
            media = container.waypointDao.getMediaForWaypoint(id)
        }
    }

    private fun discardNewDrafts() {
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
                currentOnDismiss.value()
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

    fun dismiss() {
        if (mode == SheetMode.EDIT) discardNewDrafts()
        currentOnDismiss.value()
    }
}

@Composable
internal fun rememberWaypointSheetState(
    waypointIds: List<Long>,
    initialIndex: Int,
    container: AppContainer,
    onDismiss: () -> Unit,
): WaypointSheetState {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val currentOnDismiss = rememberUpdatedState(onDismiss)
    val currentIndex = rememberSaveable { mutableStateOf(initialIndex) }
    val mode = rememberSaveable { mutableStateOf(SheetMode.VIEW) }
    val editName = rememberSaveable { mutableStateOf("") }
    val editNote = rememberSaveable { mutableStateOf("") }
    val editColorHex = rememberSaveable { mutableStateOf<String?>(null) }
    val editShape = rememberSaveable(stateSaver = WaypointShapeSaver) { mutableStateOf(WaypointShape.CIRCLE) }
    val editEmoji = rememberSaveable { mutableStateOf<String?>(null) }
    val editTs = rememberSaveable { mutableStateOf(0L) }
    val editLat = rememberSaveable { mutableStateOf(0.0) }
    val editLon = rememberSaveable { mutableStateOf(0.0) }
    val newDrafts = rememberSaveable(stateSaver = NewMediaDraftListSaver) { mutableStateOf<List<NewMediaDraft>>(emptyList()) }
    val pendingCapture = rememberSaveable(stateSaver = PendingCaptureSaver) { mutableStateOf<PendingCapture?>(null) }
    val showDeleteDialog = rememberSaveable { mutableStateOf(false) }
    return remember(container) {
        WaypointSheetState(
            waypointIds,
            context,
            scope,
            container,
            currentOnDismiss,
            currentIndex,
            mode,
            editName,
            editNote,
            editColorHex,
            editShape,
            editEmoji,
            editTs,
            editLat,
            editLon,
            newDrafts,
            pendingCapture,
            showDeleteDialog,
        )
    }
}
