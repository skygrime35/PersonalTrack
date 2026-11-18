package com.personaltrack.ui.settings

import android.content.Context
import android.os.PowerManager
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

internal fun setupStepContent(
    id: SetupStepId,
    family: ManufacturerFamily,
): SetupStepContent =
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
        SetupStepId.AUTOSTART ->
            SetupStepContent(
                Icons.Filled.RocketLaunch,
                autostartTitle(family),
                R.string.setup_autostart_why,
                R.string.setup_open_settings,
            )
        SetupStepId.OEM_BATTERY ->
            SetupStepContent(
                Icons.Filled.BatterySaver,
                oemBatteryTitle(family),
                R.string.setup_oem_battery_why,
                R.string.setup_open_settings,
            )
    }

@StringRes
private fun autostartTitle(family: ManufacturerFamily): Int =
    when (family) {
        ManufacturerFamily.HUAWEI -> R.string.setup_autostart_title_huawei
        ManufacturerFamily.OPPO -> R.string.setup_autostart_title_oppo
        else -> R.string.setup_autostart_title
    }

@StringRes
private fun oemBatteryTitle(family: ManufacturerFamily): Int =
    when (family) {
        ManufacturerFamily.SAMSUNG -> R.string.setup_oem_battery_title_samsung
        ManufacturerFamily.OPPO -> R.string.setup_oem_battery_title_oppo
        ManufacturerFamily.VIVO -> R.string.setup_oem_battery_title_vivo
        else -> R.string.setup_oem_battery_title_xiaomi
    }

/** The manual how-to shown under a manual step, or null when the step is detected. Wording follows the manufacturer. */
@StringRes
internal fun setupTutorial(
    id: SetupStepId,
    family: ManufacturerFamily,
): Int? =
    when (id) {
        SetupStepId.LOCK_IN_RECENTS -> lockTutorial(family)
        SetupStepId.AUTOSTART -> autostartTutorial(family)
        SetupStepId.OEM_BATTERY -> oemBatteryTutorial(family)
        else -> null
    }

@StringRes
private fun lockTutorial(family: ManufacturerFamily): Int =
    when (family) {
        ManufacturerFamily.XIAOMI -> R.string.setup_lock_tutorial_xiaomi
        ManufacturerFamily.SAMSUNG -> R.string.setup_lock_tutorial_samsung
        ManufacturerFamily.HUAWEI -> R.string.setup_lock_tutorial_huawei
        ManufacturerFamily.OPPO -> R.string.setup_lock_tutorial_oppo
        ManufacturerFamily.VIVO -> R.string.setup_lock_tutorial_vivo
        ManufacturerFamily.STOCK_LIKE, ManufacturerFamily.GENERIC -> R.string.setup_lock_tutorial_generic
    }

@StringRes
private fun autostartTutorial(family: ManufacturerFamily): Int =
    when (family) {
        ManufacturerFamily.HUAWEI -> R.string.setup_autostart_tutorial_huawei
        ManufacturerFamily.OPPO -> R.string.setup_autostart_tutorial_oppo
        ManufacturerFamily.VIVO -> R.string.setup_autostart_tutorial_vivo
        else -> R.string.setup_autostart_tutorial_xiaomi
    }

@StringRes
private fun oemBatteryTutorial(family: ManufacturerFamily): Int =
    when (family) {
        ManufacturerFamily.SAMSUNG -> R.string.setup_oem_battery_tutorial_samsung
        ManufacturerFamily.OPPO -> R.string.setup_oem_battery_tutorial_oppo
        ManufacturerFamily.VIVO -> R.string.setup_oem_battery_tutorial_vivo
        else -> R.string.setup_oem_battery_tutorial_xiaomi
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
