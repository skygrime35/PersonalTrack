package com.personaltrack.recording.sensors

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.Looper
import androidx.core.content.getSystemService
import androidx.core.location.LocationManagerCompat
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority

/**
 * Abstraction over where fixes come from, so the recording pipeline can be wired to either the
 * fused provider (current behavior) or raw GPS (see [RawGpsLocationSource]) without branching on
 * the concrete implementation. [start] returns whether updates were actually requested; the caller
 * is expected to check [start]'s result rather than assume success.
 */
interface LocationSource {
    /**
     * Requests updates at [intervalMillis], allowing delivery down to [minUpdateIntervalMillis]
     * (0 = uncapped, matching [com.google.android.gms.location.LocationRequest]'s own convention),
     * optionally waiting for an accurate first fix ([waitForAccurateLocation]). [onFix] is invoked
     * on the main looper for every delivered fix. Returns `false` and requests nothing when fine
     * location is not granted or the underlying provider is disabled — callers must not assume a
     * pending request exists after a `false` return.
     */
    fun start(
        intervalMillis: Long,
        minUpdateIntervalMillis: Long,
        waitForAccurateLocation: Boolean,
        onFix: (Location) -> Unit,
    ): Boolean

    /** Stops any pending request. Safe to call when nothing was started. */
    fun stop()
}

/** Which physical source produced a fix, for callers that log/score fixes differently by origin. */
data class FixMetadata(val providerTag: String)

/** `"gps"` for a bare [LocationManager.GPS_PROVIDER] fix, `"fused"` for anything else (fused
 *  provider, network provider, or an unset/unknown provider string). */
fun Location.providerTag(): String = if (provider == LocationManager.GPS_PROVIDER) "gps" else "fused"

/**
 * Reproduces the [LocationRequest] currently built in `RecordingService.startLocationUpdates`
 * (PRIORITY_HIGH_ACCURACY, matching min-update-interval/max-update-delay/wait-for-accurate-location
 * behavior), delivered through [FusedLocationProviderClient] on the main looper. Extracted as its
 * own class so a future wiring can swap in [RawGpsLocationSource] without duplicating the request
 * shape.
 */
class FusedLocationSource(private val context: Context) : LocationSource {
    private val fusedClient: FusedLocationProviderClient = LocationServices.getFusedLocationProviderClient(context)
    private val locationManager: LocationManager = context.getSystemService()!!
    private var callback: LocationCallback? = null

    // Permission checked by the caller via PermissionsState before this is reached; MissingPermission
    // is suppressed rather than duplicating that check here.
    @SuppressLint("MissingPermission")
    override fun start(
        intervalMillis: Long,
        minUpdateIntervalMillis: Long,
        waitForAccurateLocation: Boolean,
        onFix: (Location) -> Unit,
    ): Boolean {
        stop()
        if (!hasFineLocation(context)) return false
        if (!LocationManagerCompat.isLocationEnabled(locationManager)) return false

        val request =
            LocationRequest.Builder(intervalMillis)
                .setPriority(Priority.PRIORITY_HIGH_ACCURACY)
                .setMinUpdateIntervalMillis(minUpdateIntervalMillis)
                .setMaxUpdateDelayMillis(0)
                .setWaitForAccurateLocation(waitForAccurateLocation)
                .build()
        val newCallback =
            object : LocationCallback() {
                override fun onLocationResult(result: LocationResult) {
                    result.lastLocation?.let(onFix)
                }
            }
        callback = newCallback
        return runCatching { fusedClient.requestLocationUpdates(request, newCallback, Looper.getMainLooper()) }
            .fold(onSuccess = { true }, onFailure = {
                callback = null
                false
            })
    }

    override fun stop() {
        callback?.let { fusedClient.removeLocationUpdates(it) }
        callback = null
    }
}

/**
 * Direct, unmixed GNSS-chip fixes via [LocationManager.GPS_PROVIDER] — no Wi-Fi/cell blending, no
 * fused-provider internal smoothing (see `research-android-apis.md` §1). On API 31+ uses the
 * [android.location.LocationRequest]-based overload with high-accuracy quality; below that, the
 * legacy `(provider, minTimeMs, minDistanceM, listener)` overload, both delivered on the main
 * looper.
 */
class RawGpsLocationSource(private val context: Context) : LocationSource {
    private val locationManager: LocationManager = context.getSystemService()!!
    private var listener: android.location.LocationListener? = null

    // Permission checked by the caller via PermissionsState before this is reached; MissingPermission
    // is suppressed rather than duplicating that check here.
    @SuppressLint("MissingPermission")
    override fun start(
        intervalMillis: Long,
        minUpdateIntervalMillis: Long,
        waitForAccurateLocation: Boolean,
        onFix: (Location) -> Unit,
    ): Boolean {
        stop()
        if (!hasFineLocation(context)) return false
        if (!locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)) return false

        val newListener = android.location.LocationListener { onFix(it) }
        listener = newListener
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val request =
                android.location.LocationRequest.Builder(intervalMillis)
                    .setQuality(android.location.LocationRequest.QUALITY_HIGH_ACCURACY)
                    .setMinUpdateIntervalMillis(minUpdateIntervalMillis)
                    .build()
            locationManager.requestLocationUpdates(LocationManager.GPS_PROVIDER, request, context.mainExecutor, newListener)
        } else {
            locationManager.requestLocationUpdates(
                LocationManager.GPS_PROVIDER,
                intervalMillis,
                0f,
                newListener,
                Looper.getMainLooper(),
            )
        }
        return true
    }

    override fun stop() {
        listener?.let { locationManager.removeUpdates(it) }
        listener = null
    }
}

/** Shared with [GnssQualityMonitor], which needs the same guard before registering its callback. */
internal fun hasFineLocation(context: Context): Boolean =
    androidx.core.content.ContextCompat.checkSelfPermission(
        context,
        android.Manifest.permission.ACCESS_FINE_LOCATION,
    ) == android.content.pm.PackageManager.PERMISSION_GRANTED
