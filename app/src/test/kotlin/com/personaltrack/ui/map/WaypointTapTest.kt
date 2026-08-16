package com.personaltrack.ui.map

import org.junit.Assert.assertEquals
import org.junit.Test

class WaypointTapTest {
    @Test
    fun `hitBoxAround centers the box on the given point`() {
        val box = WaypointTap.hitBoxAround(x = 100f, y = 200f, tolerancePx = 24f)

        assertEquals(76f, box.left, 0f)
        assertEquals(176f, box.top, 0f)
        assertEquals(124f, box.right, 0f)
        assertEquals(224f, box.bottom, 0f)
    }

    @Test
    fun `hitBoxAround is symmetric around the center point`() {
        val x = 42f
        val y = 17f
        val tolerancePx = 24f

        val box = WaypointTap.hitBoxAround(x, y, tolerancePx)

        assertEquals(x - box.left, box.right - x, 0f)
        assertEquals(y - box.top, box.bottom - y, 0f)
    }

    @Test
    fun `zero tolerance collapses the box to the point`() {
        val box = WaypointTap.hitBoxAround(x = 10f, y = 20f, tolerancePx = 0f)

        assertEquals(10f, box.left, 0f)
        assertEquals(20f, box.top, 0f)
        assertEquals(10f, box.right, 0f)
        assertEquals(20f, box.bottom, 0f)
    }

    @Test
    fun `handles negative coordinates`() {
        val box = WaypointTap.hitBoxAround(x = -50f, y = -30f, tolerancePx = 10f)

        assertEquals(-60f, box.left, 0f)
        assertEquals(-40f, box.top, 0f)
        assertEquals(-40f, box.right, 0f)
        assertEquals(-20f, box.bottom, 0f)
    }

    @Test
    fun `featureIds sorts ascending, dedupes and drops nulls`() {
        val ids = WaypointTap.featureIds(listOf(5L, null, 2L, 5L, 1L, null, 3L))

        assertEquals(listOf(1L, 2L, 3L, 5L), ids)
    }

    @Test
    fun `featureIds on empty input returns empty list`() {
        val ids = WaypointTap.featureIds(emptyList())

        assertEquals(emptyList<Long>(), ids)
    }

    @Test
    fun `featureIds on all-null input returns empty list`() {
        val ids = WaypointTap.featureIds(listOf(null, null))

        assertEquals(emptyList<Long>(), ids)
    }
}
