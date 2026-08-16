package com.personaltrack.ui.record

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import com.personaltrack.data.db.WaypointMediaType
import java.io.File
import java.util.UUID

/**
 * Builds the destination a waypoint photo/video capture writes into. The camera/camcorder intent is
 * handed the [Capture.uri] via `EXTRA_OUTPUT` and writes the final file straight to it, so there is no
 * extra copy pass afterwards — [Capture.relativePath] (relative to `filesDir`) is what gets stored on
 * [com.personaltrack.data.db.WaypointMediaEntity.path].
 */
object WaypointCapture {
    data class Capture(val uri: Uri, val relativePath: String)

    /** Result of [importFromUri]: the resolved media kind and the file's path relative to `filesDir`. */
    data class Imported(val type: WaypointMediaType, val relativePath: String)

    private const val AUTHORITY_SUFFIX = ".fileprovider"
    private const val MIME_IMAGE_PREFIX = "image/"
    private const val MIME_VIDEO_PREFIX = "video/"
    private const val COPY_BUFFER_SIZE = 8 * 1024

    /** Pure naming rule, unit-tested; [preparePhoto] below needs a real [Context] so it is exercised at the emulator pass instead. */
    fun photoRelativePathFor(uuid: String): String = "photos/$uuid.jpg"

    /** Pure naming rule, unit-tested; [prepareVideo] below needs a real [Context] so it is exercised at the emulator pass instead. */
    fun videoRelativePathFor(uuid: String): String = "videos/$uuid.mp4"

    fun preparePhoto(context: Context): Capture = prepare(context, ::photoRelativePathFor)

    fun prepareVideo(context: Context): Capture = prepare(context, ::videoRelativePathFor)

    private fun prepare(
        context: Context,
        relativePathFor: (String) -> String,
    ): Capture {
        val relativePath = relativePathFor(UUID.randomUUID().toString())
        val file = File(context.filesDir, relativePath)
        file.parentFile?.mkdirs()
        val uri = FileProvider.getUriForFile(context, context.packageName + AUTHORITY_SUFFIX, file)
        return Capture(uri, relativePath)
    }

    /**
     * Rebuilds the FileProvider [Uri] for an already-prepared [relativePath] without touching the
     * filesystem. Used both to hand the camera intent its output target and to restore in-flight
     * capture state (e.g. a [Capture] surviving process death across the trip to the system camera app).
     */
    fun uriFor(
        context: Context,
        relativePath: String,
    ): Uri {
        val file = File(context.filesDir, relativePath)
        return FileProvider.getUriForFile(context, context.packageName + AUTHORITY_SUFFIX, file)
    }

    /** Deletes a capture's file — a cancelled/failed capture, or a draft removed/discarded before save. */
    fun discard(
        context: Context,
        relativePath: String,
    ) {
        File(context.filesDir, relativePath).delete()
    }

    /**
     * Copies a gallery item picked via the Photo Picker (`PickVisualMedia`, wired by the caller) into
     * app storage, resolving its kind from [android.content.ContentResolver.getType]. Image mimes
     * (`image` + any subtype) are copied to [photoRelativePathFor], video mimes (`video` + any subtype)
     * to [videoRelativePathFor]; any other mime (or a null one the resolver can't determine) yields
     * `null` without touching the filesystem.
     *
     * The internal extension is always `.jpg`/`.mp4` regardless of the source format (e.g. a picked PNG
     * or HEIC still lands as `.jpg`) — Coil and VideoView decode by content/sniffing, not by extension,
     * so the extension only needs to be a stable, predictable marker for our own directory layout.
     *
     * Copies by stream in [COPY_BUFFER_SIZE]-byte chunks; any failure (unreadable uri, I/O error) is
     * caught and returns `null`, deleting whatever partial file was written.
     */
    fun importFromUri(
        context: Context,
        uri: Uri,
    ): Imported? {
        val mime = context.contentResolver.getType(uri) ?: return null
        val type =
            when {
                mime.startsWith(MIME_IMAGE_PREFIX) -> WaypointMediaType.PHOTO
                mime.startsWith(MIME_VIDEO_PREFIX) -> WaypointMediaType.VIDEO
                else -> return null
            }
        val relativePath =
            when (type) {
                WaypointMediaType.PHOTO -> photoRelativePathFor(UUID.randomUUID().toString())
                WaypointMediaType.VIDEO -> videoRelativePathFor(UUID.randomUUID().toString())
            }
        val destination = File(context.filesDir, relativePath)
        val copied =
            runCatching {
                destination.parentFile?.mkdirs()
                context.contentResolver.openInputStream(uri)?.use { input ->
                    destination.outputStream().use { output ->
                        input.copyTo(output, bufferSize = COPY_BUFFER_SIZE)
                    }
                } ?: error("contentResolver.openInputStream returned null for $uri")
            }
        if (copied.isFailure) {
            destination.delete()
            return null
        }
        return Imported(type, relativePath)
    }
}
