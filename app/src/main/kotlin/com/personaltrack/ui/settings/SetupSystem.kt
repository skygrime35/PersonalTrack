package com.personaltrack.ui.settings

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.provider.Settings
import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.BatterySaver
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.RocketLaunch
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.core.content.getSystemService
import androidx.core.net.toUri
import com.personaltrack.R
import com.personaltrack.data.settings.DetectedSetupState
import com.personaltrack.data.settings.ManufacturerFamily
import com.personaltrack.data.settings.SetupStepId
import com.personaltrack.recording.PermissionsState

/** Static presentation of one setup step: icon, texts and the label of its action button (null = no system screen to open). */
internal class SetupStepContent(
    val icon: ImageVector,
    @StringRes val title: Int,
    @StringRes val why: Int,
    @StringRes val action: Int? = null,
)

internal fun setupStepContent(id: SetupStepId): SetupStepContent =
    when (id) {
        SetupStepId.LOCATION ->
            SetupStepContent(
                Icons.Filled.MyLocation,
                R.string.setup_location_title,
                R.string.setup_location_why,
                R.string.setup_allow_action,
            )
        SetupStepId.BACKGROUND_LOCATION ->
            SetupStepContent(
                Icons.Filled.LocationOn,
                R.string.setup_background_title,
                R.string.setup_background_why,
                R.string.setup_open_settings,
            )
        SetupStepId.NOTIFICATIONS ->
            SetupStepContent(
                Icons.Filled.Notifications,
                R.string.setup_notifications_title,
                R.string.setup_notifications_why,
                R.string.setup_allow_action,
            )
        SetupStepId.BATTERY ->
            SetupStepContent(
                Icons.Filled.BatteryChargingFull,
                R.string.setup_battery_title,
                R.string.setup_battery_why,
                R.string.setup_battery_action,
            )
        SetupStepId.LOCK_IN_RECENTS -> SetupStepContent(Icons.Filled.Lock, R.string.setup_lock_title, R.string.setup_lock_why)
        SetupStepId.XIAOMI_AUTOSTART ->
            SetupStepContent(
                Icons.Filled.RocketLaunch,
                R.string.setup_autostart_title,
                R.string.setup_autostart_why,
                R.string.setup_autostart_action,
            )
        SetupStepId.XIAOMI_BATTERY_SAVER ->
            SetupStepContent(Icons.Filled.BatterySaver, R.string.setup_saver_title, R.string.setup_saver_why, R.string.setup_saver_action)
    }

/** The manual how-to shown under a manual step, or null when the step is detected. Wording follows the manufacturer. */
@StringRes
internal fun setupTutorial(
    id: SetupStepId,
    family: ManufacturerFamily,
): Int? =
    when (id) {
        SetupStepId.LOCK_IN_RECENTS ->
            when (family) {
                ManufacturerFamily.XIAOMI -> R.string.setup_lock_tutorial_xiaomi
                ManufacturerFamily.SAMSUNG -> R.string.setup_lock_tutorial_samsung
                ManufacturerFamily.GENERIC -> R.string.setup_lock_tutorial_generic
            }
        SetupStepId.XIAOMI_AUTOSTART -> R.string.setup_autostart_tutorial
        SetupStepId.XIAOMI_BATTERY_SAVER -> R.string.setup_saver_tutorial
        else -> null
    }

/** Reads the four detectable states from the system. */
internal fun readDetectedSetupState(context: Context): DetectedSetupState {
    val permissions = PermissionsState.from(context)
    val ignored = context.getSystemService<PowerManager>()?.isIgnoringBatteryOptimizations(context.packageName) == true
    return DetectedSetupState(
        fineLocationGranted = permissions.fineLocationGranted,
        backgroundLocationGranted = permissions.backgroundLocationGranted,
        notificationsGranted = permissions.notificationsGranted,
        batteryOptimizationIgnored = ignored,
    )
}

/** System screens the setup checklist opens; each falls back to the app details screen when the target is missing. */
internal object SetupIntents {
    private const val MIUI_SECURITY_CENTER = "com.miui.securitycenter"
    private const val MIUI_AUTOSTART_ACTIVITY = "com.miui.permcenter.autostart.AutoStartManagementActivity"
    private const val MIUI_APP_BATTERY_ACTION = "miui.intent.action.HIDDEN_APPS_CONFIG_ACTIVITY"
    private const val MIUI_APP_BATTERY_PACKAGE_EXTRA = "package_name"

    fun appDetails(context: Context) = launch(context, Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri(context)), null)

    fun appNotifications(context: Context) =
        launch(
            context,
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri(context)),
        )

    /** The system dialog that exempts the app from battery optimization (the permission is declared in the manifest). */
    fun ignoreBatteryOptimizations(context: Context) =
        launch(
            context,
            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, packageUri(context)),
            Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
        )

    /** MIUI / HyperOS security center Autostart list; unofficial component, best effort. */
    fun miuiAutostart(context: Context) =
        launch(
            context,
            Intent().setComponent(ComponentName(MIUI_SECURITY_CENTER, MIUI_AUTOSTART_ACTIVITY)),
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri(context)),
        )

    /** MIUI / HyperOS per-app battery saver screen; unofficial action, best effort. */
    fun miuiBatterySaver(context: Context) =
        launch(
            context,
            Intent(MIUI_APP_BATTERY_ACTION).putExtra(MIUI_APP_BATTERY_PACKAGE_EXTRA, context.packageName),
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri(context)),
        )

    private fun packageUri(context: Context) = "package:${context.packageName}".toUri()

    private fun launch(
        context: Context,
        intent: Intent,
        fallback: Intent?,
    ) {
        val attempt = { target: Intent -> runCatching { context.startActivity(target.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }
        val result = attempt(intent)
        if (result.isFailure && fallback != null) attempt(fallback)
    }
}
