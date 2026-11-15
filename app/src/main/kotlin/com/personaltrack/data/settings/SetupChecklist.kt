package com.personaltrack.data.settings

/** One step of the Settings "Make recording reliable" card. [manual] steps cannot be detected: the user ticks them. */
enum class SetupStepId(val manual: Boolean) {
    LOCATION(manual = false),
    BACKGROUND_LOCATION(manual = false),
    NOTIFICATIONS(manual = false),
    BATTERY(manual = false),
    LOCK_IN_RECENTS(manual = true),
    XIAOMI_AUTOSTART(manual = true),
    XIAOMI_BATTERY_SAVER(manual = true),
}

/** Manufacturer families whose system cleaner or lock-in-recents gesture differs; picks the wording of the manual tutorials. */
enum class ManufacturerFamily {
    XIAOMI,
    SAMSUNG,
    GENERIC,
    ;

    companion object {
        private val XIAOMI_BRANDS = setOf("xiaomi", "redmi", "poco")

        fun from(manufacturer: String): ManufacturerFamily =
            when (manufacturer.trim().lowercase()) {
                in XIAOMI_BRANDS -> XIAOMI
                "samsung" -> SAMSUNG
                else -> GENERIC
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
            sdk: Int,
            manualDone: Set<SetupStepId>,
        ): SetupChecklist {
            val family = ManufacturerFamily.from(manufacturer)
            val ids =
                buildList {
                    add(SetupStepId.LOCATION)
                    add(SetupStepId.BACKGROUND_LOCATION)
                    if (sdk >= NOTIFICATION_PERMISSION_SDK) add(SetupStepId.NOTIFICATIONS)
                    add(SetupStepId.BATTERY)
                    add(SetupStepId.LOCK_IN_RECENTS)
                    if (family == ManufacturerFamily.XIAOMI) {
                        add(SetupStepId.XIAOMI_AUTOSTART)
                        add(SetupStepId.XIAOMI_BATTERY_SAVER)
                    }
                }
            return SetupChecklist(family, ids.map { SetupStep(it, isDone(it, detected, manualDone)) })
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
                SetupStepId.LOCK_IN_RECENTS, SetupStepId.XIAOMI_AUTOSTART, SetupStepId.XIAOMI_BATTERY_SAVER -> id in manualDone
            }
    }
}
