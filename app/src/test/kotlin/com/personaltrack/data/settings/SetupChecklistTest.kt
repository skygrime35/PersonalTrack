package com.personaltrack.data.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SetupChecklistTest {
    private val none = DetectedSetupState(false, false, false, false)
    private val all = DetectedSetupState(true, true, true, true)

    private fun ids(checklist: SetupChecklist) = checklist.steps.map { it.id }

    private fun manual(family: ManufacturerFamily) = SetupChecklist.manualSteps(family)

    @Test
    fun `manufacturer and brand map to families case-insensitively`() {
        val expected =
            mapOf(
                "Xiaomi" to ManufacturerFamily.XIAOMI, "REDMI" to ManufacturerFamily.XIAOMI, "poco" to ManufacturerFamily.XIAOMI,
                "samsung" to ManufacturerFamily.SAMSUNG,
                "HUAWEI" to ManufacturerFamily.HUAWEI, "HONOR" to ManufacturerFamily.HUAWEI,
                "OnePlus" to ManufacturerFamily.OPPO, "OPPO" to ManufacturerFamily.OPPO, "realme" to ManufacturerFamily.OPPO,
                "vivo" to ManufacturerFamily.VIVO, "iQOO" to ManufacturerFamily.VIVO,
                "Google" to ManufacturerFamily.STOCK_LIKE, "motorola" to ManufacturerFamily.STOCK_LIKE,
                "Nothing" to ManufacturerFamily.STOCK_LIKE, "Fairphone" to ManufacturerFamily.STOCK_LIKE,
                "ASUS" to ManufacturerFamily.STOCK_LIKE, "Sony" to ManufacturerFamily.STOCK_LIKE,
                "HMD Global" to ManufacturerFamily.GENERIC, "Acme" to ManufacturerFamily.GENERIC, "" to ManufacturerFamily.GENERIC,
            )
        expected.forEach { (name, family) -> assertEquals(name, family, ManufacturerFamily.from(name)) }
    }

    @Test
    fun `brand is used when the manufacturer is unknown`() {
        assertEquals(ManufacturerFamily.XIAOMI, ManufacturerFamily.from("Unknown", " POCO "))
        assertEquals(ManufacturerFamily.VIVO, ManufacturerFamily.from("", "iQOO"))
        assertEquals(ManufacturerFamily.SAMSUNG, ManufacturerFamily.from("samsung", "google"))
        assertEquals(ManufacturerFamily.GENERIC, ManufacturerFamily.from("Acme", "Beta"))
    }

    @Test
    fun `manual steps per family`() {
        val lock = SetupStepId.LOCK_IN_RECENTS
        val autostart = SetupStepId.AUTOSTART
        val battery = SetupStepId.OEM_BATTERY
        assertEquals(listOf(lock, autostart, battery), manual(ManufacturerFamily.XIAOMI))
        assertEquals(listOf(lock, battery), manual(ManufacturerFamily.SAMSUNG))
        assertEquals(listOf(lock, autostart), manual(ManufacturerFamily.HUAWEI))
        assertEquals(listOf(lock, autostart, battery), manual(ManufacturerFamily.OPPO))
        assertEquals(listOf(lock, autostart, battery), manual(ManufacturerFamily.VIVO))
        assertEquals(listOf(lock), manual(ManufacturerFamily.GENERIC))
        assertEquals(emptyList<SetupStepId>(), manual(ManufacturerFamily.STOCK_LIKE))
    }

    @Test
    fun `stock-like device on sdk 35 has only the four detected steps`() {
        val checklist = SetupChecklist.build(none, "Google", "google", 35, emptySet())

        assertEquals(
            listOf(SetupStepId.LOCATION, SetupStepId.BACKGROUND_LOCATION, SetupStepId.NOTIFICATIONS, SetupStepId.BATTERY),
            ids(checklist),
        )
        assertTrue(checklist.steps.none { it.id.manual })
    }

    @Test
    fun `unknown manufacturer keeps the lock step only`() {
        val checklist = SetupChecklist.build(none, "Acme", "acme", 35, emptySet())

        assertEquals(SetupStepId.LOCK_IN_RECENTS, ids(checklist).last())
        assertEquals(5, checklist.total)
    }

    @Test
    fun `build appends the family manual steps after the detected ones`() {
        for (family in ManufacturerFamily.entries) {
            val checklist = SetupChecklist.build(none, family.name, "", 35, emptySet())

            assertEquals(family.name, manual(ManufacturerFamily.from(family.name)), ids(checklist).filter { it.manual })
            assertEquals(4 + manual(ManufacturerFamily.from(family.name)).size, checklist.total)
        }
    }

    @Test
    fun `notifications step only exists from sdk 33`() {
        assertFalse(SetupStepId.NOTIFICATIONS in ids(SetupChecklist.build(none, "Google", "google", 32, emptySet())))
        assertTrue(SetupStepId.NOTIFICATIONS in ids(SetupChecklist.build(none, "Google", "google", 33, emptySet())))
    }

    @Test
    fun `detected steps follow the system state and manual steps the ticks`() {
        val detected = DetectedSetupState(true, false, true, false)
        val checklist = SetupChecklist.build(detected, "Xiaomi", "xiaomi", 35, setOf(SetupStepId.LOCK_IN_RECENTS))
        val done = checklist.steps.associate { it.id to it.done }

        assertEquals(true, done[SetupStepId.LOCATION])
        assertEquals(false, done[SetupStepId.BACKGROUND_LOCATION])
        assertEquals(true, done[SetupStepId.NOTIFICATIONS])
        assertEquals(false, done[SetupStepId.BATTERY])
        assertEquals(true, done[SetupStepId.LOCK_IN_RECENTS])
        assertEquals(false, done[SetupStepId.AUTOSTART])
        assertEquals(3, checklist.doneCount)
        assertFalse(checklist.allDone)
    }

    @Test
    fun `a ticked manual step is ignored when it does not apply to the device`() {
        val checklist = SetupChecklist.build(all, "Google", "google", 35, setOf(SetupStepId.LOCK_IN_RECENTS, SetupStepId.AUTOSTART))

        assertTrue(checklist.allDone)
        assertEquals(4, checklist.doneCount)
    }

    @Test
    fun `all done requires every manual step of the family`() {
        val partial = SetupChecklist.build(all, "Xiaomi", "xiaomi", 35, setOf(SetupStepId.LOCK_IN_RECENTS, SetupStepId.AUTOSTART))
        val full = SetupChecklist.build(all, "Xiaomi", "xiaomi", 35, SetupStepId.entries.toSet())

        assertFalse(partial.allDone)
        assertTrue(full.allDone)
        assertEquals(full.total, full.doneCount)
    }
}
