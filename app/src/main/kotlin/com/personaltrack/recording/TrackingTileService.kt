package com.personaltrack.recording

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.personaltrack.MainActivity
import com.personaltrack.PersonalTrackApp
import com.personaltrack.R
import com.personaltrack.core.UnitSystem
import com.personaltrack.data.settings.AppLocale
import com.personaltrack.stats.MeasureFormatter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Quick Settings toggle. Reflects [RecordingController.state] live while the panel is open, and on
 * Android 13/14+ (no location permission) opens [MainActivity] instead of silently failing to start
 * the service — a foreground service without location permission would be killed by the system anyway.
 */
class TrackingTileService : TileService() {
    private var scopeJob: Job? = null

    private val app get() = application as PersonalTrackApp
    private val controller get() = app.container.recordingController

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLocale.wrap(newBase))
    }

    override fun onStartListening() {
        super.onStartListening()
        val job = SupervisorJob()
        scopeJob = job
        CoroutineScope(Dispatchers.Main + job).launch {
            combine(controller.state, app.container.settings.unitSystem) { snapshot, units -> snapshot to units }
                .collectLatest { (snapshot, units) ->
                    render(snapshot.status == RecordingStatus.RECORDING, snapshot.distanceMeters, units)
                }
        }
    }

    override fun onStopListening() {
        scopeJob?.cancel()
        scopeJob = null
        super.onStopListening()
    }

    override fun onClick() {
        super.onClick()
        if (!PermissionsState.from(this).fineLocationGranted) {
            openAppInstead()
            return
        }
        val recording = controller.state.value.status == RecordingStatus.RECORDING
        if (recording) controller.stop() else controller.start()
        TileService.requestListeningState(this, ComponentName(this, TrackingTileService::class.java))
    }

    private fun openAppInstead() {
        val intent = Intent(this, MainActivity::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val pendingIntent = PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE)
            startActivityAndCollapse(pendingIntent)
        } else {
            // Safe: this branch only runs below API 34, where the Intent overload is the correct call.
            @Suppress("DEPRECATION")
            @SuppressLint("StartActivityAndCollapseDeprecated")
            startActivityAndCollapse(intent)
        }
    }

    private fun render(
        recording: Boolean,
        distanceMeters: Double,
        units: UnitSystem,
    ) {
        val tile = qsTile ?: return
        val strings = AppLocale.localized(this)
        val formatter = MeasureFormatter(AppLocale.locale(strings), units)
        tile.state = if (recording) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.subtitle = if (recording) formatter.distancePrecise(distanceMeters) else null
        tile.icon = Icon.createWithResource(this, R.drawable.ic_tile_track)
        tile.label = strings.getString(R.string.tile_label)
        tile.updateTile()
    }
}
