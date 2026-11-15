package com.personaltrack.data.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SetupChecklistTest {
    private val none = DetectedSetupState(false, false, false, false)
    private val all = DetectedSetupState(true, true, true, true)

    private fun ids(checklist: SetupChecklist) = checklist.steps.map { it.id }

    @Test
    fun `manufacturer families are recognised case-insensitively`() {
        assertEquals(ManufacturerFamily.XIAOMI, ManufacturerFamily.from("Xiaomi"))
        assertEquals(ManufacturerFamily.XIAOMI, ManufacturerFamily.from("REDMI"))
        assertEquals(ManufacturerFamily.XIAOMI, ManufacturerFamily.from("poco"))
        assertEquals(ManufacturerFamily.SAMSUNG, ManufacturerFamily.from("samsung"))
        assertEquals(ManufacturerFamily.GENERIC, ManufacturerFamily.from("Google"))
        assertEquals(ManufacturerFamily.GENERIC, ManufacturerFamily.from(""))
    }

    @Test
    fun `generic device on sdk 35 has five steps and no Xiaomi ones`() {
        val checklist = SetupChecklist.build(none, "Google", 35, emptySet())

        assertEquals(
            listOf(
                SetupStepId.LOCATION,
                SetupStepId.BACKGROUND_LOCATION,
                SetupStepId.NOTIFICATIONS,
                SetupStepId.BATTERY,
                SetupStepId.LOCK_IN_RECENTS,
            ),
            ids(checklist),
        )
        assertEquals(0, checklist.doneCount)
        assertEquals(5, checklist.total)
    }

    @Test
    fun `Xiaomi family adds autostart and battery saver steps`() {
        for (brand in listOf("Xiaomi", "Redmi", "POCO")) {
            val checklist = SetupChecklist.build(none, brand, 34, emptySet())
            assertTrue(SetupStepId.XIAOMI_AUTOSTART in ids(checklist))
            assertTrue(SetupStepId.XIAOMI_BATTERY_SAVER in ids(checklist))
            assertEquals(ManufacturerFamily.XIAOMI, checklist.family)
        }
        assertFalse(SetupStepId.XIAOMI_AUTOSTART in ids(SetupChecklist.build(none, "samsung", 34, emptySet())))
    }

    @Test
    fun `notifications step only exists from sdk 33`() {
        assertFalse(SetupStepId.NOTIFICATIONS in ids(SetupChecklist.build(none, "Google", 32, emptySet())))
        assertTrue(SetupStepId.NOTIFICATIONS in ids(SetupChecklist.build(none, "Google", 33, emptySet())))
    }

    @Test
    fun `detected steps follow the system state and manual steps the ticks`() {
        val detected = DetectedSetupState(true, false, true, false)
        val checklist = SetupChecklist.build(detected, "Xiaomi", 35, setOf(SetupStepId.LOCK_IN_RECENTS))
        val done = checklist.steps.associate { it.id to it.done }

        assertEquals(true, done[SetupStepId.LOCATION])
        assertEquals(false, done[SetupStepId.BACKGROUND_LOCATION])
        assertEquals(true, done[SetupStepId.NOTIFICATIONS])
        assertEquals(false, done[SetupStepId.BATTERY])
        assertEquals(true, done[SetupStepId.LOCK_IN_RECENTS])
        assertEquals(false, done[SetupStepId.XIAOMI_AUTOSTART])
        assertEquals(3, checklist.doneCount)
        assertFalse(checklist.allDone)
    }

    @Test
    fun `a ticked manual step is ignored when it does not apply to the device`() {
        val checklist = SetupChecklist.build(all, "Google", 35, setOf(SetupStepId.LOCK_IN_RECENTS, SetupStepId.XIAOMI_AUTOSTART))

        assertTrue(checklist.allDone)
        assertEquals(5, checklist.doneCount)
    }

    @Test
    fun `all done requires every manual step of the family`() {
        val partial = SetupChecklist.build(all, "Xiaomi", 35, setOf(SetupStepId.LOCK_IN_RECENTS, SetupStepId.XIAOMI_AUTOSTART))
        val full = SetupChecklist.build(all, "Xiaomi", 35, SetupStepId.entries.toSet())

        assertFalse(partial.allDone)
        assertTrue(full.allDone)
        assertEquals(full.total, full.doneCount)
    }
}
