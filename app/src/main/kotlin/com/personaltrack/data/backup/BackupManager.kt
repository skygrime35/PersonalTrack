package com.personaltrack.data.backup

import android.content.Context
import com.personaltrack.data.db.PersonalTrackDatabase
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

sealed interface RestoreResult {
    /** Restore succeeded; the caller must restart the process before touching the database again. */
    data object RestartRequired : RestoreResult

    data class Failure(val reason: String) : RestoreResult
}

/**
 * Full-app backup (must-have #11): database + photos + manifest zipped together, and restored
 * back in place. The database is only closed/replaced once the archive has been validated, so an
 * invalid backup file never touches the live data. The DEM tile store under `filesDir/dem/`
 * (see [com.personaltrack.map.dem.DemTileStore]) is deliberately outside this backup's scope —
 * its content is public, re-downloadable elevation tiles, not user data.
 */
class BackupManager(
    private val context: Context,
    private val database: PersonalTrackDatabase,
) {
    /** Flushes the WAL into the main db file, then zips db + photos/ + manifest.json into [out]. */
    suspend fun exportAll(out: OutputStream) {
        checkpointWal()
        ZipOutputStream(out).use { zip ->
            writeDbEntry(zip)
            writePhotosEntries(zip)
            writeManifestEntry(zip)
        }
    }

    /**
     * Validates [input] as a backup archive, then replaces the local database and photos in place.
     * On success, returns [RestoreResult.RestartRequired] — the caller must restart the app process
     * since the Room instance held elsewhere in the app is now stale. On any validation failure,
     * returns [RestoreResult.Failure] and leaves the current database/photos untouched.
     *
     * The manifest's `schemaVersion` is only checked for presence, never compared against
     * [SCHEMA_VERSION]: a backup written by an older app version (e.g. schema 1, pre-terrain) is
     * accepted as-is. The restored database file itself carries its own Room schema version, so
     * on the next app launch Room runs the normal migration chain (e.g. `MIGRATION_1_2`) against
     * the restored file before any query touches it — restoring an older backup is safe by
     * construction, not because this method inspects the version.
     */
    suspend fun restore(input: InputStream): RestoreResult {
        val stagingDir = File(context.filesDir, STAGING_DIR)
        stagingDir.deleteRecursively()
        stagingDir.mkdirs()
        try {
            val extracted = extractToStaging(input, stagingDir) ?: return invalidBackup(stagingDir)
            if (!extracted.contains(ENTRY_DB) || !extracted.contains(ENTRY_MANIFEST)) {
                return invalidBackup(stagingDir)
            }
            val manifest = File(stagingDir, ENTRY_MANIFEST)
            if (!manifest.readText(Charsets.UTF_8).contains("\"schemaVersion\"")) {
                return invalidBackup(stagingDir)
            }

            applyStagedRestore(stagingDir)
            return RestoreResult.RestartRequired
        } catch (e: IOException) {
            return RestoreResult.Failure("Could not read backup file: ${e.message}")
        } finally {
            stagingDir.deleteRecursively()
        }
    }

    private fun invalidBackup(stagingDir: File): RestoreResult.Failure {
        stagingDir.deleteRecursively()
        return RestoreResult.Failure("Invalid backup file: missing database or manifest")
    }

    /** Unzips [input] under [stagingDir], rejecting path-traversal entries. Returns the entry names. */
    private fun extractToStaging(
        input: InputStream,
        stagingDir: File,
    ): Set<String>? {
        val entries = mutableSetOf<String>()
        try {
            ZipInputStream(input).use { zip ->
                var entry = zip.nextEntry
                while (entry != null) {
                    val name = entry.name
                    if (!entry.isDirectory && !name.contains("..")) {
                        val target = File(stagingDir, name)
                        target.parentFile?.mkdirs()
                        target.outputStream().use { output -> zip.copyTo(output) }
                        entries.add(name)
                    }
                    zip.closeEntry()
                    entry = zip.nextEntry
                }
            }
        } catch (e: ZipException) {
            return null
        }
        return entries
    }

    private fun applyStagedRestore(stagingDir: File) {
        database.close()

        val dbFile = context.getDatabasePath(PersonalTrackDatabase.NAME)
        File(dbFile.path + "-wal").delete()
        File(dbFile.path + "-shm").delete()
        File(stagingDir, ENTRY_DB).copyTo(dbFile, overwrite = true)

        val photosSource = File(stagingDir, PHOTOS_DIR)
        val photosDest = File(context.filesDir, PHOTOS_DIR)
        if (photosSource.isDirectory) {
            photosDest.deleteRecursively()
            photosSource.copyRecursively(photosDest, overwrite = true)
        }
    }

    private fun checkpointWal() {
        database.openHelper.writableDatabase.query("PRAGMA wal_checkpoint(TRUNCATE)").use { it.moveToFirst() }
    }

    private fun writeDbEntry(zip: ZipOutputStream) {
        zip.putNextEntry(ZipEntry(ENTRY_DB))
        context.getDatabasePath(PersonalTrackDatabase.NAME).inputStream().use { it.copyTo(zip) }
        zip.closeEntry()
    }

    private fun writePhotosEntries(zip: ZipOutputStream) {
        val photosDir = File(context.filesDir, PHOTOS_DIR)
        if (!photosDir.isDirectory) return
        photosDir.walkTopDown().filter { it.isFile }.forEach { file ->
            val relative = "$PHOTOS_DIR/${photosDir.toPath().relativize(file.toPath())}"
            zip.putNextEntry(ZipEntry(relative))
            file.inputStream().use { it.copyTo(zip) }
            zip.closeEntry()
        }
    }

    private fun writeManifestEntry(zip: ZipOutputStream) {
        zip.putNextEntry(ZipEntry(ENTRY_MANIFEST))
        zip.write(buildManifest().toByteArray(Charsets.UTF_8))
        zip.closeEntry()
    }

    private fun buildManifest(): String {
        val appVersion =
            runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }
                .getOrNull() ?: "unknown"
        return "{\"schemaVersion\":$SCHEMA_VERSION,\"appVersion\":\"$appVersion\",\"exportTs\":${System.currentTimeMillis()}}"
    }

    companion object {
        private const val SCHEMA_VERSION = 2
        private const val PHOTOS_DIR = "photos"
        private const val STAGING_DIR = "restore_staging"
        private const val ENTRY_DB = PersonalTrackDatabase.NAME
        private const val ENTRY_MANIFEST = "manifest.json"
    }
}
