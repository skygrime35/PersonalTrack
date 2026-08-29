package com.personaltrack.ui.common

import android.annotation.SuppressLint
import android.graphics.PointF
import android.view.MotionEvent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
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
        // decorFitsSystemWindows = false makes the dialog's own window edge-to-edge and switches its
        // softInputMode to ADJUST_RESIZE on API < 31 (Compose 1.7's DialogWrapper does this internally):
        // without it, WindowInsets.safeDrawing/ime never receive real, non-zero values inside a Dialog
        // window, so the safeDrawingPadding() below has nothing to pad for and the bottom panel ends up
        // under the navigation bar / behind the keyboard.
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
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
        return true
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
                    // A tap on the map abandons any unapplied typed edit and takes over: close the
                    // keyboard, drop focus from whichever field had it, and resync the text fields on
                    // the tapped position (the LaunchedEffect above only resyncs while editingCoords is
                    // false).
                    currentFocusManager.value.clearFocus()
                    currentKeyboardController.value?.hide()
                    editingCoords = false
                    pinLat = latLng.latitude
                    pinLon = latLng.longitude
                    pinScreen = currentMap.projection.toScreenLocation(latLng)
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
                        dragging = RelocateMath.isOnPin(projected, touch, grabRadiusPx)
                        if (dragging) {
                            startPin = projected
                            startFinger = touch
                            // Same abandon-typed-edit behaviour as a plain map tap: grabbing the pin
                            // to drag it is touching the map too.
                            currentFocusManager.value.clearFocus()
                            currentKeyboardController.value?.hide()
                            editingCoords = false
                        }
                        dragging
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
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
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
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            TopAppBar(
                title = {},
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
                FilledTonalButton(
                    onClick = { localMapMode = nextMapMode(localMapMode) },
                    modifier = Modifier.align(Alignment.TopEnd).padding(12.dp),
                ) {
                    Icon(Icons.Filled.Map, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text(stringResource(mapModeLabelRes(localMapMode)), modifier = Modifier.padding(start = 6.dp))
                }
                FilledTonalButton(
                    onClick = { map?.animateCamera(CameraUpdateFactory.newLatLngZoom(LatLng(pinLat, pinLon), RELOCATE_ZOOM)) },
                    modifier = Modifier.align(Alignment.BottomEnd).padding(12.dp),
                ) {
                    Icon(Icons.Filled.MyLocation, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text(stringResource(R.string.waypoint_relocate_recenter), modifier = Modifier.padding(start = 6.dp))
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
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
                            onDone = {
                                applyTypedCoordinates()
                                focusManager.clearFocus()
                                keyboardController?.hide()
                            },
                        ),
                    modifier =
                        Modifier.weight(1f).onFocusChanged { focus ->
                            if (!focus.isFocused && editingCoords) applyTypedCoordinates()
                        },
                )
            }
            if (coordError) {
                Text(
                    stringResource(R.string.waypoint_relocate_invalid),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp),
                )
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}
