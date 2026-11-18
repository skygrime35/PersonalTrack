package com.personaltrack.ui.common

import android.graphics.PointF
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.personaltrack.R
import com.personaltrack.data.settings.MapMode
import com.personaltrack.map.TrackMap
import com.personaltrack.ui.map.WaypointPinBitmaps
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import kotlin.math.roundToInt

/**
 * Fraction of the finger's travel the dragged pin follows. Below 1 the pin lags the finger, which is
 * the point: it turns a fat-finger gesture into a fine placement tool (and keeps the pin visible
 * beside the finger instead of under it).
 */
const val RELOCATE_DRAG_GAIN = 0.4f

/** How close to the pin a touch must start to grab it rather than pan the map. */
internal val PIN_GRAB_RADIUS = 32.dp

/** Halo behind the pin: makes the (10 dp) pin bitmap readable as a drag handle and meets the 48 dp touch target. */
internal val PIN_HANDLE_SIZE = 48.dp

private val PIN_ICON_SIZE = 28.dp

/** Street-level zoom: close enough that one screen pixel is a fraction of a metre, so the 0.4 gain is meaningful. */
internal const val RELOCATE_ZOOM = 17.0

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
 * Both are arbitrated on the [MapView] itself ([android.view.View.setOnTouchListener]), at
 * `ACTION_DOWN`, because that is the only moment at which the decision is still knowable: MapLibre
 * reports a tap from `onSingleTapConfirmed`, a double-tap timeout after the finger lifts, and reports
 * a position rather than a decision. A touch made while the lat/lon editor is open is spent closing it
 * ([CoordinateEditor.ownsMapTouch]) and swallowed whole, so MapLibre never sees it and cannot move the
 * pin; a touch that starts within [PIN_GRAB_RADIUS] of the pin is swallowed as a drag (the map never
 * pans); every other touch is passed straight through to MapLibre's own gesture handling. [TrackMap]
 * hands out its [MapView] via `onMapViewReady`, fired once when the view is created.
 *
 * This dialog also asks [TrackMap] for `textureMode = true`: a plain `SurfaceView` (MapLibre's default)
 * renders as a black rectangle inside an Android [Dialog] window, whose own window doesn't compose with
 * a `SurfaceView`'s separate hardware layer the way a normal activity window does.
 *
 * Known limits of that interception: a pinch/rotate whose *first* finger lands on the pin — or on the
 * map while the coordinate editor is open — is swallowed whole (MapLibre never sees the gesture), and
 * the pin is invisible to TalkBack like every other MapLibre-side map content (see AGENTS.md) —
 * Cancel/Confirm stay reachable.
 */
@Composable
fun WaypointRelocateDialog(
    initialLat: Double,
    initialLon: Double,
    pinStyle: PinStyle?,
    mapMode: MapMode,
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

    val state = rememberRelocateState(initialLat, initialLon, mapMode)
    RelocateEffects(state, grabRadiusPx)

    Surface(Modifier.fillMaxSize()) {
        // max(what this dialog's window reports, what the activity's window knows) — see
        // rememberHostWindowInsets. safeDrawing already folds the IME in (systemBars ∪ ime ∪
        // displayCutout), and this padding is the *only* thing that lifts the coordinate panel over
        // the keyboard: no separate imePadding(), and no window-side adjustment either — the window
        // manager is told to keep the window still (see FullScreenDialogWindow's soft-input bullet),
        // because a second lift would push the panel a whole keyboard height above the keyboard.
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.union(hostInsets))) {
            RelocateTopBar(state, onConfirm = onConfirm, onDismiss = onDismiss)
            RelocateMapArea(state, pinBitmap, handleSizePx)
            RelocateCoordinatePanel(state)
            Spacer(Modifier.height(8.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RelocateTopBar(
    state: RelocateState,
    onConfirm: (lat: Double, lon: Double) -> Unit,
    onDismiss: () -> Unit,
) {
    TopAppBar(
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
            ) {
                IconButton(onClick = { state.undoPosition() }, enabled = state.canUndo) {
                    Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = stringResource(R.string.waypoint_relocate_undo))
                }
                IconButton(onClick = { state.redoPosition() }, enabled = state.canRedo) {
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
            IconButton(onClick = { state.confirm(onConfirm) }) {
                Icon(Icons.Filled.Check, contentDescription = stringResource(R.string.waypoint_relocate_confirm))
            }
        },
    )
}

@Composable
private fun ColumnScope.RelocateMapArea(
    state: RelocateState,
    pinBitmap: ImageBitmap,
    handleSizePx: Int,
) {
    Box(Modifier.fillMaxWidth().weight(1f)) {
        TrackMap(
            modifier = Modifier.fillMaxSize(),
            mapMode = state.localMapMode,
            textureMode = true,
            onStyleLoading = { state.pinScreen = null },
            onMapReady = { readyMap, _ ->
                if (!state.cameraPlaced) {
                    readyMap.moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng(state.pinLat, state.pinLon), RELOCATE_ZOOM))
                    state.cameraPlaced = true
                }
                state.pinScreen = readyMap.projection.toScreenLocation(LatLng(state.pinLat, state.pinLon))
                state.map = readyMap
            },
            onMapViewReady = { view -> state.mapView = view },
        )
        RelocatePinOverlay(pinScreenState = state.pinScreenState, pinBitmap = pinBitmap, handleSizePx = handleSizePx)
        RelocateActionsMenu(state)
    }
}

// The same speed-dial menu the Map and Record tabs use, in the same corner with the
// same insets and paddings: one FAB that opens "map mode" and "recenter". The
// windowInsetsPadding is inert here — the dialog's outer Column has already consumed
// safeDrawing, so it resolves to zero — but the call is kept identical to
// GlobalMapScreen's so the corner can't drift between screens.
@Composable
private fun RelocateActionsMenu(state: RelocateState) {
    val currentMapModeLabel = stringResource(mapModeLabelRes(state.localMapMode))
    val mapModeMenuLabel = stringResource(R.string.global_map_menu_map_mode, currentMapModeLabel)
    val recenterLabel = stringResource(R.string.waypoint_relocate_recenter)
    val menuItems =
        remember(mapModeMenuLabel, currentMapModeLabel, recenterLabel) {
            listOf(
                MapMenuItem(
                    icon = Icons.Filled.Map,
                    label = mapModeMenuLabel,
                    stateDescription = currentMapModeLabel,
                    onClick = { state.localMapMode = nextMapMode(state.localMapMode) },
                ),
                MapMenuItem(
                    icon = Icons.Filled.MyLocation,
                    label = recenterLabel,
                    onClick = { state.recenter() },
                ),
            )
        }
    MapActionsMenu(
        modifier = Modifier.fillMaxSize(),
        fabModifier =
            Modifier.windowInsetsPadding(WindowInsets.safeDrawing).padding(start = 12.dp, end = 12.dp, bottom = 8.dp),
        items = menuItems,
    )
}

// The coordinate panel lives BELOW the map, where a thumb reaches it: the Column's
// bottom inset padding (system bars, or the IME when it is up) keeps it clear of the
// navigation bar, and the map above simply gives up the room. The map Box's BottomEnd
// actions menu therefore sits just above the panel, never under it. There is no Apply
// button: the keyboard's own "Done" key applies, and so does a touch on the map.
@Composable
private fun RelocateCoordinatePanel(state: RelocateState) {
    val focusManager = LocalFocusManager.current
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OutlinedTextField(
            value = state.latText,
            onValueChange = {
                state.latText = it
                state.editingCoords = true
            },
            label = { Text(stringResource(R.string.waypoint_relocate_lat)) },
            singleLine = true,
            isError = state.coordError,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Next),
            keyboardActions =
                KeyboardActions(
                    onNext = { focusManager.moveFocus(FocusDirection.Next) },
                ),
            modifier =
                Modifier.weight(1f).onFocusChanged { focus ->
                    state.latFocused = focus.isFocused
                    if (!focus.isFocused && state.editingCoords) state.applyTypedCoordinates()
                },
        )
        OutlinedTextField(
            value = state.lonText,
            onValueChange = {
                state.lonText = it
                state.editingCoords = true
            },
            label = { Text(stringResource(R.string.waypoint_relocate_lon)) },
            singleLine = true,
            isError = state.coordError,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
            keyboardActions =
                KeyboardActions(
                    onDone = { state.applyAndCloseKeyboard() },
                ),
            modifier =
                Modifier.weight(1f).onFocusChanged { focus ->
                    state.lonFocused = focus.isFocused
                    if (!focus.isFocused && state.editingCoords) state.applyTypedCoordinates()
                },
        )
    }
    if (state.coordError) {
        Text(
            stringResource(R.string.waypoint_relocate_invalid),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp),
        )
    }
}

/**
 * The dragged pin's own overlay, isolated into its own composable so [pinScreenState] — updated on
 * every `ACTION_MOVE` frame of a drag — only recomposes this small [Box], not [RelocateContent]'s
 * whole map [Box] (which also hosts [TrackMap] and the [MapActionsMenu]). Reading [pinScreenState]
 * here via `by` rather than the caller passing its already-unwrapped value is what achieves that:
 * a [androidx.compose.runtime.State] object is itself stable, so handing it down doesn't subscribe
 * the caller's scope — only this composable's own read of `.value` does.
 */
@Composable
private fun RelocatePinOverlay(
    pinScreenState: State<PointF?>,
    pinBitmap: ImageBitmap,
    handleSizePx: Int,
) {
    val screen by pinScreenState
    val current = screen ?: return
    Box(
        modifier =
            Modifier
                .offset { IntOffset(current.x.roundToInt() - handleSizePx / 2, current.y.roundToInt() - handleSizePx / 2) }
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
