package com.personaltrack.ui.common

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.PointF
import android.os.Build
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewGroup
import android.view.WindowManager
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.personaltrack.R
import com.personaltrack.data.settings.MapMode
import com.personaltrack.map.TrackMap
import com.personaltrack.ui.map.WaypointPinBitmaps
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Fraction of the finger's travel the dragged pin follows. Below 1 the pin lags the finger, which is
 * the point: it turns a fat-finger gesture into a fine placement tool (and keeps the pin visible
 * beside the finger instead of under it).
 */
const val RELOCATE_DRAG_GAIN = 0.4f

/** How close to the pin a touch must start to grab it rather than pan the map. */
private val PIN_GRAB_RADIUS = 32.dp

/** Halo behind the pin: makes the (10 dp) pin bitmap readable as a drag handle and meets the 48 dp touch target. */
private val PIN_HANDLE_SIZE = 48.dp

private val PIN_ICON_SIZE = 28.dp

/** Street-level zoom: close enough that one screen pixel is a fraction of a metre, so the 0.4 gain is meaningful. */
private const val RELOCATE_ZOOM = 17.0

/**
 * The two screen-space decisions behind the drag, kept pure so they can be unit-tested without a
 * [MotionEvent] or a live map (everything else in the gesture is MapLibre projection work).
 */
object RelocateMath {
    /**
     * New screen position of the pin for a finger that started at [startFinger] with the pin at
     * [startPin] and is now at [finger]: the pin follows [gain] × the finger's travel, computed from
     * the gesture's start (never accumulated frame by frame — the pin's own movement would otherwise
     * feed back into the next delta).
     */
    fun dragged(
        startPin: PointF,
        startFinger: PointF,
        finger: PointF,
        gain: Float,
    ): PointF =
        PointF(
            startPin.x + (finger.x - startFinger.x) * gain,
            startPin.y + (finger.y - startFinger.y) * gain,
        )

    /** True when [touch] falls within [radiusPx] of [pinScreen] — the test that decides drag-the-pin vs pan-the-map. */
    fun isOnPin(
        pinScreen: PointF,
        touch: PointF,
        radiusPx: Float,
    ): Boolean {
        val dx = touch.x - pinScreen.x
        val dy = touch.y - pinScreen.y
        return dx * dx + dy * dy <= radiusPx * radiusPx
    }
}

/** Bounds a valid latitude/longitude pair, checked against [CoordinateInput.parse]'s result for each axis. */
private const val LATITUDE_MAX = 90.0
private const val LONGITUDE_MAX = 180.0

/** Decimal places shown/edited in the relocate dialog's latitude/longitude text fields. */
private const val COORDINATE_DECIMALS = 6

/**
 * Pure parsing behind the relocate dialog's latitude/longitude text fields, kept separate from any
 * [android.widget.EditText]/Compose state so it's unit-testable on its own.
 */
object CoordinateInput {
    /** Parses [text] as a decimal number, accepting both `,` and `.` as the decimal separator; `null` if it isn't one. */
    fun parse(text: String): Double? = text.trim().replace(',', '.').toDoubleOrNull()

    /** Formats [value] with [COORDINATE_DECIMALS] decimals, always with a `.` separator regardless of locale. */
    fun format(value: Double): String = String.format(Locale.US, "%.${COORDINATE_DECIMALS}f", value)
}

/** A lat/lon pair for [PositionHistory], kept free of any MapLibre type so the undo/redo logic is plain-JVM testable. */
data class GeoPoint(val lat: Double, val lon: Double)

/**
 * Linear undo/redo history of pin placements behind [WaypointRelocateDialog]. [initial] is the
 * starting entry (a fresh history can never be undone past it); each tap, drag end (one entry per
 * drag, not per move), or applied coordinate edit calls [push]. [push] after one or more [undo]s
 * discards the abandoned redo branch, the usual linear-history rule — [undo]/[redo] themselves never
 * call [push], they only walk the existing entries.
 */
class PositionHistory(initial: GeoPoint) {
    private val entries = mutableListOf(initial)
    private var cursor = 0

    val current: GeoPoint get() = entries[cursor]
    val canUndo: Boolean get() = cursor > 0
    val canRedo: Boolean get() = cursor < entries.lastIndex

    /** Records [point] as the new current position, discarding any redo entries beyond the cursor. */
    fun push(point: GeoPoint) {
        while (entries.lastIndex > cursor) entries.removeAt(entries.lastIndex)
        entries.add(point)
        cursor = entries.lastIndex
    }

    /** Moves one step back and returns the position there, or `null` when [canUndo] is false. */
    fun undo(): GeoPoint? {
        if (!canUndo) return null
        cursor--
        return entries[cursor]
    }

    /** Moves one step forward and returns the position there, or `null` when [canRedo] is false. */
    fun redo(): GeoPoint? {
        if (!canRedo) return null
        cursor++
        return entries[cursor]
    }
}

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
 * - `SOFT_INPUT_ADJUST_RESIZE` below API 31, mirroring what `DialogWrapper.updateParameters` does on
 *   that path: on API 29 `WindowInsetsCompat` synthesises `Type.ime()` from the growth of
 *   `systemWindowInsets.bottom`, which only happens if the window resizes for the keyboard.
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
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            // Keep the STATE_* bits, replace only the ADJUST_* ones.
            params.softInputMode =
                (params.softInputMode and WindowManager.LayoutParams.SOFT_INPUT_MASK_ADJUST.inv()) or
                WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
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
private fun FullScreenDialogWindowEffect() {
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
private fun rememberHostWindowInsets(): WindowInsets {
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

/**
 * Full-screen "move the pin" map. Opens on ([initialLat], [initialLon]) at [RELOCATE_ZOOM] with the
 * waypoint's own pin ([pinStyle], `null` for an unstyled default) drawn as a Compose overlay at the
 * projected screen position of the current location — MapLibre never learns about this pin, which is
 * what lets it be dragged without a symbol source.
 *
 * Two placement gestures:
 * - tap anywhere on the map ([MapLibreMap.OnMapClickListener]) → the pin jumps there;
 * - drag from the pin itself → fine placement at [RELOCATE_DRAG_GAIN] × the finger's travel.
 *
 * The drag is intercepted on the [MapView] itself ([android.view.View.setOnTouchListener]): a touch that
 * starts within [PIN_GRAB_RADIUS] of the pin is swallowed for the whole gesture (the map never pans),
 * every other touch is passed straight through to MapLibre's own gesture handling. [TrackMap] hands out
 * its [MapView] via `onMapViewReady`, fired once when the view is created.
 *
 * This dialog also asks [TrackMap] for `textureMode = true`: a plain `SurfaceView` (MapLibre's default)
 * renders as a black rectangle inside an Android [Dialog] window, whose own window doesn't compose with
 * a `SurfaceView`'s separate hardware layer the way a normal activity window does.
 *
 * Known limits of that interception: a pinch/rotate whose *first* finger lands on the pin is
 * swallowed as a drag (MapLibre never sees the gesture), and the pin is invisible to TalkBack like
 * every other MapLibre-side map content (see AGENTS.md) — Cancel/Confirm stay reachable.
 */
@Composable
fun WaypointRelocateDialog(
    initialLat: Double,
    initialLon: Double,
    pinStyle: PinStyle?,
    mapMode: MapMode = MapMode.STANDARD,
    onConfirm: (lat: Double, lon: Double) -> Unit,
    onDismiss: () -> Unit,
) {
    Dialog(
        onDismissRequest = onDismiss,
        // usePlatformDefaultWidth is deliberately left TRUE even though this dialog is full screen: it
        // is the flag that disables DialogLayout's screenWidthDp/screenHeightDp measure clamp and its
        // per-layout window.setLayout() — the pair that made the bottom panel unreachable. The window
        // is sized to MATCH_PARENT by FullScreenDialogWindowEffect instead. decorFitsSystemWindows =
        // false stays: it is what switches softInputMode to ADJUST_RESIZE below API 31 and picks the
        // non-floating dialog theme there. Full reasoning in FullScreenDialogWindow's KDoc.
        properties = DialogProperties(usePlatformDefaultWidth = true, decorFitsSystemWindows = false),
    ) {
        RelocateContent(
            initialLat = initialLat,
            initialLon = initialLon,
            pinStyle = pinStyle ?: PinStyle(),
            mapMode = mapMode,
            onConfirm = onConfirm,
            onDismiss = onDismiss,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@SuppressLint("ClickableViewAccessibility")
@Composable
private fun RelocateContent(
    initialLat: Double,
    initialLon: Double,
    pinStyle: PinStyle,
    mapMode: MapMode,
    onConfirm: (lat: Double, lon: Double) -> Unit,
    onDismiss: () -> Unit,
) {
    FullScreenDialogWindowEffect()
    val hostInsets = rememberHostWindowInsets()
    val context = LocalContext.current
    val density = LocalDensity.current
    val pinBitmap =
        remember(pinStyle) {
            WaypointPinBitmaps.render(context, pinStyle.colorHex, pinStyle.shape, pinStyle.emoji).asImageBitmap()
        }
    val grabRadiusPx = with(density) { PIN_GRAB_RADIUS.toPx() }
    val handleSizePx = with(density) { PIN_HANDLE_SIZE.roundToPx() }

    var pinLat by rememberSaveable { mutableStateOf(initialLat) }
    var pinLon by rememberSaveable { mutableStateOf(initialLon) }
    // Deliberately not saveable: a configuration change builds a brand-new MapView sitting at the
    // default camera, which must be re-centered on the (saved) pin rather than left at null island.
    var cameraPlaced by remember { mutableStateOf(false) }
    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    var mapView by remember { mutableStateOf<MapView?>(null) }
    var pinScreen by remember { mutableStateOf<PointF?>(null) }
    var localMapMode by rememberSaveable { mutableStateOf(mapMode) }

    // The lat/lon text fields mirror pinLat/pinLon, except while the user is actively typing —
    // resynced from the pin only once editing ends (focus loss), so a drag/tap on the map never
    // clobbers a keystroke in flight.
    var latText by rememberSaveable { mutableStateOf(CoordinateInput.format(pinLat)) }
    var lonText by rememberSaveable { mutableStateOf(CoordinateInput.format(pinLon)) }
    var editingCoords by remember { mutableStateOf(false) }
    var coordError by rememberSaveable { mutableStateOf(false) }

    // Captured via rememberUpdatedState so the map-touch listeners below (registered once per MapView
    // in a DisposableEffect, not on every recomposition) always call the current controller/manager
    // rather than one closed over at listener-creation time.
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val currentFocusManager = rememberUpdatedState(focusManager)
    val currentKeyboardController = rememberUpdatedState(keyboardController)

    // Not saveable, like map/mapView/cameraPlaced above: a configuration change rebuilds this dialog
    // from the (saved) pin position, and restarting the undo/redo trail there is an acceptable loss —
    // the alternative is a custom Saver for a mutable, unbounded list.
    val positionHistory = remember { PositionHistory(GeoPoint(initialLat, initialLon)) }
    var canUndo by remember { mutableStateOf(positionHistory.canUndo) }
    var canRedo by remember { mutableStateOf(positionHistory.canRedo) }

    fun refreshUndoRedoState() {
        canUndo = positionHistory.canUndo
        canRedo = positionHistory.canRedo
    }

    /** Moves the pin (state + overlay + camera) to [point] without touching the undo/redo history. */
    fun movePinTo(point: GeoPoint) {
        pinLat = point.lat
        pinLon = point.lon
        pinScreen = map?.projection?.toScreenLocation(LatLng(point.lat, point.lon))
        map?.animateCamera(CameraUpdateFactory.newLatLngZoom(LatLng(point.lat, point.lon), RELOCATE_ZOOM))
    }

    /** Records a new placement — the one call site every placement gesture funnels through. */
    fun pushPosition(
        lat: Double,
        lon: Double,
    ) {
        positionHistory.push(GeoPoint(lat, lon))
        refreshUndoRedoState()
    }

    fun undoPosition() {
        positionHistory.undo()?.let { movePinTo(it) }
        refreshUndoRedoState()
    }

    fun redoPosition() {
        positionHistory.redo()?.let { movePinTo(it) }
        refreshUndoRedoState()
    }

    LaunchedEffect(pinLat, pinLon, editingCoords) {
        if (!editingCoords) {
            latText = CoordinateInput.format(pinLat)
            lonText = CoordinateInput.format(pinLon)
        }
    }

    /** Parses and applies the in-flight lat/lon text, returning whether it was valid (an invalid attempt sets [coordError] and leaves the pin untouched). */
    fun applyTypedCoordinates(): Boolean {
        val lat = CoordinateInput.parse(latText)
        val lon = CoordinateInput.parse(lonText)
        if (lat == null || lon == null || lat < -LATITUDE_MAX || lat > LATITUDE_MAX || lon < -LONGITUDE_MAX || lon > LONGITUDE_MAX) {
            coordError = true
            return false
        }
        coordError = false
        editingCoords = false
        pinLat = lat
        pinLon = lon
        pinScreen = map?.projection?.toScreenLocation(LatLng(lat, lon))
        map?.animateCamera(CameraUpdateFactory.newLatLngZoom(LatLng(lat, lon), RELOCATE_ZOOM))
        pushPosition(lat, lon)
        return true
    }

    /**
     * Behind the Apply button, the "Done" IME action, a map tap while typing and a touch on the pin
     * while typing: applies the in-flight edit if it parses (an invalid one just sets [coordError],
     * leaving the pin untouched), then unconditionally dismisses the keyboard and ends the editing
     * session either way — matching how a plain map tap already abandoned an in-flight edit before
     * this dialog grew an explicit Apply action.
     */
    fun applyAndCloseKeyboard() {
        applyTypedCoordinates()
        editingCoords = false
        currentFocusManager.value.clearFocus()
        currentKeyboardController.value?.hide()
    }

    /** TopAppBar "Valider": applies an in-flight edit first so typing then tapping Confirm never loses it; an invalid edit blocks the confirm. */
    fun confirm() {
        if (editingCoords) {
            if (applyTypedCoordinates()) onConfirm(pinLat, pinLon)
        } else {
            onConfirm(pinLat, pinLon)
        }
    }

    // Listeners registered once per map instance must read the *current* pin, not the one that existed
    // when they were built.
    val currentPin = rememberUpdatedState(LatLng(pinLat, pinLon))

    // Keeps the overlay glued to its geographic position when the pin moves (and on the first layout).
    LaunchedEffect(map, pinLat, pinLon) {
        pinScreen = map?.projection?.toScreenLocation(LatLng(pinLat, pinLon))
    }

    DisposableEffect(map) {
        val currentMap = map
        if (currentMap == null) {
            onDispose { }
        } else {
            // Camera moves (pan/zoom/rotate) leave the pin's coordinates alone and only change where
            // they land on screen.
            val cameraListener =
                MapLibreMap.OnCameraMoveListener {
                    pinScreen = currentMap.projection.toScreenLocation(currentPin.value)
                }
            val clickListener =
                MapLibreMap.OnMapClickListener { latLng ->
                    if (editingCoords) {
                        // Typing in progress: the tap doesn't place the pin — it applies the in-flight
                        // edit (or flags it invalid) and dismisses the keyboard. The next, non-editing
                        // tap is the one that moves the pin.
                        applyAndCloseKeyboard()
                    } else {
                        pinLat = latLng.latitude
                        pinLon = latLng.longitude
                        pinScreen = currentMap.projection.toScreenLocation(latLng)
                        pushPosition(latLng.latitude, latLng.longitude)
                    }
                    true
                }
            currentMap.addOnCameraMoveListener(cameraListener)
            currentMap.addOnMapClickListener(clickListener)
            onDispose {
                currentMap.removeOnCameraMoveListener(cameraListener)
                currentMap.removeOnMapClickListener(clickListener)
            }
        }
    }

    DisposableEffect(map, mapView) {
        val currentMap = map
        val view = mapView
        if (currentMap == null || view == null) {
            onDispose { }
        } else {
            var dragging = false
            var startPin = PointF()
            var startFinger = PointF()
            view.setOnTouchListener { _, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        val projected = currentMap.projection.toScreenLocation(currentPin.value)
                        val touch = PointF(event.x, event.y)
                        val onPin = RelocateMath.isOnPin(projected, touch, grabRadiusPx)
                        when {
                            onPin && editingCoords -> {
                                // Same rule as a map tap while typing: apply/flag the in-flight edit
                                // and dismiss the keyboard, but don't start a drag — consume the touch
                                // so MapLibre never turns it into a click or a pan either.
                                applyAndCloseKeyboard()
                                dragging = false
                                true
                            }
                            onPin -> {
                                dragging = true
                                startPin = projected
                                startFinger = touch
                                currentFocusManager.value.clearFocus()
                                currentKeyboardController.value?.hide()
                                true
                            }
                            else -> {
                                dragging = false
                                false
                            }
                        }
                    }
                    MotionEvent.ACTION_MOVE -> {
                        if (dragging) {
                            val moved = RelocateMath.dragged(startPin, startFinger, PointF(event.x, event.y), RELOCATE_DRAG_GAIN)
                            val latLng = currentMap.projection.fromScreenLocation(moved)
                            pinLat = latLng.latitude
                            pinLon = latLng.longitude
                            pinScreen = moved
                        }
                        dragging
                    }
                    MotionEvent.ACTION_UP -> {
                        val handled = dragging
                        // One history entry for the whole drag, recorded here at its end — not on
                        // every ACTION_MOVE, which only updates the live pin/overlay position.
                        if (dragging) pushPosition(pinLat, pinLon)
                        dragging = false
                        handled
                    }
                    MotionEvent.ACTION_CANCEL -> {
                        val handled = dragging
                        dragging = false
                        handled
                    }
                    // Extra fingers landing mid-drag stay swallowed: a gesture that started on the pin
                    // belongs to the pin until it ends.
                    else -> dragging
                }
            }
            onDispose { view.setOnTouchListener(null) }
        }
    }

    Surface(Modifier.fillMaxSize()) {
        // max(what this dialog's window reports, what the activity's window knows) — see
        // rememberHostWindowInsets. safeDrawing already folds the IME in (systemBars ∪ ime ∪
        // displayCutout), which is what lifts the coordinate panel over the keyboard: no separate
        // imePadding(), which would double-count the same inset.
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.union(hostInsets))) {
            TopAppBar(
                title = {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        IconButton(onClick = { undoPosition() }, enabled = canUndo) {
                            Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = stringResource(R.string.waypoint_relocate_undo))
                        }
                        IconButton(onClick = { redoPosition() }, enabled = canRedo) {
                            Icon(Icons.AutoMirrored.Filled.Redo, contentDescription = stringResource(R.string.waypoint_relocate_redo))
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.waypoint_relocate_cancel))
                    }
                },
                actions = {
                    IconButton(onClick = { confirm() }) {
                        Icon(Icons.Filled.Check, contentDescription = stringResource(R.string.waypoint_relocate_confirm))
                    }
                },
            )
            Box(Modifier.fillMaxWidth().weight(1f)) {
                TrackMap(
                    modifier = Modifier.fillMaxSize(),
                    mapMode = localMapMode,
                    textureMode = true,
                    onStyleLoading = { pinScreen = null },
                    onMapReady = { readyMap, _ ->
                        if (!cameraPlaced) {
                            readyMap.moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng(pinLat, pinLon), RELOCATE_ZOOM))
                            cameraPlaced = true
                        }
                        pinScreen = readyMap.projection.toScreenLocation(LatLng(pinLat, pinLon))
                        map = readyMap
                    },
                    onMapViewReady = { view -> mapView = view },
                )
                pinScreen?.let { screen ->
                    Box(
                        modifier =
                            Modifier
                                .offset { IntOffset(screen.x.roundToInt() - handleSizePx / 2, screen.y.roundToInt() - handleSizePx / 2) }
                                .size(PIN_HANDLE_SIZE)
                                .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.6f), CircleShape)
                                .border(1.dp, MaterialTheme.colorScheme.outline, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Image(
                            bitmap = pinBitmap,
                            contentDescription = stringResource(R.string.waypoint_relocate_pin_desc),
                            modifier = Modifier.size(PIN_ICON_SIZE),
                        )
                    }
                }
                // Both buttons share one width — the widest label's — via IntrinsicSize.Max on the
                // Column plus fillMaxWidth() on each button, so the map-mode label (which varies in
                // width per mode and per locale) never leaves the pair visually unaligned.
                Column(
                    modifier = Modifier.align(Alignment.BottomEnd).padding(12.dp).width(IntrinsicSize.Max),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilledTonalButton(
                        onClick = { localMapMode = nextMapMode(localMapMode) },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Filled.Map, contentDescription = null, modifier = Modifier.size(18.dp))
                        Text(stringResource(mapModeLabelRes(localMapMode)), modifier = Modifier.padding(start = 6.dp))
                    }
                    FilledTonalButton(
                        onClick = { map?.animateCamera(CameraUpdateFactory.newLatLngZoom(LatLng(pinLat, pinLon), RELOCATE_ZOOM)) },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Filled.MyLocation, contentDescription = null, modifier = Modifier.size(18.dp))
                        Text(stringResource(R.string.waypoint_relocate_recenter), modifier = Modifier.padding(start = 6.dp))
                    }
                }
            }
            // The coordinate panel lives BELOW the map, where a thumb reaches it: the Column's
            // bottom inset padding (system bars, or the IME when it is up) keeps it clear of the
            // navigation bar, and the map above simply gives up the room. The map Box's
            // BottomEnd "Recenter" button therefore sits just above the panel, never under it.
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = latText,
                    onValueChange = {
                        latText = it
                        editingCoords = true
                    },
                    label = { Text(stringResource(R.string.waypoint_relocate_lat)) },
                    singleLine = true,
                    isError = coordError,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Next),
                    keyboardActions =
                        KeyboardActions(
                            onNext = { focusManager.moveFocus(FocusDirection.Next) },
                        ),
                    modifier =
                        Modifier.weight(1f).onFocusChanged { focus ->
                            if (!focus.isFocused && editingCoords) applyTypedCoordinates()
                        },
                )
                OutlinedTextField(
                    value = lonText,
                    onValueChange = {
                        lonText = it
                        editingCoords = true
                    },
                    label = { Text(stringResource(R.string.waypoint_relocate_lon)) },
                    singleLine = true,
                    isError = coordError,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
                    keyboardActions =
                        KeyboardActions(
                            onDone = { applyAndCloseKeyboard() },
                        ),
                    modifier =
                        Modifier.weight(1f).onFocusChanged { focus ->
                            if (!focus.isFocused && editingCoords) applyTypedCoordinates()
                        },
                )
                FilledIconButton(onClick = { applyAndCloseKeyboard() }) {
                    Icon(Icons.Filled.Check, contentDescription = stringResource(R.string.waypoint_relocate_apply))
                }
            }
            if (coordError) {
                Text(
                    stringResource(R.string.waypoint_relocate_invalid),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp),
                )
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}
