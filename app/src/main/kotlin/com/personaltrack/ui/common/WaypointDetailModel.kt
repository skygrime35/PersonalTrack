package com.personaltrack.ui.common

import androidx.compose.runtime.saveable.Saver
import com.personaltrack.data.db.WaypointMediaEntity
import com.personaltrack.data.db.WaypointMediaType

internal enum class SheetMode { VIEW, EDIT }

/** One media item newly added during an edit session, not yet persisted (mirrors [com.personaltrack.ui.record.MediaDraft]). */
internal data class NewMediaDraft(
    val type: WaypointMediaType,
    val relativePath: String,
    val title: String,
    val description: String,
)

/** In-flight capture handed to the system camera/camcorder, not yet resolved into a [NewMediaDraft]. */
internal data class PendingCapture(val type: WaypointMediaType, val relativePath: String)

/** Working copy of an existing [WaypointMediaEntity] being edited: title/description text plus a removal flag. */
internal data class ExistingMediaEdit(
    val original: WaypointMediaEntity,
    val title: String,
    val description: String,
    val removed: Boolean = false,
)

/** What [MediaViewerOverlay] should show — resolved from either an existing media row or an in-session draft. */
internal data class ViewerTarget(val type: WaypointMediaType, val path: String)

internal val NewMediaDraftListSaver: Saver<List<NewMediaDraft>, List<String>> =
    Saver(
        save = { drafts -> drafts.flatMap { listOf(it.type.name, it.relativePath, it.title, it.description) } },
        restore = { flat ->
            flat.chunked(4).map { (type, path, title, description) ->
                NewMediaDraft(WaypointMediaType.valueOf(type), path, title, description)
            }
        },
    )

internal val PendingCaptureSaver: Saver<PendingCapture?, List<String>> =
    Saver(
        save = { pending -> pending?.let { listOf(it.type.name, it.relativePath) } ?: emptyList() },
        restore = { flat -> if (flat.isEmpty()) null else PendingCapture(WaypointMediaType.valueOf(flat[0]), flat[1]) },
    )
