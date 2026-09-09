package com.personaltrack.recording.sensors

import android.annotation.SuppressLint
import android.content.Context
import android.location.GnssStatus
import android.location.LocationManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.getSystemService

/**
 * Android wrapper around `LocationManager.registerGnssStatusCallback`, turning each `GnssStatus`
 * update into a [GnssQuality] snapshot via the pure [GnssQualityScorer]. On API 30+ (`R`) uses the
 * `Executor` overload (the `Handler` overload is deprecated from that version on); below it, the
 * `Handler` overload, both delivering on the main thread. Safe to [start]/[stop] repeatedly.
 */
class GnssQualityMonitor(private val context: Context) {
    private val locationManager: LocationManager = context.getSystemService()!!
    private var callback: GnssStatus.Callback? = null

    /** Most recent [GnssQuality] snapshot, `null` until the first `GnssStatus` update arrives after
     *  [start]. Callers should check [GnssQuality.isStale] before trusting it. */
    var latest: GnssQuality? = null
        private set

    // Permission checked by the caller via PermissionsState before this is reached; MissingPermission
    // is suppressed rather than duplicating that check here.
    @SuppressLint("MissingPermission")
    fun start(): Boolean {
        stop()
        if (!hasFineLocation(context)) return false

        val newCallback =
            object : GnssStatus.Callback() {
                override fun onSatelliteStatusChanged(status: GnssStatus) {
                    val count = status.satelliteCount
                    val usedInFix = BooleanArray(count) { status.usedInFix(it) }
                    val cn0DbHz = FloatArray(count) { status.getCn0DbHz(it) }
                    latest = GnssQualityScorer.score(usedInFix, cn0DbHz, count, SystemClock.elapsedRealtime())
                }
            }
        callback = newCallback
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            locationManager.registerGnssStatusCallback(context.mainExecutor, newCallback)
        } else {
            locationManager.registerGnssStatusCallback(newCallback, Handler(Looper.getMainLooper()))
        }
    }

    fun stop() {
        callback?.let { locationManager.unregisterGnssStatusCallback(it) }
        callback = null
    }
}
