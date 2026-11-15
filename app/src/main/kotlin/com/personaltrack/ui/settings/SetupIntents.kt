package com.personaltrack.ui.settings

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.core.net.toUri
import com.personaltrack.data.settings.ManufacturerFamily
import com.personaltrack.data.settings.SetupStepId

/**
 * One best-effort system screen: an explicit [pkg]/[cls] component and/or an [action], optionally with the app's package name
 * under [packageExtra]. All of these are unofficial OEM components that move between firmware versions.
 */
internal class OemTarget(
    private val pkg: String? = null,
    private val cls: String? = null,
    private val action: String? = null,
    private val packageExtra: String? = null,
) {
    fun toIntent(context: Context): Intent {
        val intent = Intent()
        if (action != null) intent.action = action
        if (pkg != null && cls != null) intent.component = ComponentName(pkg, cls)
        if (packageExtra != null) intent.putExtra(packageExtra, context.packageName)
        return intent
    }
}

/** System screens the setup checklist opens; each falls back to the app details screen when no target resolves. */
internal object SetupIntents {
    /** The only place to fix an OEM shortcut: candidate screens per (family, step), tried in order. */
    private val OEM_TARGETS: Map<Pair<ManufacturerFamily, SetupStepId>, List<OemTarget>> =
        mapOf(
            (ManufacturerFamily.XIAOMI to SetupStepId.AUTOSTART) to
                listOf(OemTarget("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity")),
            (ManufacturerFamily.XIAOMI to SetupStepId.OEM_BATTERY) to
                listOf(
                    OemTarget(action = "miui.intent.action.HIDDEN_APPS_CONFIG_ACTIVITY", packageExtra = "package_name"),
                    OemTarget("com.miui.powerkeeper", "com.miui.powerkeeper.ui.HiddenAppsConfigActivity", packageExtra = "package_name"),
                ),
            (ManufacturerFamily.SAMSUNG to SetupStepId.OEM_BATTERY) to
                listOf(
                    OemTarget("com.samsung.android.lool", "com.samsung.android.sm.battery.ui.BatteryActivity"),
                    OemTarget("com.samsung.android.lool", "com.samsung.android.sm.ui.battery.BatteryActivity"),
                ),
            (ManufacturerFamily.HUAWEI to SetupStepId.AUTOSTART) to
                listOf(
                    OemTarget("com.huawei.systemmanager", "com.huawei.systemmanager.appcontrol.activity.StartupAppControlActivity"),
                    OemTarget("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
                    OemTarget("com.huawei.systemmanager", "com.huawei.systemmanager.optimize.process.ProtectActivity"),
                ),
            (ManufacturerFamily.OPPO to SetupStepId.AUTOSTART) to
                listOf(
                    OemTarget("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"),
                    OemTarget("com.coloros.safecenter", "com.coloros.safecenter.startupapp.StartupAppListActivity"),
                    OemTarget("com.oppo.safe", "com.oppo.safe.permission.startup.StartupAppListActivity"),
                ),
            (ManufacturerFamily.OPPO to SetupStepId.OEM_BATTERY) to
                listOf(OemTarget("com.coloros.oppoguardelf", "com.coloros.powermanager.fuelgaue.PowerUsageModelActivity")),
            (ManufacturerFamily.VIVO to SetupStepId.AUTOSTART) to
                listOf(
                    OemTarget("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"),
                    OemTarget("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager"),
                ),
            (ManufacturerFamily.VIVO to SetupStepId.OEM_BATTERY) to
                listOf(
                    OemTarget("com.vivo.abe", "com.vivo.applicationbehaviorengine.ui.ExcessivePowerManagerActivity"),
                    OemTarget("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity"),
                ),
        )

    fun appDetails(context: Context) = launch(context, Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri(context)))

    fun appNotifications(context: Context) =
        launch(
            context,
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
            fallback = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri(context)),
        )

    /** The system dialog that exempts the app from battery optimization (the permission is declared in the manifest). */
    fun ignoreBatteryOptimizations(context: Context) =
        launch(
            context,
            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, packageUri(context)),
            fallback = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
        )

    /** Opens the OEM screen for a manual step: the first resolvable [OEM_TARGETS] entry, else the app details screen. */
    fun openOemScreen(
        context: Context,
        family: ManufacturerFamily,
        id: SetupStepId,
    ) {
        val targets = OEM_TARGETS[family to id].orEmpty()
        if (targets.none { launch(context, it.toIntent(context)) }) appDetails(context)
    }

    private fun packageUri(context: Context) = "package:${context.packageName}".toUri()

    /** True when [intent] (or else [fallback]) started an activity. */
    private fun launch(
        context: Context,
        intent: Intent,
        fallback: Intent? = null,
    ): Boolean {
        val attempt = { target: Intent -> runCatching { context.startActivity(target.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess }
        return attempt(intent) || (fallback != null && attempt(fallback))
    }
}
