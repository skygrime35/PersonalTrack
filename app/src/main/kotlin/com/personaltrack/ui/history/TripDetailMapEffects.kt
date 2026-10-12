package com.personaltrack.ui.history

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.personaltrack.data.AppContainer
import com.personaltrack.data.db.TrackPointEntity
import com.personaltrack.data.db.WaypointEntity
import com.personaltrack.data.settings.DirectionDisplay
import com.personaltrack.data.settings.MapMode
import com.personaltrack.map.DirectionRenderer
import com.personaltrack.map.HillshadeRenderer
import com.personaltrack.map.TrackRenderer
import com.personaltrack.map.TrackThinning
import com.personaltrack.ui.common.TrackMapState
import com.personaltrack.ui.common.rememberWaypointTapEffect
import com.personaltrack.ui.map.WaypointMarkerRenderer
import com.personaltrack.ui.map.WaypointTap
import com.personaltrack.ui.theme.LocalAppDarkTheme
import kotlinx.coroutines.delay
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import kotlin.math.ceil

/** Points above which the map render/preview gets thinned — see [thinnedForPreview]. */
internal const val PREVIEW_POINT_THRESHOLD = 3000

/**
 * Minimum delay between two split/crop preview GeoJSON updates while dragging the slider — same
 * cadence family as [com.personaltrack.map.LiveGradientGate]'s live-refresh gate, applied locally
 * here via a debounced [LaunchedEffect] instead of a shared gate class.
 */
private const val PREVIEW_UPDATE_THROTTLE_MS = 200L

/**
 * Thins [this] for what actually reaches the map's GeoJSON layer: the plain track render and the
 * live split/crop preview (rebuilt on entering edit mode, then updated on every slider drag frame —
 * the only map-render path in the app with no point-count guard). Reuses [TrackThinning]'s
 * per-segment uniform stride, the same technique [com.personaltrack.map.SpeedTrackCalculator] and
 * [com.personaltrack.map.AltitudeTrackCalculator] already apply above their own thresholds, so
 * segment boundaries and endpoints always survive. Split/crop INDICES (see [TripEditMath]) and the
 * timestamps used at confirm time are computed separately, straight off the full, untouched point
 * list — only the rendered preview is thinned, never the operation itself.
 */
internal fun List<TrackRenderer.TrackPoint>.thinnedForPreview(threshold: Int = PREVIEW_POINT_THRESHOLD): List<TrackRenderer.TrackPoint> {
    if (size <= threshold) return this
    val stride = ceil(size.toDouble() / threshold).toInt().coerceAtLeast(2)
    return TrackThinning.thin(this, stride)
}

@Composable
internal fun TripHillshadeAndCameraEffects(
    style: Style?,
    map: MapLibreMap?,
    points: List<TrackPointEntity>,
    trackPoints: List<TrackRenderer.TrackPoint>,
    map3dEnabled: Boolean,
    mapMode: MapMode,
) {
    val darkTheme = LocalAppDarkTheme.current
    // Hillshade is on whenever 3D is enabled, or the base map mode is TERRAIN (relief at a flat
    // camera — see MapMode's doc): both drive the exact same DEM layer, so they're ORed here.
    val hillshadeActive = map3dEnabled || mapMode == MapMode.TERRAIN

    // Hillshade relief: added/removed before the track effects below so tracks always render on top
    // of it, regardless of which order these effects happen to run in on a given frame.
    LaunchedEffect(style, map3dEnabled, mapMode, darkTheme) {
        val s = style ?: return@LaunchedEffect
        if (hillshadeActive) {
            HillshadeRenderer.ensure(s, darkTheme)
        } else {
            HillshadeRenderer.remove(s)
        }
    }

    // Camera framing: fit once per data load, not on every slider drag during split/crop preview.
    // Always preserves the user's current orientation instead of snapping back to north-up/flat —
    // the 3D toggle is a pure hillshade switch and never moves the camera.
    LaunchedEffect(style, points) {
        val m = map
        if (m != null && points.isNotEmpty()) {
            TrackRenderer.cameraToBounds(
                m,
                trackPoints,
                bearing = m.cameraPosition.bearing,
                tilt = m.cameraPosition.tilt,
            )
        }
    }
}

@Composable
internal fun TripTrackSourceEffect(
    style: Style?,
    points: List<TrackPointEntity>,
    trackPoints: List<TrackRenderer.TrackPoint>,
    editMode: EditMode,
    splitIndex: Int,
    cropStartIndex: Int,
    cropEndIndex: Int,
    tracesAboveRoads: Boolean,
    map3dEnabled: Boolean,
    mapMode: MapMode,
) {
    // Synchronous (not LaunchedEffect): the direction overlay below runs synchronously in the same
    // commit and must find the trip source already created, whatever the effect ordering. Not keyed
    // on splitFraction/cropStartIndex/cropEndIndex: those change continuously while dragging the
    // split/crop slider, and a full source/layer teardown+rebuild on every drag frame is expensive.
    // Their live updates are instead pushed incrementally by the LaunchedEffect below.
    DisposableEffect(style, points, editMode, tracesAboveRoads, map3dEnabled, mapMode) {
        val s = style ?: return@DisposableEffect onDispose {}
        TrackRenderer.clear(s)
        SplitPreviewRenderer.clear(s)
        when (editMode) {
            EditMode.NONE ->
                if (points.isNotEmpty()) {
                    TrackRenderer.addTripTrack(
                        s,
                        trackPoints.thinnedForPreview(),
                        TrackRenderer.DEFAULT_OVERLAY_COLOR,
                        aboveRoads = tracesAboveRoads,
                    )
                }
            EditMode.SPLIT -> {
                SplitPreviewRenderer.show(
                    s,
                    trackPoints.take(splitIndex).thinnedForPreview(),
                    trackPoints.drop(splitIndex).thinnedForPreview(),
                    aboveRoads = tracesAboveRoads,
                )
            }
            EditMode.CROP -> {
                val (kept, removed) = TripEditMath.keptAndRemoved(trackPoints, cropStartIndex, cropEndIndex)
                SplitPreviewRenderer.show(
                    s,
                    removed.thinnedForPreview(),
                    kept.thinnedForPreview(),
                    aboveRoads = tracesAboveRoads,
                )
            }
        }
        onDispose {}
    }
}

@Composable
internal fun TripPreviewDragEffect(
    style: Style?,
    points: List<TrackPointEntity>,
    trackPoints: List<TrackRenderer.TrackPoint>,
    editMode: EditMode,
    splitFraction: Float,
    splitIndex: Int,
    cropStartIndex: Int,
    cropEndIndex: Int,
    tracesAboveRoads: Boolean,
) {
    // Drives the split/crop preview during a slider drag: only updates the existing sources'
    // GeoJSON data (see SplitPreviewRenderer.update) instead of the full rebuild above, which stays
    // reserved for entering/leaving edit mode or a change in the underlying point data. Reruns on
    // every drag frame (splitFraction/cropStartIndex/cropEndIndex change on each pointer move), so
    // its body is throttled to PREVIEW_UPDATE_THROTTLE_MS: a fast drag cancels+restarts this
    // LaunchedEffect before the delay elapses, so intermediate frames never reach the update call,
    // while the trailing frame (drag pause or release) always survives long enough to fire —
    // bounding the update rate without ever skipping the final, exact selection. take/drop happen on
    // the already-mapped `trackPoints` (see above) instead of re-mapping `points` on every frame.
    var lastPreviewRenderTs by remember { mutableLongStateOf(0L) }
    LaunchedEffect(style, editMode, splitFraction, cropStartIndex, cropEndIndex, tracesAboveRoads) {
        val s = style ?: return@LaunchedEffect
        if (points.isEmpty() || editMode == EditMode.NONE) return@LaunchedEffect
        val elapsedSinceLastRender = System.currentTimeMillis() - lastPreviewRenderTs
        if (elapsedSinceLastRender < PREVIEW_UPDATE_THROTTLE_MS) {
            delay(PREVIEW_UPDATE_THROTTLE_MS - elapsedSinceLastRender)
        }
        lastPreviewRenderTs = System.currentTimeMillis()
        when (editMode) {
            EditMode.SPLIT -> {
                SplitPreviewRenderer.update(
                    s,
                    trackPoints.take(splitIndex).thinnedForPreview(),
                    trackPoints.drop(splitIndex).thinnedForPreview(),
                    aboveRoads = tracesAboveRoads,
                )
            }
            EditMode.CROP -> {
                val (kept, removed) = TripEditMath.keptAndRemoved(trackPoints, cropStartIndex, cropEndIndex)
                SplitPreviewRenderer.update(
                    s,
                    removed.thinnedForPreview(),
                    kept.thinnedForPreview(),
                    aboveRoads = tracesAboveRoads,
                )
            }
            EditMode.NONE -> Unit
        }
    }
}

@Composable
internal fun TripDirectionEffect(
    style: Style?,
    points: List<TrackPointEntity>,
    editMode: EditMode,
    directionDisplay: DirectionDisplay,
    tracesAboveRoads: Boolean,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    // Direction-of-travel overlay: only in the plain view (not during split/crop preview, where the
    // trip source is cleared above); shares TrackRenderer's source, so no separate points sync.
    DisposableEffect(style, points, tracesAboveRoads, directionDisplay, editMode) {
        val s = style
        val animator =
            if (s != null && editMode == EditMode.NONE && points.isNotEmpty()) {
                DirectionRenderer.apply(context, s, directionDisplay, TrackRenderer.DEFAULT_OVERLAY_COLOR, aboveRoads = tracesAboveRoads)
            } else {
                s?.let { DirectionRenderer.clear(it) }
                null
            }
        val observer =
            LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_PAUSE -> animator?.pause()
                    Lifecycle.Event.ON_RESUME -> animator?.resume()
                    else -> Unit
                }
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            animator?.cancel()
            s?.let { DirectionRenderer.clear(it) }
        }
    }
}

@Composable
internal fun TripWaypointEffects(
    style: Style?,
    map: MapLibreMap?,
    waypoints: List<WaypointEntity>,
    onWaypointTap: (List<Long>) -> Unit,
) {
    val context = LocalContext.current
    val tapTolerancePx = with(LocalDensity.current) { WaypointTap.TAP_TOLERANCE_DP.dp.toPx() }
    // Waypoint pins: same shared renderer as GlobalMapScreen ([WaypointMarkerRenderer]) instead of the
    // native Marker/annotation API, so a waypoint's color/shape/emoji styling shows here too. Always
    // visible on the trip detail — unlike the global map, there's no toggle for this screen.
    LaunchedEffect(style, waypoints) {
        val s = style ?: return@LaunchedEffect
        WaypointMarkerRenderer.addOrUpdate(context, s, waypoints, visible = true)
    }

    // Waypoint tap-to-open: shared with GlobalMapScreen's identical effect (see its own doc for why
    // it keys on `map` alone, not onMapReady).
    rememberWaypointTapEffect(map = map, tapTolerancePx = tapTolerancePx) { ids -> onWaypointTap(ids) }
}

/** Map-related settings of the trip detail, collected in the original order. */
internal class TripMapSettings(
    val tracesAboveRoads: Boolean,
    val directionDisplay: DirectionDisplay,
    val map3dEnabled: Boolean,
    val mapMode: MapMode,
)

@Composable
internal fun rememberTripMapSettings(
    viewModel: HistoryViewModel,
    container: AppContainer,
): TripMapSettings {
    val tracesAboveRoads by container.settings.tracesAboveRoads.collectAsStateWithLifecycle(initialValue = true)
    val directionDisplay by container.settings.directionDisplay.collectAsStateWithLifecycle(initialValue = DirectionDisplay.OFF)
    val map3dEnabled by viewModel.map3dEnabled.collectAsStateWithLifecycle()
    val mapMode by viewModel.mapMode.collectAsStateWithLifecycle()
    return TripMapSettings(tracesAboveRoads, directionDisplay, map3dEnabled, mapMode)
}

/**
 * All the map side effects of the trip detail, in their original order (hillshade, camera, track source,
 * drag preview, direction overlay, waypoint pins and taps).
 */
@Composable
internal fun TripMapEffects(
    trackMapState: TrackMapState,
    points: List<TrackPointEntity>,
    trackPoints: List<TrackRenderer.TrackPoint>,
    waypoints: List<WaypointEntity>,
    edit: TripEditState,
    splitIndex: Int,
    settings: TripMapSettings,
    onWaypointTap: (List<Long>) -> Unit,
) {
    // `by`, not `=`: see TrackMapState's doc — the effects must read the live value when they run, not a
    // Style frozen at composition time that a map-mode switch has superseded since.
    val map by trackMapState.mapState
    val style by trackMapState.styleState
    TripHillshadeAndCameraEffects(style, map, points, trackPoints, settings.map3dEnabled, settings.mapMode)
    TripTrackSourceEffect(
        style, points, trackPoints, edit.editMode, splitIndex, edit.cropStartIndex, edit.cropEndIndex,
        settings.tracesAboveRoads, settings.map3dEnabled, settings.mapMode,
    )
    TripPreviewDragEffect(
        style, points, trackPoints, edit.editMode, edit.splitFraction, splitIndex, edit.cropStartIndex, edit.cropEndIndex,
        settings.tracesAboveRoads,
    )
    TripDirectionEffect(style, points, edit.editMode, settings.directionDisplay, settings.tracesAboveRoads)
    TripWaypointEffects(style, map, waypoints, onWaypointTap)
}
