package com.personaltrack.ui.record

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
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

    private const val AUTHORITY_SUFFIX = ".fileprovider"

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
}
