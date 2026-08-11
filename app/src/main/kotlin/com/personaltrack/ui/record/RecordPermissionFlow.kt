package com.personaltrack.ui.record

import com.personaltrack.recording.PermissionsState

/**
 * Pure decision of the next step in the location-permission flow triggered by the first Start tap:
 * fine location is requested first, then (Android 10+) background location gets its own explanation
 * screen before the system dialog fires, per SPECS must-have 5/6 acceptance criteria.
 */
object RecordPermissionFlow {
    enum class Step { REQUEST_FINE, EXPLAIN_BACKGROUND, START }

    fun nextStep(
        permissions: PermissionsState,
        backgroundRationaleShown: Boolean,
    ): Step =
        when {
            !permissions.fineLocationGranted -> Step.REQUEST_FINE
            !permissions.backgroundLocationGranted && !backgroundRationaleShown -> Step.EXPLAIN_BACKGROUND
            else -> Step.START
        }
}
