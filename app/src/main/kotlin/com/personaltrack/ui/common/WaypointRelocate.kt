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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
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
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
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
            Box(Modifier.fillMaxWidth().weight(1f)) {
                TrackMap(
                    modifier = Modifier.fillMaxSize(),
                    mapMode = mapMode,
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
                Surface(
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.align(Alignment.TopCenter).padding(12.dp),
                ) {
                    Text(
                        stringResource(R.string.waypoint_relocate_hint),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    )
                }
                FilledTonalButton(
                    onClick = { map?.animateCamera(CameraUpdateFactory.newLatLngZoom(LatLng(pinLat, pinLon), RELOCATE_ZOOM)) },
                    modifier = Modifier.align(Alignment.BottomEnd).padding(12.dp),
                ) {
                    Icon(Icons.Filled.MyLocation, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text(stringResource(R.string.waypoint_relocate_recenter), modifier = Modifier.padding(start = 6.dp))
                }
            }
            Text(
                stringResource(R.string.waypoint_coordinates, pinLat, pinLon),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp),
            )
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.End,
            ) {
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.waypoint_relocate_cancel)) }
                Button(onClick = { onConfirm(pinLat, pinLon) }, modifier = Modifier.padding(start = 8.dp)) {
                    Text(stringResource(R.string.waypoint_relocate_confirm))
                }
            }
        }
    }
}
