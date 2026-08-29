package com.personaltrack.ui.common

import android.os.Build
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Pins the window attributes [FullScreenDialogWindow] has to produce for [WaypointRelocateDialog]'s
 * bottom coordinate panel to survive the navigation bar — the one part of that fix that can be checked
 * without a device, since the rest is what the window manager then does with them.
 *
 * Runs on the three cached Robolectric images, which happen to be exactly the three branches: 29 (no
 * `fitInsetsTypes`, `ADJUST_RESIZE` still meaningful), 33 and 35 (`fitInsetsTypes`, no soft-input
 * override). The starting point of every case is what `DialogWrapper.updateParameters` leaves behind —
 * a `WRAP_CONTENT` window fitted inside the system bars.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29, 33, 35])
class FullScreenDialogWindowTest {
    private fun dialogDefaults(): WindowManager.LayoutParams =
        WindowManager.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.CENTER
            softInputMode =
                WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE or
                WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN
        }

    @Test
    fun `the window is sized by its frame instead of a wrap-content pixel count`() {
        val params = dialogDefaults()

        FullScreenDialogWindow.applyTo(params)

        assertEquals(ViewGroup.LayoutParams.MATCH_PARENT, params.width)
        assertEquals(ViewGroup.LayoutParams.MATCH_PARENT, params.height)
    }

    @Test
    fun `the window is anchored to the top so any residual shortfall shows up at the bottom only`() {
        val params = dialogDefaults()

        FullScreenDialogWindow.applyTo(params)

        assertEquals(Gravity.TOP, params.gravity and Gravity.VERTICAL_GRAVITY_MASK)
    }

    @Test
    fun `the window is laid out against the display, not against the decor`() {
        val params = dialogDefaults()

        FullScreenDialogWindow.applyTo(params)

        assertTrue(params.flags and WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN != 0)
    }

    @Test
    fun `existing window flags are preserved`() {
        val params = dialogDefaults().apply { flags = WindowManager.LayoutParams.FLAG_DIM_BEHIND }

        FullScreenDialogWindow.applyTo(params)

        assertTrue(params.flags and WindowManager.LayoutParams.FLAG_DIM_BEHIND != 0)
    }

    @Test
    fun `the frame stops being fitted inside the system bars, which is what makes their insets reach it`() {
        val params = dialogDefaults()
        // The platform default is systemBars(): the very setting that shrinks the dialog's frame to the
        // safe area and then reports zero bottom inset to it, so safeDrawingPadding() pads nothing.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) assertTrue(params.fitInsetsTypes != 0)

        FullScreenDialogWindow.applyTo(params)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) assertEquals(0, params.fitInsetsTypes)
    }

    @Test
    @Suppress("DEPRECATION") // SOFT_INPUT_ADJUST_RESIZE: deprecated at API 30, still the API 29 mechanism.
    fun `below API 31 the window resizes for the keyboard, keeping the requested soft-input state`() {
        val params = dialogDefaults()

        FullScreenDialogWindow.applyTo(params)

        val adjust = params.softInputMode and WindowManager.LayoutParams.SOFT_INPUT_MASK_ADJUST
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            assertEquals(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE, adjust)
        } else {
            // API 31+ ignores ADJUST_RESIZE once the decor no longer fits system windows; Compose's own
            // DialogWrapper leaves it alone there too, and the IME arrives as a real inset instead.
            assertEquals(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN, adjust)
        }
        assertEquals(
            WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE,
            params.softInputMode and WindowManager.LayoutParams.SOFT_INPUT_MASK_STATE,
        )
    }

    @Test
    fun `re-applying on every recomposition is idempotent`() {
        val once = dialogDefaults().also { FullScreenDialogWindow.applyTo(it) }
        val twice = dialogDefaults().also { FullScreenDialogWindow.applyTo(it) }

        FullScreenDialogWindow.applyTo(twice)

        assertEquals(once.width, twice.width)
        assertEquals(once.height, twice.height)
        assertEquals(once.gravity, twice.gravity)
        assertEquals(once.flags, twice.flags)
        assertEquals(once.softInputMode, twice.softInputMode)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) assertEquals(once.fitInsetsTypes, twice.fitInsetsTypes)
    }
}
