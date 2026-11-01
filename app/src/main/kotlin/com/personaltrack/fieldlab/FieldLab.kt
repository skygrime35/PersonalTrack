package com.personaltrack.fieldlab

import android.content.Context
import android.os.Build
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.preferencesDataStore
import com.personaltrack.BuildConfig
import com.personaltrack.data.db.TripDao
import com.personaltrack.data.db.WaypointDao
import com.personaltrack.data.gpx.GpxWriter
import com.personaltrack.data.settings.SettingsRepository
import com.personaltrack.stats.TrackPresenter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.OutputStream

private val Context.fieldLabStore by preferencesDataStore(name = "field_lab")

/**
 * The preprod field-test kit (ADR 0007), built by `AppContainer` only when `BuildConfig.FIELD_LAB`: the random settings
 * mode ([random], started here), the field-log files ([files], written by [FieldLogSession]) and the export archives.
 */
class FieldLab(
    context: Context,
    private val settings: SettingsRepository,
    private val tripDao: TripDao,
    private val waypointDao: WaypointDao,
    private val presenter: TrackPresenter,
    scope: CoroutineScope,
    /** The random mode's own preferences; a test passes an isolated store. */
    store: DataStore<Preferences> = context.applicationContext.fieldLabStore,
) {
    val files = FieldLogFiles(context.applicationContext.noBackupFilesDir)
    val random = RandomSettingsMode(store, settings, scope).also { it.start() }

    val build =
        FieldLogRecords.BuildInfo(
            versionName = BuildConfig.VERSION_NAME,
            versionCode = BuildConfig.VERSION_CODE,
            sha = BuildConfig.GIT_SHA,
            buildType = BuildConfig.BUILD_TYPE,
            device = "${Build.MANUFACTURER} ${Build.MODEL}",
            sdk = Build.VERSION.SDK_INT,
            androidRelease = Build.VERSION.RELEASE,
        )

    /** Writes [tripId]'s archive ([FieldLabZip.writeTrip]); false when the trip no longer exists. */
    suspend fun exportTrip(
        tripId: Long,
        out: OutputStream,
    ): Boolean =
        withContext(Dispatchers.IO) {
            val trip = tripDao.getTrip(tripId) ?: return@withContext false
            // Same content as the regular GPX export (HistoryViewModel.runExport).
            val points = presenter.mslCorrected(tripDao.getPoints(tripId))
            val waypoints = waypointDao.getForTrip(tripId)
            val log = files.forTrip(tripId).takeIf { it.exists() }
            val manifest =
                FieldLabZip.manifest(
                    build,
                    System.currentTimeMillis(),
                    settings.recordingSettings.first(),
                    tripId,
                    listOfNotNull(log),
                )
            FieldLabZip.writeTrip(out, { GpxWriter.writeTrip(trip, points, waypoints, it) }, log, manifest)
            true
        }

    /** Writes every field log into one archive ([FieldLabZip.writeAll]). */
    suspend fun exportAll(out: OutputStream) =
        withContext(Dispatchers.IO) {
            val logs = files.all()
            FieldLabZip.writeAll(
                out,
                logs,
                FieldLabZip.manifest(build, System.currentTimeMillis(), settings.recordingSettings.first(), null, logs),
            )
        }
}
