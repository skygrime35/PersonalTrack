package com.personaltrack.ui.common

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.personaltrack.R

/**
 * Turns a Compose [Dialog]'s window into a real edge-to-edge, display-sized window. Isolated from the
 * composable that installs it ([FullScreenDialogWindowEffect]) so the attribute arithmetic can be
 * unit-tested per API level without a live window.
 *
 * ### Why this is needed at all (compose-ui 1.7.6, `AndroidDialog.android.kt`)
 *
 * `DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)` does *not*
 * produce a full-screen window; it produces a window that is merely *near* full screen, and one that
 * is told to keep out of the system bars. Both halves of the bug below were read off the shipped
 * bytecode, not inferred:
 *
 * - `DialogLayout.internalOnMeasure` measures the content with
 *   `AT_MOST(Configuration.screenWidthDp/screenHeightDp × density)` when `usePlatformDefaultWidth` is
 *   `false`, and `DialogLayout.internalOnLayout` then calls
 *   `window.setLayout(child.measuredWidth, child.measuredHeight)` **after every layout pass**.
 *   `screenHeightDp` excludes the system bars up to API 34, so the window is sized in absolute pixels
 *   to less than the display, re-imposed on every frame — an outside `setLayout(MATCH_PARENT, …)`
 *   cannot win, it is overwritten by the next layout. `DialogWrapper.updateParameters` never calls
 *   `setLayout` on that branch, so nothing else fixes it either.
 * - `decorFitsSystemWindows = false` only reaches `WindowCompat.setDecorFitsSystemWindows`, which
 *   sets `systemUiVisibility` flags plus `Window.setDecorFitsSystemWindows`. It never touches the
 *   window's frame. On API ≥ 31 `DialogWrapper` keeps the platform's *floating* dialog theme
 *   (`FloatingDialogWindowTheme`, the non-floating one, is only picked when `SDK_INT < 31`), whose
 *   default `fitInsetsTypes = systemBars()` makes the framework lay the window out *inside* the safe
 *   area and therefore report **zero** system-bar insets to it. That is why `safeDrawingPadding()`
 *   padded nothing at the bottom while the content still ran past the navigation bar.
 *
 * ### The fix
 *
 * Keep `usePlatformDefaultWidth = true` — which disables the measure/layout branch above entirely, so
 * `window.setLayout` is called exactly once, from `DialogWrapper`'s constructor, before this runs —
 * and own the window attributes here instead:
 *
 * - `MATCH_PARENT` in both axes: the window is sized by the frame, not by a stale pixel count.
 * - `fitInsetsTypes = 0` (API 30+): stop the framework shrinking the frame to the safe area, which is
 *   also what makes it dispatch the real system-bar insets to this window.
 * - `FLAG_LAYOUT_IN_SCREEN | FLAG_LAYOUT_INSET_DECOR`: the pre-API-30 equivalent (and what a
 *   non-floating window would get from `PhoneWindow.generateLayout` anyway).
 * - `Gravity.TOP`: if anything ever re-imposes a short explicit height, the shortfall shows up as a
 *   gap at the bottom instead of being split top *and* bottom by the default centring — a gap the
 *   fallback insets below then absorb, whereas clipping cannot be undone.
 * - The soft-input *adjust* mode, pinned on every API level, so the keyboard has exactly one effect
 *   on this window. The content is padded with `WindowInsets.safeDrawing`, which folds `Type.ime()`
 *   in, so the window manager must not move the window as well:
 *   - API 31+: `SOFT_INPUT_ADJUST_NOTHING`. `DialogWrapper.updateParameters` returns before touching
 *     `softInputMode` there (its `SDK_INT < 31` guard), and `FullScreenDialogWindow` used to leave it
 *     alone too, so the field stayed at the theme's `adjustUnspecified` and the window manager picked
 *     resize-or-pan on its own. The panel was then lifted twice — once by the window, once by the
 *     padding — leaving a keyboard-sized band of bare surface between the fields and the keyboard.
 *     `Type.ime()` is a real, framework-reported inset from API 30 on, so nothing is lost by telling
 *     the window manager to keep still.
 *   - Below API 31: `SOFT_INPUT_ADJUST_RESIZE`, which is *also* exactly what
 *     `DialogWrapper.updateParameters` sets on that path, so the two `SideEffect`s can never fight
 *     over the value. It is still needed there: `WindowInsetsCompat` has no real IME inset to report
 *     on API 29 and synthesises `Type.ime()` from the growth of `systemWindowInsets.bottom`, which
 *     only happens when the window is told to resize — and `FLAG_LAYOUT_IN_SCREEN |
 *     FLAG_LAYOUT_INSET_DECOR` turns that growth into an inset report rather than a shorter frame,
 *     so the single lift is still the padding's.
 */
internal object FullScreenDialogWindow {
    /** Rewrites [params] in place. Safe to re-apply: every write is idempotent. */
    @Suppress("DEPRECATION") // FLAG_LAYOUT_INSET_DECOR: the pre-API-30 path, still the only one there.
    // softInputMode is a packed flags field (STATE_* in the low nibble, ADJUST_* in the next), but its
    // @IntDef only lists whole constants, so lint cannot see that masking off one group is legitimate.
    @SuppressLint("WrongConstant")
    fun applyTo(params: WindowManager.LayoutParams) {
        params.width = ViewGroup.LayoutParams.MATCH_PARENT
        params.height = ViewGroup.LayoutParams.MATCH_PARENT
        params.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        params.flags =
            params.flags or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_INSET_DECOR
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            params.fitInsetsTypes = 0
        }
        // Keep the STATE_* bits, replace only the ADJUST_* ones.
        params.softInputMode =
            (params.softInputMode and WindowManager.LayoutParams.SOFT_INPUT_MASK_ADJUST.inv()) or
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
                WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
            } else {
                WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
            }
    }
}

/**
 * Applies [FullScreenDialogWindow] to the enclosing dialog's window, and matches the system-bar icon
 * tint to the surface now drawn underneath them (the dialog window has its own
 * `WindowInsetsController`; the `enableEdgeToEdge()` call in `MainActivity` only styles the activity's).
 *
 * Must be called from inside a [Dialog]'s content, where `LocalView.current.parent` is Compose's
 * `DialogLayout` — the [DialogWindowProvider]. A `SideEffect` re-asserts it after every recomposition,
 * so the attributes cannot be left behind by a later `DialogWrapper.updateParameters`.
 */
@Composable
internal fun FullScreenDialogWindowEffect() {
    val view = LocalView.current
    val window = (view.parent as? DialogWindowProvider)?.window
    val lightBars = MaterialTheme.colorScheme.surface.luminance() > 0.5f
    SideEffect {
        if (window != null) {
            val params = window.attributes
            FullScreenDialogWindow.applyTo(params)
            window.attributes = params
            WindowCompat.setDecorFitsSystemWindows(window, false)
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = lightBars
                isAppearanceLightNavigationBars = lightBars
            }
        }
    }
}

/**
 * The host activity's own system-bar + display-cutout insets, read straight off its decor view's root
 * insets — the one place in the process where they are unconditionally correct, whatever window the
 * caller happens to be composed in (this dialog is opened from inside a `ModalBottomSheet`, itself a
 * separate window).
 *
 * Used as a floor under the dialog window's own insets, not as a replacement: the padding actually
 * applied is `max` per side (see the `union` at the call site). If the window fix above works, the two
 * agree and this changes nothing; if some OEM window manager still reports nothing to the dialog, the
 * bottom panel is still lifted clear of the navigation bar instead of being cut by it.
 *
 * Not snapshot-observable — bar sizes cannot change while a modal dialog is up — so it is recomputed
 * only when the [android.content.res.Configuration] does (rotation, folding).
 */
@Composable
internal fun rememberHostWindowInsets(): WindowInsets {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    return remember(context, configuration) {
        val decorView = context.findActivity()?.window?.decorView
        val insets =
            decorView
                ?.let { ViewCompat.getRootWindowInsets(it) }
                ?.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
        WindowInsets(
            left = insets?.left ?: 0,
            top = insets?.top ?: 0,
            right = insets?.right ?: 0,
            bottom = insets?.bottom ?: 0,
        )
    }
}

/** Unwraps the [ContextWrapper] chain a dialog's themed context sits on to reach the hosting [Activity]. */
private fun Context.findActivity(): Activity? {
    var current: Context = this
    while (true) {
        if (current is Activity) return current
        current = (current as? ContextWrapper)?.baseContext ?: return null
    }
}
