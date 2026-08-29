package com.personaltrack.ui.common

import android.graphics.PointF
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Screen-space math behind [WaypointRelocateDialog]'s pin drag. Robolectric only for
 * [android.graphics.PointF] (a plain value holder that the stubbed android.jar of a bare JVM test
 * would throw on) — the functions under test touch nothing else Android.
 */
@RunWith(RobolectricTestRunner::class)
class RelocateMathTest {
    @Test
    fun `the pin follows the configured fraction of the finger's travel`() {
        val moved =
            RelocateMath.dragged(
                startPin = PointF(100f, 200f),
                startFinger = PointF(100f, 200f),
                finger = PointF(200f, 300f),
                gain = RELOCATE_DRAG_GAIN,
            )

        assertEquals(140f, moved.x, 0.001f)
        assertEquals(240f, moved.y, 0.001f)
    }

    @Test
    fun `a finger that hasn't moved leaves the pin exactly where it was`() {
        val moved =
            RelocateMath.dragged(
                startPin = PointF(42f, 17f),
                startFinger = PointF(300f, 300f),
                finger = PointF(300f, 300f),
                gain = RELOCATE_DRAG_GAIN,
            )

        assertEquals(42f, moved.x, 0.001f)
        assertEquals(17f, moved.y, 0.001f)
    }

    @Test
    fun `travel is measured from the gesture start, so successive moves don't accumulate the gain`() {
        val startPin = PointF(0f, 0f)
        val startFinger = PointF(0f, 0f)

        val half = RelocateMath.dragged(startPin, startFinger, PointF(100f, 0f), RELOCATE_DRAG_GAIN)
        val full = RelocateMath.dragged(startPin, startFinger, PointF(200f, 0f), RELOCATE_DRAG_GAIN)

        assertEquals(40f, half.x, 0.001f)
        assertEquals(80f, full.x, 0.001f)
    }

    @Test
    fun `a finger that grabbed the pin off-center keeps that offset`() {
        val moved =
            RelocateMath.dragged(
                startPin = PointF(100f, 100f),
                startFinger = PointF(120f, 130f),
                finger = PointF(220f, 130f),
                gain = 1f,
            )

        assertEquals(200f, moved.x, 0.001f)
        assertEquals(100f, moved.y, 0.001f)
    }

    @Test
    fun `a touch inside the radius grabs the pin`() {
        assertTrue(RelocateMath.isOnPin(PointF(100f, 100f), PointF(100f, 100f), radiusPx = 32f))
        assertTrue(RelocateMath.isOnPin(PointF(100f, 100f), PointF(120f, 110f), radiusPx = 32f))
    }

    @Test
    fun `the radius is a circle, not a square — a diagonal touch beyond it pans the map`() {
        // (23, 23) is inside a 32-px square but 32.5 px away from the centre.
        assertFalse(RelocateMath.isOnPin(PointF(0f, 0f), PointF(23f, 23f), radiusPx = 32f))
        assertTrue(RelocateMath.isOnPin(PointF(0f, 0f), PointF(22f, 22f), radiusPx = 32f))
    }

    @Test
    fun `a touch exactly on the radius still grabs the pin`() {
        assertTrue(RelocateMath.isOnPin(PointF(50f, 50f), PointF(82f, 50f), radiusPx = 32f))
        assertFalse(RelocateMath.isOnPin(PointF(50f, 50f), PointF(82.5f, 50f), radiusPx = 32f))
    }
}
