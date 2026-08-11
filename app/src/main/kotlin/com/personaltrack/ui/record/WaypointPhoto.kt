package com.personaltrack.ui.record

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File
import java.util.UUID

/**
 * Builds the destination a waypoint photo capture writes into. The camera intent is handed the
 * [Capture.uri] via `EXTRA_OUTPUT` and writes the final JPEG straight to that file, so there is no
 * extra copy pass afterwards — [Capture.relativePath] (relative to `filesDir`) is what gets stored
 * on [com.personaltrack.data.db.WaypointEntity.photoPath].
 */
object WaypointPhoto {
    data class Capture(val uri: Uri, val relativePath: String)

    private const val AUTHORITY_SUFFIX = ".fileprovider"

    /** Pure naming rule, unit-tested; [prepare] below needs a real [Context] so it is exercised at the emulator pass instead. */
    fun relativePathFor(uuid: String): String = "photos/$uuid.jpg"

    fun prepare(context: Context): Capture {
        val relativePath = relativePathFor(UUID.randomUUID().toString())
        val file = File(context.filesDir, relativePath)
        file.parentFile?.mkdirs()
        val uri = FileProvider.getUriForFile(context, context.packageName + AUTHORITY_SUFFIX, file)
        return Capture(uri, relativePath)
    }
}
