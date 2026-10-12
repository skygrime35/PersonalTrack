package com.personaltrack.ui.record

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import com.personaltrack.data.db.WaypointMediaType
import com.personaltrack.data.settings.MapMode
import com.personaltrack.ui.common.PinStyle
import com.personaltrack.ui.common.WaypointAdvancedSection
import kotlinx.coroutines.launch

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
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val form = rememberMarkPointFormState()
    var drafts by rememberSaveable(stateSaver = MediaDraftListSaver) { mutableStateOf(emptyList()) }
    var pendingCapture by rememberSaveable(stateSaver = PendingCaptureSaver) { mutableStateOf(null) }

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

    fun dismiss() {
        drafts.forEach { onDiscardCapture(it.relativePath) }
        pendingCapture?.let { onDiscardCapture(it.relativePath) }
        onDismiss()
    }

    val takePicture = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture(), ::onCaptureResult)
    val captureVideo = rememberLauncherForActivityResult(ActivityResultContracts.CaptureVideo(), ::onCaptureResult)
    val pickFromGallery = rememberGalleryImportLauncher { imported -> drafts = drafts + imported }

    ModalBottomSheet(onDismissRequest = ::dismiss, sheetState = sheetState) {
        MarkPointContent(
            form = form,
            hasFix = hasFix,
            initialLat = initialLat,
            initialLon = initialLon,
            mapMode = mapMode,
            drafts = drafts,
            onDraftsChange = { drafts = it },
            onDiscardCapture = onDiscardCapture,
            onPhoto = {
                val capture = onPreparePhotoCapture()
                pendingCapture = PendingCapture(WaypointMediaType.PHOTO, capture.relativePath)
                takePicture.launch(capture.uri)
            },
            onVideo = {
                val capture = onPrepareVideoCapture()
                pendingCapture = PendingCapture(WaypointMediaType.VIDEO, capture.relativePath)
                captureVideo.launch(capture.uri)
            },
            onGallery = {
                pickFromGallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
            },
            onCancel = ::dismiss,
            onSave = { name, note, style, ts, lat, lon -> onSave(name, note, style, drafts, ts, lat, lon) },
        )
    }
}
