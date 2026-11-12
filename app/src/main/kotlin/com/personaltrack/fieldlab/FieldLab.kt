package com.personaltrack.fieldlab

import android.app.ActivityManager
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.OutputStream

private val Context.fieldLabStore by preferencesDataStore(name = "field_lab")

/**
 * The preprod field-test kit (ADR 0007), built by `AppContainer` only when `BuildConfig.FIELD_LAB`: the random settings
 * mode ([random], started here), the field-log files ([files], written by [FieldLogSession]), the export archives, the
 * process-exit reasons and the crash handler ([CrashCapture], installed here, at process start).
 */
class FieldLab(
    context: Context,
    private val settings: SettingsRepository,
    private val tripDao: TripDao,
    private val waypointDao: WaypointDao,
    private val presenter: TrackPresenter,
    private val scope: CoroutineScope,
    /** The random mode's own preferences; a test passes an isolated store. */
    private val store: DataStore<Preferences> = context.applicationContext.fieldLabStore,
) {
    val files = FieldLogFiles(context.applicationContext.noBackupFilesDir)
    val random = RandomSettingsMode(store, settings, scope).also { it.start() }

    init {
        captureExitReasons(context.applicationContext)
    }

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

    /** The recording's field log while a service session writes one ([FieldLogSession]): flushed by [CrashCapture]. */
    @Volatile
    var activeLog: FieldLogWriter? = null

    init {
        CrashCapture(files.exitLog, build, flush = { activeLog?.flush() }).install()
    }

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
            val exits = files.exitLog.takeIf { it.exists() }
            val manifest =
                FieldLabZip.manifest(
                    build,
                    System.currentTimeMillis(),
                    settings.recordingSettings.first(),
                    tripId,
                    listOfNotNull(log, exits),
                )
            FieldLabZip.writeTrip(out, { GpxWriter.writeTrip(trip, points, waypoints, it) }, log, manifest, exits)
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

    /** Logs the deaths of earlier processes (API 30+; a diagnostic, so any failure is swallowed). */
    private fun captureExitReasons(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val manager = context.getSystemService(ActivityManager::class.java) ?: return
        val read = {
            manager.getHistoricalProcessExitReasons(context.packageName, 0, MAX_EXIT_ENTRIES).map {
                ExitInfo(it.timestamp, it.reason, it.status, it.importance, it.pss, it.rss, it.description, it.processName)
            }
        }
        scope.launch(Dispatchers.IO) {
            try {
                ExitReasonCapture(store, files.exitLog, read).capture()
            } catch (e: Exception) {
                if (e is CancellationException) throw e
            }
        }
    }

    private companion object {
        const val MAX_EXIT_ENTRIES = 16
    }
}
