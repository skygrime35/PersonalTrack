package com.personaltrack.ui.record

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Videocam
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.decode.VideoFrameDecoder
import coil.request.ImageRequest
import com.personaltrack.R
import com.personaltrack.data.db.WaypointMediaType
import com.personaltrack.data.db.WaypointShape
import com.personaltrack.data.settings.MapMode
import com.personaltrack.ui.common.PinStyle
import com.personaltrack.ui.common.WaypointAdvancedSection
import com.personaltrack.ui.common.WaypointShapeSaver
import com.personaltrack.ui.common.WaypointStyleButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** One captured-but-not-yet-saved media item, editable in the sheet before [MarkPointSheet.onSave] fires. */
data class MediaDraft(
    val type: WaypointMediaType,
    val relativePath: String,
    val title: String,
    val description: String,
)

/** In-flight capture handed to the system camera/camcorder, not yet resolved into a [MediaDraft]. */
private data class PendingCapture(val type: WaypointMediaType, val relativePath: String)

private val MediaDraftListSaver: Saver<List<MediaDraft>, List<String>> =
    Saver(
        save = { drafts -> drafts.flatMap { listOf(it.type.name, it.relativePath, it.title, it.description) } },
        restore = { flat ->
            flat.chunked(4).map { (type, path, title, description) ->
                MediaDraft(WaypointMediaType.valueOf(type), path, title, description)
            }
        },
    )

private val PendingCaptureSaver: Saver<PendingCapture?, List<String>> =
    Saver(
        save = { pending -> pending?.let { listOf(it.type.name, it.relativePath) } ?: emptyList() },
        restore = { flat -> if (flat.isEmpty()) null else PendingCapture(WaypointMediaType.valueOf(flat[0]), flat[1]) },
    )

/**
 * "Mark point" bottom sheet: name, note, pin style (color/shape or emoji, via
 * [com.personaltrack.ui.common.WaypointStylePicker]), and any number of photos/videos (system
 * camera/camcorder via [WaypointCapture]/FileProvider), each with its own title + description.
 * [hasFix] gates the photo/video/save actions and surfaces the "no GPS fix yet" explanation required
 * by SPECS must-have 6.
 *
 * A collapsed "Advanced" section ([com.personaltrack.ui.common.WaypointAdvancedSection]) holds the two
 * fields the live fix would otherwise decide alone: the timestamp and the position. Both stay `null`
 * here until the user actually overrides one — an untouched timestamp is handed to [onSave] as `null`
 * so [RecordViewModel.saveWaypoint] stamps the real save time, and untouched coordinates keep
 * following [initialLat]/[initialLon], which move with the fix while the sheet is open.
 *
 * [drafts] and the in-flight [PendingCapture] are kept in `rememberSaveable` (via the flat-string [Saver]s
 * above, since a [android.net.Uri] itself isn't `Parcelable`-safe across process death) so a capture
 * survives the trip to the system camera app being killed for memory — [WaypointCapture.uriFor] rebuilds
 * the [android.net.Uri] from the persisted relative path wherever one is needed again.
 *
 * [mapMode] is the record screen's current base-map mode, forwarded to the Advanced section's relocate
 * map ([com.personaltrack.ui.common.WaypointRelocateDialog]) so it matches what's already on screen.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MarkPointSheet(
    hasFix: Boolean,
    initialLat: Double,
    initialLon: Double,
    mapMode: MapMode,
    onDismiss: () -> Unit,
    onPreparePhotoCapture: () -> WaypointCapture.Capture,
    onPrepareVideoCapture: () -> WaypointCapture.Capture,
    onDiscardCapture: (String) -> Unit,
    onSave: (name: String, note: String, style: PinStyle, media: List<MediaDraft>, ts: Long?, lat: Double, lon: Double) -> Unit,
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var name by rememberSaveable { mutableStateOf("") }
    var note by rememberSaveable { mutableStateOf("") }
    var pinColorHex by rememberSaveable { mutableStateOf<String?>(null) }
    var pinShape by rememberSaveable(stateSaver = WaypointShapeSaver) { mutableStateOf(WaypointShape.CIRCLE) }
    var pinEmoji by rememberSaveable { mutableStateOf<String?>(null) }
    var drafts by rememberSaveable(stateSaver = MediaDraftListSaver) { mutableStateOf(emptyList()) }
    var pendingCapture by rememberSaveable(stateSaver = PendingCaptureSaver) { mutableStateOf(null) }

    // Advanced section, all three null until the user actually overrides something: an untouched
    // timestamp must stay null so the ViewModel stamps the real save time, and untouched coordinates
    // must keep following the live fix ([initialLat]/[initialLon] update while the sheet is open)
    // instead of freezing at the moment the sheet opened.
    var editedTs by rememberSaveable { mutableStateOf<Long?>(null) }
    var movedLat by rememberSaveable { mutableStateOf<Double?>(null) }
    var movedLon by rememberSaveable { mutableStateOf<Double?>(null) }

    /** Display-only stand-in for "now" while the timestamp is still untouched (the saved value is the ViewModel's own now). */
    val openedAtMillis = rememberSaveable { System.currentTimeMillis() }

    fun onCaptureResult(success: Boolean) {
        val pending = pendingCapture ?: return
        pendingCapture = null
        if (success) {
            drafts = drafts + MediaDraft(pending.type, pending.relativePath, "", "")
        } else {
            // The provider may have created an empty file for the cancelled/failed capture — no orphan left behind.
            onDiscardCapture(pending.relativePath)
        }
    }

    fun updateDraft(
        index: Int,
        transform: (MediaDraft) -> MediaDraft,
    ) {
        drafts = drafts.mapIndexed { i, draft -> if (i == index) transform(draft) else draft }
    }

    fun discardAllCaptures() {
        drafts.forEach { onDiscardCapture(it.relativePath) }
        pendingCapture?.let { onDiscardCapture(it.relativePath) }
    }

    fun dismiss() {
        discardAllCaptures()
        onDismiss()
    }

    val takePicture = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture(), ::onCaptureResult)
    val captureVideo = rememberLauncherForActivityResult(ActivityResultContracts.CaptureVideo(), ::onCaptureResult)
    val pickFromGallery =
        rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris ->
            if (uris.isEmpty()) return@rememberLauncherForActivityResult
            coroutineScope.launch {
                // Each import does file I/O (copy + decode) independently, so they run concurrently
                // on Dispatchers.IO rather than sequentially — withContext already hands `async` below
                // a CoroutineScope on that dispatcher, so no separate coroutineScope{} wrapper is
                // needed (and would shadow the `coroutineScope` val above). uris.map + awaitAll()
                // preserves the original ordering of the picked media.
                val imported =
                    withContext(Dispatchers.IO) {
                        uris.map { uri -> async { WaypointCapture.importFromUri(context, uri) } }.awaitAll()
                    }.filterNotNull()
                drafts = drafts + imported.map { MediaDraft(it.type, it.relativePath, "", "") }
            }
        }

    ModalBottomSheet(onDismissRequest = ::dismiss, sheetState = sheetState) {
        Column(
            Modifier
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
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
            WaypointStyleButton(
                colorHex = pinColorHex,
                shape = pinShape,
                emoji = pinEmoji,
                onChange = { newColorHex, newShape, newEmoji ->
                    pinColorHex = newColorHex
                    pinShape = newShape
                    pinEmoji = newEmoji
                },
            )
            drafts.forEachIndexed { index, draft ->
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    MediaThumbnail(draft = draft)
                    Column(modifier = Modifier.weight(1f).padding(start = 12.dp)) {
                        OutlinedTextField(
                            value = draft.title,
                            onValueChange = { value -> updateDraft(index) { it.copy(title = value) } },
                            label = { Text(stringResource(R.string.record_mark_media_title_label)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = draft.description,
                            onValueChange = { value -> updateDraft(index) { it.copy(description = value) } },
                            label = { Text(stringResource(R.string.record_mark_media_description_label)) },
                            minLines = 2,
                            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                        )
                    }
                    IconButton(onClick = {
                        onDiscardCapture(draft.relativePath)
                        drafts = drafts.filterIndexed { i, _ -> i != index }
                    }) {
                        Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.record_mark_remove_media))
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                MediaActionButton(
                    icon = Icons.Filled.PhotoCamera,
                    label = stringResource(R.string.record_mark_add_photo),
                    enabled = hasFix,
                    onClick = {
                        val capture = onPreparePhotoCapture()
                        pendingCapture = PendingCapture(WaypointMediaType.PHOTO, capture.relativePath)
                        takePicture.launch(capture.uri)
                    },
                )
                MediaActionButton(
                    icon = Icons.Filled.Videocam,
                    label = stringResource(R.string.record_mark_add_video),
                    enabled = hasFix,
                    onClick = {
                        val capture = onPrepareVideoCapture()
                        pendingCapture = PendingCapture(WaypointMediaType.VIDEO, capture.relativePath)
                        captureVideo.launch(capture.uri)
                    },
                )
                MediaActionButton(
                    icon = Icons.Filled.PhotoLibrary,
                    label = stringResource(R.string.record_mark_from_gallery),
                    enabled = hasFix,
                    onClick = {
                        pickFromGallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
                    },
                )
            }
            // Gated on the fix like every other control here: without one there are no coordinates to
            // relocate from, and Save stays disabled anyway (SPECS must-have 6).
            if (hasFix) {
                WaypointAdvancedSection(
                    timestamp = editedTs ?: openedAtMillis,
                    onTimestampChange = { editedTs = it },
                    lat = movedLat ?: initialLat,
                    lon = movedLon ?: initialLon,
                    pinStyle = PinStyle(pinColorHex, pinShape, pinEmoji),
                    mapMode = mapMode,
                    onLocationChange = { newLat, newLon ->
                        movedLat = newLat
                        movedLon = newLon
                    },
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 8.dp),
                horizontalArrangement = Arrangement.End,
            ) {
                TextButton(onClick = ::dismiss) { Text(stringResource(R.string.record_mark_cancel)) }
                Button(
                    onClick = {
                        onSave(
                            name.trim(),
                            note.trim(),
                            PinStyle(pinColorHex, pinShape, pinEmoji),
                            drafts,
                            editedTs,
                            movedLat ?: initialLat,
                            movedLon ?: initialLon,
                        )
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

/** One of the three compact media actions on the sheet's single action row: icon + short label, equal widths. */
@Composable
private fun RowScope.MediaActionButton(
    icon: ImageVector,
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
        modifier = Modifier.weight(1f),
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
        Text(
            label,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 4.dp),
        )
    }
}

@Composable
private fun MediaThumbnail(
    draft: MediaDraft,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    Box(modifier = modifier.size(64.dp), contentAlignment = Alignment.Center) {
        val model =
            if (draft.type == WaypointMediaType.VIDEO) {
                ImageRequest.Builder(context)
                    .data(File(context.filesDir, draft.relativePath))
                    .decoderFactory(VideoFrameDecoder.Factory())
                    .build()
            } else {
                File(context.filesDir, draft.relativePath)
            }
        AsyncImage(
            model = model,
            contentDescription =
                if (draft.type == WaypointMediaType.VIDEO) null else stringResource(R.string.record_mark_photo_preview_desc),
            contentScale = ContentScale.Crop,
            modifier = Modifier.matchParentSize().clip(RoundedCornerShape(8.dp)),
        )
        if (draft.type == WaypointMediaType.VIDEO) {
            Box(
                modifier =
                    Modifier
                        .size(28.dp)
                        .background(Color.Black.copy(alpha = 0.35f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Filled.PlayArrow,
                    contentDescription = stringResource(R.string.record_mark_video_preview_desc),
                    tint = Color.White,
                )
            }
        }
    }
}
