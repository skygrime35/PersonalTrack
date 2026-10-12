package com.personaltrack.ui.common

import android.annotation.SuppressLint
import android.graphics.PointF
import android.view.MotionEvent
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.SoftwareKeyboardController
import com.personaltrack.data.settings.MapMode
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView

/**
 * Every piece of state the relocate dialog shares between its panels, its effects and the map
 * listeners, plus the operations that change it. The saveable fields (pin, map mode, coordinate
 * text and error flag) are handed in as the [MutableState]s `rememberSaveable` produced; everything
 * else is plain `mutableStateOf`, deliberately not saveable (see the field comments).
 */
internal class RelocateState(
    initialLat: Double,
    initialLon: Double,
    pinLatState: MutableState<Double>,
    pinLonState: MutableState<Double>,
    localMapModeState: MutableState<MapMode>,
    latTextState: MutableState<String>,
    lonTextState: MutableState<String>,
    coordErrorState: MutableState<Boolean>,
    private val currentFocusManager: State<FocusManager>,
    private val currentKeyboardController: State<SoftwareKeyboardController?>,
    // Listeners registered once per map instance must read the *current* pin, not the one that existed
    // when they were built.
    val currentPin: State<LatLng>,
) {
    var pinLat by pinLatState
    var pinLon by pinLonState
    var localMapMode by localMapModeState

    // The lat/lon text fields mirror pinLat/pinLon, except while the user is actively typing --
    // resynced from the pin only once editing ends (focus loss), so a drag/tap on the map never
    // clobbers a keystroke in flight.
    var latText by latTextState
    var lonText by lonTextState
    var coordError by coordErrorState
    var editingCoords by mutableStateOf(false)

    // Focus, followed per field, because it -- not editingCoords -- is what "the coordinate editor is
    // open" actually means for a touch landing on the map. See [CoordinateEditor.ownsMapTouch].
    var latFocused by mutableStateOf(false)
    var lonFocused by mutableStateOf(false)

    // Deliberately not saveable: a configuration change builds a brand-new MapView sitting at the
    // default camera, which must be re-centered on the (saved) pin rather than left at null island.
    var cameraPlaced by mutableStateOf(false)
    var map by mutableStateOf<MapLibreMap?>(null)
    var mapView by mutableStateOf<MapView?>(null)

    // Exposed as the State object itself (not just the `pinScreen` delegate below) so the pin overlay
    // can be handed the state and read it in its own composable scope -- see RelocatePinOverlay's doc
    // for why that isolates recomposition to just the overlay on every drag frame.
    val pinScreenState = mutableStateOf<PointF?>(null)
    var pinScreen by pinScreenState

    // Not saveable, like map/mapView/cameraPlaced above: a configuration change rebuilds this dialog
    // from the (saved) pin position, and restarting the undo/redo trail there is an acceptable loss --
    // the alternative is a custom Saver for a mutable, unbounded list.
    private val positionHistory = PositionHistory(GeoPoint(initialLat, initialLon))
    var canUndo by mutableStateOf(positionHistory.canUndo)
    var canRedo by mutableStateOf(positionHistory.canRedo)

    /**
     * [CoordinateEditor.ownsMapTouch] over the live state, called from the map listeners at the
     * instant the finger lands. Deliberately not a `rememberUpdatedState` snapshot: these are this
     * holder's own [androidx.compose.runtime.MutableState]s, captured by the listeners once and
     * read through ever after, so a focus change is visible to the very next touch event instead of
     * to the next touch event *after* the recomposition that would refresh a snapshot of it.
     */
    fun editorOwnsTouch(): Boolean = CoordinateEditor.ownsMapTouch(latFocused || lonFocused, editingCoords)

    private fun refreshUndoRedoState() {
        canUndo = positionHistory.canUndo
        canRedo = positionHistory.canRedo
    }

    /** Moves the pin (state + overlay + camera) to [point] without touching the undo/redo history. */
    private fun movePinTo(point: GeoPoint) {
        pinLat = point.lat
        pinLon = point.lon
        pinScreen = map?.projection?.toScreenLocation(LatLng(point.lat, point.lon))
        map?.animateCamera(CameraUpdateFactory.newLatLngZoom(LatLng(point.lat, point.lon), RELOCATE_ZOOM))
    }

    /** Records a new placement -- the one call site every placement gesture funnels through. */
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

    /** Re-centres the camera on the current pin at [RELOCATE_ZOOM]. */
    fun recenter() {
        map?.animateCamera(CameraUpdateFactory.newLatLngZoom(LatLng(pinLat, pinLon), RELOCATE_ZOOM))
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
     * Behind the "Done" IME action and every touch on the map made while the editor is open: applies
     * the in-flight edit if there is one and it parses (an invalid one just sets [coordError],
     * leaving the pin untouched), then ends the editing session and dismisses the keyboard either
     * way.
     *
     * Nothing is applied when no edit is pending -- a touch that merely dismisses the keyboard must
     * not re-push the position it is already on, which would add a phantom undo step and re-centre
     * the camera. The two flags are cleared *before* [androidx.compose.ui.focus.FocusManager.clearFocus]
     * so the `onFocusChanged` handlers it fires cannot run [applyTypedCoordinates] a second time.
     */
    fun applyAndCloseKeyboard() {
        if (editingCoords) applyTypedCoordinates()
        editingCoords = false
        latFocused = false
        lonFocused = false
        currentFocusManager.value.clearFocus()
        currentKeyboardController.value?.hide()
    }

    /** TopAppBar "Valider": applies an in-flight edit first so typing then tapping Confirm never loses it; an invalid edit blocks the confirm. */
    fun confirm(onConfirm: (lat: Double, lon: Double) -> Unit) {
        if (editingCoords) {
            if (applyTypedCoordinates()) onConfirm(pinLat, pinLon)
        } else {
            onConfirm(pinLat, pinLon)
        }
    }
}

@Composable
internal fun rememberRelocateState(
    initialLat: Double,
    initialLon: Double,
    mapMode: MapMode,
): RelocateState {
    val pinLat = rememberSaveable { mutableStateOf(initialLat) }
    val pinLon = rememberSaveable { mutableStateOf(initialLon) }
    val localMapMode = rememberSaveable { mutableStateOf(mapMode) }
    val latText = rememberSaveable { mutableStateOf(CoordinateInput.format(pinLat.value)) }
    val lonText = rememberSaveable { mutableStateOf(CoordinateInput.format(pinLon.value)) }
    val coordError = rememberSaveable { mutableStateOf(false) }
    // Captured via rememberUpdatedState so the map-touch listeners (registered once per MapView
    // in a DisposableEffect, not on every recomposition) always call the current controller/manager
    // rather than one closed over at listener-creation time.
    val currentFocusManager = rememberUpdatedState(LocalFocusManager.current)
    val currentKeyboardController = rememberUpdatedState(LocalSoftwareKeyboardController.current)
    val currentPin = rememberUpdatedState(LatLng(pinLat.value, pinLon.value))
    return remember {
        RelocateState(
            initialLat,
            initialLon,
            pinLat,
            pinLon,
            localMapMode,
            latText,
            lonText,
            coordError,
            currentFocusManager,
            currentKeyboardController,
            currentPin,
        )
    }
}

/**
 * The dialog's side effects, in the order the original single composable declared them: the
 * coordinate-text resync, the overlay re-projection, then the two per-map listener registrations.
 */
@Composable
internal fun RelocateEffects(
    state: RelocateState,
    grabRadiusPx: Float,
) {
    LaunchedEffect(state.pinLat, state.pinLon, state.editingCoords) {
        if (!state.editingCoords) {
            state.latText = CoordinateInput.format(state.pinLat)
            state.lonText = CoordinateInput.format(state.pinLon)
        }
    }

    // Keeps the overlay glued to its geographic position when the pin moves (and on the first layout).
    LaunchedEffect(state.map, state.pinLat, state.pinLon) {
        state.pinScreen = state.map?.projection?.toScreenLocation(LatLng(state.pinLat, state.pinLon))
    }

    RelocateMapListenersEffect(state)
    RelocateTouchEffect(state, grabRadiusPx)
}

@Composable
private fun RelocateMapListenersEffect(state: RelocateState) {
    DisposableEffect(state.map) {
        val currentMap = state.map
        if (currentMap == null) {
            onDispose { }
        } else {
            // Camera moves (pan/zoom/rotate) leave the pin's coordinates alone and only change where
            // they land on screen.
            val cameraListener =
                MapLibreMap.OnCameraMoveListener {
                    state.pinScreen = currentMap.projection.toScreenLocation(state.currentPin.value)
                }
            // Safety net for the MapView-resize case below (keyboard opening/closing the coordinate
            // panel shrinks/grows the map's Box without moving the camera, so MapLibre never fires
            // onCameraMove for it): if the resize also nudges the camera idle state, this recomputes
            // the overlay one more time from the settled projection.
            val idleListener =
                MapLibreMap.OnCameraIdleListener {
                    state.pinScreen = currentMap.projection.toScreenLocation(state.currentPin.value)
                }
            val clickListener =
                MapLibreMap.OnMapClickListener { latLng ->
                    if (state.editorOwnsTouch()) {
                        // Belt and braces only: a touch made while the editor is open is swallowed by
                        // the MapView's own OnTouchListener, so MapLibre never turns it into a
                        // click and this branch is not reached. It stays because the touch listener is
                        // only installed once TrackMap has handed out its MapView, and a click arriving
                        // before that must not place the pin either.
                        state.applyAndCloseKeyboard()
                    } else {
                        state.pinLat = latLng.latitude
                        state.pinLon = latLng.longitude
                        state.pinScreen = currentMap.projection.toScreenLocation(latLng)
                        state.pushPosition(latLng.latitude, latLng.longitude)
                    }
                    true
                }
            currentMap.addOnCameraMoveListener(cameraListener)
            currentMap.addOnCameraIdleListener(idleListener)
            currentMap.addOnMapClickListener(clickListener)
            onDispose {
                currentMap.removeOnCameraMoveListener(cameraListener)
                currentMap.removeOnCameraIdleListener(idleListener)
                currentMap.removeOnMapClickListener(clickListener)
            }
        }
    }
}

@SuppressLint("ClickableViewAccessibility")
@Composable
private fun RelocateTouchEffect(
    state: RelocateState,
    grabRadiusPx: Float,
) {
    DisposableEffect(state.map, state.mapView) {
        val currentMap = state.map
        val view = state.mapView
        if (currentMap == null || view == null) {
            onDispose { }
        } else {
            // The keyboard opening/closing behind the coordinate panel resizes this MapView's Box
            // without moving the camera, so neither OnCameraMoveListener nor OnCameraIdleListener
            // above ever fires for it -- MapLibre keeps the geographic center and silently recomputes
            // its projection to the new size, which is exactly what leaves the (screen-space) overlay
            // stuck at its pre-resize position until something else nudges pinScreen back in sync.
            // View.layout() runs the MapView's own onSizeChanged (which is what updates the native
            // projection) before it notifies OnLayoutChangeListeners, but the resize the native side
            // reacts to is dispatched to the GL/render thread rather than applied synchronously, so
            // reading map.projection from inside the listener itself can still observe the old size;
            // posting the read runs it on the next frame, after that dispatch has settled.
            val layoutListener =
                View.OnLayoutChangeListener { v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
                    val sizeChanged = (right - left != oldRight - oldLeft) || (bottom - top != oldBottom - oldTop)
                    if (sizeChanged) {
                        v.post {
                            state.pinScreen = currentMap.projection.toScreenLocation(state.currentPin.value)
                        }
                    }
                }
            view.addOnLayoutChangeListener(layoutListener)
            view.setOnTouchListener(RelocateTouchHandler(state, currentMap, grabRadiusPx))
            onDispose {
                view.setOnTouchListener(null)
                view.removeOnLayoutChangeListener(layoutListener)
            }
        }
    }
}

/**
 * The [MapView]-level touch arbitration: a gesture is either spent dismissing the open coordinate
 * editor ([dismissing]), a fine-placement drag of the pin ([dragging]), or left to MapLibre.
 */
private class RelocateTouchHandler(
    private val state: RelocateState,
    private val currentMap: MapLibreMap,
    private val grabRadiusPx: Float,
) : View.OnTouchListener {
    private var dragging = false

    // A gesture that landed while the coordinate editor was open: it is spent dismissing the
    // editor, and stays consumed to its very last event so MapLibre's gesture detector never
    // sees the sequence and can never fire onMapClick for it.
    private var dismissing = false
    private var startPin = PointF()
    private var startFinger = PointF()

    override fun onTouch(
        v: View,
        event: MotionEvent,
    ): Boolean =
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> onDown(event)
            MotionEvent.ACTION_MOVE -> {
                if (dragging) {
                    val moved = RelocateMath.dragged(startPin, startFinger, PointF(event.x, event.y), RELOCATE_DRAG_GAIN)
                    val latLng = currentMap.projection.fromScreenLocation(moved)
                    state.pinLat = latLng.latitude
                    state.pinLon = latLng.longitude
                    state.pinScreen = moved
                }
                dragging || dismissing
            }
            MotionEvent.ACTION_UP -> {
                val handled = dragging || dismissing
                // One history entry for the whole drag, recorded here at its end -- not on
                // every ACTION_MOVE, which only updates the live pin/overlay position.
                if (dragging) state.pushPosition(state.pinLat, state.pinLon)
                dragging = false
                dismissing = false
                handled
            }
            MotionEvent.ACTION_CANCEL -> {
                val handled = dragging || dismissing
                dragging = false
                dismissing = false
                handled
            }
            // Extra fingers landing mid-gesture stay swallowed: a gesture that started on the
            // pin belongs to the pin until it ends, and one that started on an open editor
            // belongs to the editor.
            else -> dragging || dismissing
        }

    private fun onDown(event: MotionEvent): Boolean {
        if (state.editorOwnsTouch()) {
            // The editor owns this touch: apply the pending edit (or flag it invalid),
            // dismiss the keyboard, leave the pin where it is. The *next* touch, with
            // the editor closed, is the one that places it.
            //
            // The decision has to happen here, at ACTION_DOWN, and consume the gesture:
            // MapLibre only reports a tap from onSingleTapConfirmed, one double-tap
            // timeout after the finger lifts, and it reports a *position*, not a
            // decision -- leaving the guard to be re-read far too late to still be true.
            state.applyAndCloseKeyboard()
            dragging = false
            dismissing = true
            return true
        }
        val projected = currentMap.projection.toScreenLocation(state.currentPin.value)
        val touch = PointF(event.x, event.y)
        dismissing = false
        if (RelocateMath.isOnPin(projected, touch, grabRadiusPx)) {
            dragging = true
            startPin = projected
            startFinger = touch
            return true
        }
        dragging = false
        return false
    }
}
