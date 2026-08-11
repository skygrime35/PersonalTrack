package com.personaltrack.recording

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat

/** Snapshot of the permissions the recording engine cares about, consultable by the UI and the tile. */
data class PermissionsState(
    val fineLocationGranted: Boolean,
    val backgroundLocationGranted: Boolean,
    val notificationsGranted: Boolean,
    val coarseLocationGranted: Boolean = true,
) {
    /** Minimum required to start a recording session; background/notifications are best-effort. */
    val canRecord: Boolean get() = fineLocationGranted

    /** Android 12+ "Approximate location only" case: the user granted coarse but declined fine. */
    val approximateLocationOnly: Boolean get() = !fineLocationGranted && coarseLocationGranted

    companion object {
        fun from(context: Context): PermissionsState {
            fun granted(permission: String) = ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

            val notifications =
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    granted(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    true
                }
            val background =
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    granted(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
                } else {
                    true
                }
            return PermissionsState(
                fineLocationGranted = granted(Manifest.permission.ACCESS_FINE_LOCATION),
                backgroundLocationGranted = background,
                notificationsGranted = notifications,
                coarseLocationGranted = granted(Manifest.permission.ACCESS_COARSE_LOCATION),
            )
        }
    }
}
