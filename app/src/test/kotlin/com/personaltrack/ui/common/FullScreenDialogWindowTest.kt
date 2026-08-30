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
 * Runs on the three cached Robolectric images, which happen to be exactly the branches that matter: 29
 * (no `fitInsetsTypes`, `ADJUST_RESIZE` still the only way to see the keyboard), 33 and 35
 * (`fitInsetsTypes`, and `ADJUST_NOTHING` so the window manager leaves the lifting to the padding).
 * The starting point of every case is what `DialogWrapper.updateParameters` leaves behind — a
 * `WRAP_CONTENT` window fitted inside the system bars.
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
    fun `the keyboard moves the window only where that is the only way to see it, keeping the soft-input state`() {
        val params = dialogDefaults()

        FullScreenDialogWindow.applyTo(params)

        val adjust = params.softInputMode and WindowManager.LayoutParams.SOFT_INPUT_MASK_ADJUST
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            // API 29 has no real IME inset: WindowInsetsCompat synthesises Type.ime() from the growth
            // of the system-window insets, which needs the window to be told to resize. Compose's own
            // DialogWrapper sets exactly this below 31, so the two SideEffects agree.
            assertEquals(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE, adjust)
        } else {
            // From 31 up, DialogWrapper stops touching softInputMode and the IME is a real inset the
            // content is already padded by: anything but ADJUST_NOTHING lifts the panel a second time
            // — a keyboard-high band of surface between the fields and the keyboard.
            assertEquals(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING, adjust)
        }
        assertEquals(
            WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE,
            params.softInputMode and WindowManager.LayoutParams.SOFT_INPUT_MASK_STATE,
        )
    }

    @Test
    fun `whatever the theme left in the adjust field is replaced, never merged`() {
        // The bug this pins: the field was left untouched from API 31 up, so it kept the platform's
        // adjustUnspecified and the window manager picked resize-or-pan on its own.
        val params = dialogDefaults().apply { softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_UNSPECIFIED }

        FullScreenDialogWindow.applyTo(params)

        val adjust = params.softInputMode and WindowManager.LayoutParams.SOFT_INPUT_MASK_ADJUST
        assertTrue(adjust != WindowManager.LayoutParams.SOFT_INPUT_ADJUST_UNSPECIFIED)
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
