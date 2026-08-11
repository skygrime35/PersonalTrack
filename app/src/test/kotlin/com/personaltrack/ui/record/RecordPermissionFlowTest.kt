package com.personaltrack.ui.record

import com.personaltrack.recording.PermissionsState
import org.junit.Assert.assertEquals
import org.junit.Test

class RecordPermissionFlowTest {
    private fun permissions(
        fine: Boolean = true,
        background: Boolean = true,
        notifications: Boolean = true,
    ) = PermissionsState(
        fineLocationGranted = fine,
        backgroundLocationGranted = background,
        notificationsGranted = notifications,
    )

    @Test
    fun `requests fine location first when missing`() {
        val step = RecordPermissionFlow.nextStep(permissions(fine = false, background = false), backgroundRationaleShown = false)
        assertEquals(RecordPermissionFlow.Step.REQUEST_FINE, step)
    }

    @Test
    fun `requests fine location even if background already granted`() {
        val step = RecordPermissionFlow.nextStep(permissions(fine = false, background = true), backgroundRationaleShown = true)
        assertEquals(RecordPermissionFlow.Step.REQUEST_FINE, step)
    }

    @Test
    fun `explains background once fine is granted and background is missing`() {
        val step = RecordPermissionFlow.nextStep(permissions(fine = true, background = false), backgroundRationaleShown = false)
        assertEquals(RecordPermissionFlow.Step.EXPLAIN_BACKGROUND, step)
    }

    @Test
    fun `does not re-explain background once the rationale was already shown`() {
        val step = RecordPermissionFlow.nextStep(permissions(fine = true, background = false), backgroundRationaleShown = true)
        assertEquals(RecordPermissionFlow.Step.START, step)
    }

    @Test
    fun `starts directly when fine and background are both granted`() {
        val step = RecordPermissionFlow.nextStep(permissions(fine = true, background = true), backgroundRationaleShown = false)
        assertEquals(RecordPermissionFlow.Step.START, step)
    }
}
