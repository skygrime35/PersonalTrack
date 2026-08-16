package com.personaltrack.ui.record

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.test.core.app.ApplicationProvider
import com.personaltrack.data.db.WaypointMediaType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import java.io.File

/**
 * Minimal content provider used only to exercise [WaypointCapture.importFromUri] against a real
 * `content://` uri: it serves a fixed [type] for [getType] and streams [file] for [openFile], mirroring
 * just enough of the real Photo Picker contract (mime lookup + byte stream) without pulling in a mocking
 * framework.
 */
class FakeGalleryProvider : ContentProvider() {
    override fun onCreate() = true

    override fun getType(uri: Uri): String? = registry[uri]?.first

    override fun openFile(
        uri: Uri,
        mode: String,
    ): ParcelFileDescriptor? {
        val file = registry[uri]?.second ?: return null
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun insert(
        uri: Uri,
        values: ContentValues?,
    ): Uri? = null

    override fun delete(
        uri: Uri,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0

    companion object {
        const val AUTHORITY = "com.personaltrack.test.gallery"

        /** uri -> (mime type or null, backing file). Populated by each test before use. */
        val registry = mutableMapOf<Uri, Pair<String?, File>>()
    }
}

@RunWith(RobolectricTestRunner::class)
class WaypointCaptureTest {
    private fun registerFakeUri(
        name: String,
        mime: String?,
        content: ByteArray,
    ): Uri {
        Robolectric.buildContentProvider(FakeGalleryProvider::class.java).create(FakeGalleryProvider.AUTHORITY)
        val context = ApplicationProvider.getApplicationContext<Context>()
        val sourceFile = File(context.cacheDir, name).apply { writeBytes(content) }
        val uri = Uri.parse("content://${FakeGalleryProvider.AUTHORITY}/$name")
        FakeGalleryProvider.registry[uri] = mime to sourceFile
        return uri
    }

    @Test
    fun `importFromUri copies an image mime into photos with matching content`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val bytes = byteArrayOf(1, 2, 3, 4, 5)
        val uri = registerFakeUri("pic.png", "image/png", bytes)

        val imported = WaypointCapture.importFromUri(context, uri)

        assertEquals(WaypointMediaType.PHOTO, imported?.type)
        assertTrue(imported!!.relativePath.startsWith("photos/"))
        assertTrue(imported.relativePath.endsWith(".jpg"))
        val copied = File(context.filesDir, imported.relativePath)
        assertTrue(copied.exists())
        assertTrue(bytes.contentEquals(copied.readBytes()))
    }

    @Test
    fun `importFromUri copies a video mime into videos with matching content`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val bytes = byteArrayOf(9, 8, 7, 6, 5, 4, 3, 2, 1)
        val uri = registerFakeUri("clip.mov", "video/quicktime", bytes)

        val imported = WaypointCapture.importFromUri(context, uri)

        assertEquals(WaypointMediaType.VIDEO, imported?.type)
        assertTrue(imported!!.relativePath.startsWith("videos/"))
        assertTrue(imported.relativePath.endsWith(".mp4"))
        val copied = File(context.filesDir, imported.relativePath)
        assertTrue(bytes.contentEquals(copied.readBytes()))
    }

    @Test
    fun `importFromUri returns null for an unsupported mime`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val uri = registerFakeUri("doc.pdf", "application/pdf", byteArrayOf(1))

        assertNull(WaypointCapture.importFromUri(context, uri))
    }

    @Test
    fun `importFromUri returns null when the mime can't be resolved`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val uri = registerFakeUri("unknown", null, byteArrayOf(1))

        assertNull(WaypointCapture.importFromUri(context, uri))
    }

    @Test
    fun `photo relative path is nested under photos and named after the uuid`() {
        val uuid = "abc-123"
        assertEquals("photos/abc-123.jpg", WaypointCapture.photoRelativePathFor(uuid))
    }

    @Test
    fun `photo relative path never escapes the photos directory`() {
        val path = WaypointCapture.photoRelativePathFor("whatever")
        assertTrue(path.startsWith("photos/"))
        assertTrue(path.endsWith(".jpg"))
    }

    @Test
    fun `video relative path is nested under videos and named after the uuid`() {
        val uuid = "abc-123"
        assertEquals("videos/abc-123.mp4", WaypointCapture.videoRelativePathFor(uuid))
    }

    @Test
    fun `video relative path never escapes the videos directory`() {
        val path = WaypointCapture.videoRelativePathFor("whatever")
        assertTrue(path.startsWith("videos/"))
        assertTrue(path.endsWith(".mp4"))
    }
}
