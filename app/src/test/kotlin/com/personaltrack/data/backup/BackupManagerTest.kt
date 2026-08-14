package com.personaltrack.data.backup

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.personaltrack.data.db.PersonalTrackDatabase
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipInputStream

@RunWith(RobolectricTestRunner::class)
class BackupManagerTest {
    @Test
    fun `exportAll produces a zip with the db file, manifest, photos and videos`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val database = PersonalTrackDatabase.build(context)
            database.openHelper.writableDatabase // force the db file to actually exist on disk
            val photosDir = File(context.filesDir, "photos").apply { mkdirs() }
            File(photosDir, "photo1.jpg").writeBytes(byteArrayOf(1, 2, 3))
            val videosDir = File(context.filesDir, "videos").apply { mkdirs() }
            File(videosDir, "video1.mp4").writeBytes(byteArrayOf(4, 5, 6))

            val manager = BackupManager(context, database)
            val out = ByteArrayOutputStream()
            manager.exportAll(out)

            val entries = readZipEntryNames(out.toByteArray())
            assertTrue(entries.contains(PersonalTrackDatabase.NAME))
            assertTrue(entries.contains("manifest.json"))
            assertTrue(entries.any { it.startsWith("photos/") })
            assertTrue(entries.any { it.startsWith("videos/") })

            database.close()
        }

    @Test
    fun `restore round-trips a previously exported backup, including videos`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val database = PersonalTrackDatabase.build(context)
            database.tripDao().insertTrip(com.personaltrack.data.db.TripEntity(startTs = 1L))
            database.openHelper.writableDatabase
            val videosDir = File(context.filesDir, "videos").apply { mkdirs() }
            File(videosDir, "video1.mp4").writeBytes(byteArrayOf(4, 5, 6))

            val manager = BackupManager(context, database)
            val out = ByteArrayOutputStream()
            manager.exportAll(out)

            videosDir.deleteRecursively()
            val result = manager.restore(ByteArrayInputStream(out.toByteArray()))

            assertTrue(result is RestoreResult.RestartRequired)
            val restoredVideo = File(context.filesDir, "videos/video1.mp4")
            assertTrue(restoredVideo.isFile)
            assertEquals(listOf<Byte>(4, 5, 6), restoredVideo.readBytes().toList())
        }

    @Test
    fun `restore of a backup without videos leaves videos untouched and does not fail`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val database = PersonalTrackDatabase.build(context)
            database.openHelper.writableDatabase

            val manager = BackupManager(context, database)
            val out = ByteArrayOutputStream()
            manager.exportAll(out) // no photos/, no videos/ dir on disk at export time

            val entries = readZipEntryNames(out.toByteArray())
            assertTrue(entries.none { it.startsWith("videos/") })

            val result = manager.restore(ByteArrayInputStream(out.toByteArray()))

            assertTrue(result is RestoreResult.RestartRequired)
        }

    @Test
    fun `restore rejects an invalid archive and leaves the database intact`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val database = PersonalTrackDatabase.build(context)
            database.openHelper.writableDatabase
            val dbFile = context.getDatabasePath(PersonalTrackDatabase.NAME)
            val sizeBefore = dbFile.length()

            val manager = BackupManager(context, database)
            val result = manager.restore(ByteArrayInputStream("not a zip file".toByteArray()))

            assertTrue(result is RestoreResult.Failure)
            assertEquals(sizeBefore, dbFile.length())

            database.close()
        }

    private fun readZipEntryNames(bytes: ByteArray): List<String> {
        val entries = mutableListOf<String>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                entries.add(entry.name)
                zip.closeEntry()
                entry = zip.nextEntry
            }
        }
        return entries
    }
}
