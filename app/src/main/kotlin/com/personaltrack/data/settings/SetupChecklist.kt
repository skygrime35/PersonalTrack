package com.personaltrack.data.settings

/** One step of the Settings "Make recording reliable" card. [manual] steps cannot be detected: the user ticks them. */
enum class SetupStepId(val manual: Boolean) {
    LOCATION(manual = false),
    BACKGROUND_LOCATION(manual = false),
    NOTIFICATIONS(manual = false),
    BATTERY(manual = false),
    LOCK_IN_RECENTS(manual = true),

    /** The OEM "autostart" / "auto launch" / "app launch" list; wording and screen depend on the [ManufacturerFamily]. */
    AUTOSTART(manual = true),

    /** The OEM per-app background-power screen (Xiaomi "No restrictions", Samsung "Unrestricted", ...). */
    OEM_BATTERY(manual = true),
}

/**
 * Manufacturer families whose system cleaner, lock-in-recents gesture and autostart screens differ; picks the steps and the
 * wording of the manual tutorials. [STOCK_LIKE] (near-stock Android) has no aggressive cleaner, so it gets no manual step;
 * [GENERIC] is the unknown-brand fallback and keeps the lock tutorial only.
 */
enum class ManufacturerFamily(private val brands: Set<String>) {
    XIAOMI(setOf("xiaomi", "redmi", "poco")),
    SAMSUNG(setOf("samsung")),
    HUAWEI(setOf("huawei", "honor")),
    OPPO(setOf("oppo", "oneplus", "realme")),
    VIVO(setOf("vivo", "iqoo")),
    STOCK_LIKE(setOf("google", "motorola", "nokia", "hmd", "sony", "nothing", "fairphone", "asus")),
    GENERIC(emptySet()),
    ;

    companion object {
        /** Matches [manufacturer] first, then [brand] (a POCO or iQOO may report another manufacturer); case-insensitive. */
        fun from(
            manufacturer: String,
            brand: String = "",
        ): ManufacturerFamily {
            val keys = listOf(manufacturer, brand).map { it.trim().lowercase() }
            return keys.firstNotNullOfOrNull { key -> entries.firstOrNull { key in it.brands } } ?: GENERIC
        }
    }
}

/** What the app can read from the system on each resume. */
data class DetectedSetupState(
    val fineLocationGranted: Boolean,
    val backgroundLocationGranted: Boolean,
    val notificationsGranted: Boolean,
    val batteryOptimizationIgnored: Boolean,
)

data class SetupStep(val id: SetupStepId, val done: Boolean)

/**
 * Pure model of the Settings setup checklist: which steps apply to this device and which are done.
 * Detected steps follow [DetectedSetupState]; manual ones follow the ids the user ticked ([manualDone]).
 */
data class SetupChecklist(val family: ManufacturerFamily, val steps: List<SetupStep>) {
    val total: Int get() = steps.size
    val doneCount: Int get() = steps.count { it.done }

    /** True when every applicable step is done: the card then collapses to its one-line "All set" row. */
    val allDone: Boolean get() = steps.all { it.done }

    companion object {
        private const val NOTIFICATION_PERMISSION_SDK = 33

        fun build(
            detected: DetectedSetupState,
            manufacturer: String,
            brand: String,
            sdk: Int,
            manualDone: Set<SetupStepId>,
        ): SetupChecklist {
            val family = ManufacturerFamily.from(manufacturer, brand)
            val ids =
                buildList {
                    add(SetupStepId.LOCATION)
                    add(SetupStepId.BACKGROUND_LOCATION)
                    if (sdk >= NOTIFICATION_PERMISSION_SDK) add(SetupStepId.NOTIFICATIONS)
                    add(SetupStepId.BATTERY)
                    addAll(manualSteps(family))
                }
            return SetupChecklist(family, ids.map { SetupStep(it, isDone(it, detected, manualDone)) })
        }

        /** The manual steps that apply to [family], in display order; the single source of truth for what each brand needs. */
        fun manualSteps(family: ManufacturerFamily): List<SetupStepId> =
            when (family) {
                ManufacturerFamily.XIAOMI, ManufacturerFamily.OPPO, ManufacturerFamily.VIVO ->
                    listOf(SetupStepId.LOCK_IN_RECENTS, SetupStepId.AUTOSTART, SetupStepId.OEM_BATTERY)
                ManufacturerFamily.SAMSUNG -> listOf(SetupStepId.LOCK_IN_RECENTS, SetupStepId.OEM_BATTERY)
                ManufacturerFamily.HUAWEI -> listOf(SetupStepId.LOCK_IN_RECENTS, SetupStepId.AUTOSTART)
                ManufacturerFamily.GENERIC -> listOf(SetupStepId.LOCK_IN_RECENTS)
                ManufacturerFamily.STOCK_LIKE -> emptyList()
            }

        private fun isDone(
            id: SetupStepId,
            detected: DetectedSetupState,
            manualDone: Set<SetupStepId>,
        ): Boolean =
            when (id) {
                SetupStepId.LOCATION -> detected.fineLocationGranted
                SetupStepId.BACKGROUND_LOCATION -> detected.backgroundLocationGranted
                SetupStepId.NOTIFICATIONS -> detected.notificationsGranted
                SetupStepId.BATTERY -> detected.batteryOptimizationIgnored
                SetupStepId.LOCK_IN_RECENTS, SetupStepId.AUTOSTART, SetupStepId.OEM_BATTERY -> id in manualDone
            }
    }
}
