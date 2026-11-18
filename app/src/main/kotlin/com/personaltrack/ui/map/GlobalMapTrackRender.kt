package com.personaltrack.ui.map
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.personaltrack.data.settings.HeatmapMode
import com.personaltrack.map.AltitudeColorScale
import com.personaltrack.map.AltitudeTrackCalculator
import com.personaltrack.map.AltitudeTrackRenderer
import com.personaltrack.map.SpeedTrackCalculator
import com.personaltrack.map.SpeedTrackRenderer
import com.personaltrack.map.TrackRenderer
import com.personaltrack.map.toGradientSegment
import com.personaltrack.ui.common.TrackMapState
import org.maplibre.android.maps.Style

/**
 * What the track render effect remembers between runs: the inputs that force a full clear + re-add
 * (switching mode, or the anchor setting flipping — both change which layer/kind is on the style, which a
 * plain setGeoJson can't express). A pure data change (the active trip growing, the period filter
 * narrowing/widening, a trip completing) instead goes through TrackRenderer.updateAllTracksOverlay/
 * updateHeatmapHalo, which reuse the existing source via setGeoJson — this is what keeps the live trip's
 * growth cheap instead of a full source rebuild on every GPS fix.
 */
@Stable
internal class TrackRenderMemo {
    var lastRenderMode by mutableStateOf<HeatmapMode?>(null)
    var lastRenderAboveRoads by mutableStateOf<Boolean?>(null)
    var lastSpeedRampMaxMps by mutableStateOf<Double?>(null)
    var lastAltitudeRampBounds by mutableStateOf<AltitudeColorScale.Bounds?>(null)

    // Forces a clear + re-add whenever hillshade presence flips (3D toggle, or entering/leaving
    // TERRAIN mode): the hillshade layer adds/removes itself on the same style, and the
    // track layers must be re-added afterwards to stay on top of it.
    var lastRenderHillshadeActive by mutableStateOf<Boolean?>(null)

    // Companion to the LIVE-TICK THROTTLE in [rememberSegmentCache]: the render effect re-fires on every ~1s
    // live tick (tracksByTrip's identity changes), but the throttled caches only produce a fresh
    // segment list every LIVE_GRADIENT_RECOMPUTE_MIN_INTERVAL_MS — in between, the SPEED/ALTITUDE
    // branches would re-upload the exact same features via setGeoJson, which is the dominant cost
    // (LiveGradientGate's doc). Guarded by the segment list's identity AND the Style instance
    // (a reloaded style has lost its sources and must be re-fed even with identical segments);
    // any pass through TrackRenderer.clear voids the guard so the rebuild always re-uploads.
    var lastUploadedSpeedSegments by mutableStateOf<List<SpeedTrackCalculator.SpeedSegment>?>(null)
    var lastUploadedAltitudeSegments by mutableStateOf<List<AltitudeTrackCalculator.AltitudeSegment>?>(null)
    var lastUploadedGradientStyle by mutableStateOf<Style?>(null)

    /** Clears the style's track layers when a rebuild trigger fired, then records the inputs of this pass. */
    fun prepare(
        currentStyle: Style,
        mode: HeatmapMode,
        aboveRoads: Boolean,
        hillshadeActive: Boolean,
        gradient: GlobalGradientData,
    ) {
        // The SPEED/ALTITUDE layers' color ramps are baked into the layer at creation time
        // (MapLibre has no "update just the paint expression" call exposed here), so a full
        // clear+rebuild is also needed whenever the adaptive bounds themselves move — not only
        // on a mode/anchor switch.
        val speedRampChanged = mode == HeatmapMode.SPEED && lastSpeedRampMaxMps != gradient.speedBounds.maxMps
        // Unlike SPEED (which only ever moves its upper bound — the lower bound is pinned to 0),
        // ALTITUDE's lower bound moves too (a climb's floor shifts as much as its ceiling), so the
        // ramp key must be the whole Bounds, not just one field — comparing maxM alone would miss
        // a min-only shift and leave the ramp's absolute stop values stale.
        val altitudeRampChanged = mode == HeatmapMode.ALTITUDE && lastAltitudeRampBounds != gradient.altitudeBounds
        if (lastRenderMode != mode ||
            (lastRenderAboveRoads != null && lastRenderAboveRoads != aboveRoads) ||
            speedRampChanged ||
            altitudeRampChanged ||
            (lastRenderHillshadeActive != null && lastRenderHillshadeActive != hillshadeActive)
        ) {
            TrackRenderer.clear(currentStyle)
            lastUploadedSpeedSegments = null
            lastUploadedAltitudeSegments = null
        }
        lastRenderMode = mode
        lastRenderAboveRoads = aboveRoads
        lastRenderHillshadeActive = hillshadeActive
        if (mode == HeatmapMode.SPEED) lastSpeedRampMaxMps = gradient.speedBounds.maxMps
        if (mode == HeatmapMode.ALTITUDE) lastAltitudeRampBounds = gradient.altitudeBounds
    }

    fun renderSpeed(
        currentStyle: Style,
        gradient: GlobalGradientData,
        aboveRoads: Boolean,
    ) {
        if (lastUploadedSpeedSegments !== gradient.speedSegments || lastUploadedGradientStyle !== currentStyle) {
            SpeedTrackRenderer.updateSpeedTracks(currentStyle, gradient.speedSegments, gradient.speedBounds, aboveRoads = aboveRoads)
            lastUploadedSpeedSegments = gradient.speedSegments
            lastUploadedGradientStyle = currentStyle
        }
    }

    fun renderAltitude(
        currentStyle: Style,
        gradient: GlobalGradientData,
        aboveRoads: Boolean,
    ) {
        val altitudeBounds = gradient.altitudeBounds
        if (altitudeBounds == null) {
            AltitudeTrackRenderer.remove(currentStyle)
            lastUploadedAltitudeSegments = null
            return
        }
        if (lastUploadedAltitudeSegments !== gradient.altitudeSegments || lastUploadedGradientStyle !== currentStyle) {
            AltitudeTrackRenderer.update(
                currentStyle,
                gradient.altitudeSegments.map { it.toGradientSegment() },
                AltitudeColorScale.STOPS.map { stopSpec ->
                    val altitudeAtStop = altitudeBounds.minM + stopSpec.fraction * (altitudeBounds.maxM - altitudeBounds.minM)
                    altitudeAtStop.toFloat() to stopSpec.colorHex
                },
                altitudeBounds.minM,
                altitudeBounds.maxM,
                aboveRoads = aboveRoads,
            )
            lastUploadedAltitudeSegments = gradient.altitudeSegments
            lastUploadedGradientStyle = currentStyle
        }
    }
}

// Not wrapped in withContext(Dispatchers.Default): TrackRenderer's add*/update* calls build
// their FeatureCollection and mutate the MapLibre Style (addSource/addLayer/setGeoJson) in
// the same call, with no split point exposed by that API. MapLibre's Style/GeoJsonSource
// objects are main-thread-bound (native JNI handles, not documented as thread-safe), so
// offloading the whole call to Dispatchers.Default would touch them off Main — unsafe.
// Splitting geometry-prep from style-mutation would require changing TrackRenderer's
// contract, which is out of scope here.
@Composable
internal fun GlobalTrackRenderEffect(
    trackMapState: TrackMapState,
    uiState: GlobalMapUiState,
    tracesAboveRoads: Boolean,
    hillshadeActive: Boolean,
    gradient: GlobalGradientData,
) {
    val style by trackMapState.styleState
    val memo = remember { TrackRenderMemo() }
    LaunchedEffect(
        style,
        uiState.tracksByTrip,
        uiState.allPoints,
        uiState.heatmapMode,
        tracesAboveRoads,
        gradient.speedBounds,
        gradient.altitudeBounds,
        hillshadeActive,
    ) {
        val currentStyle = style ?: return@LaunchedEffect
        memo.prepare(currentStyle, uiState.heatmapMode, tracesAboveRoads, hillshadeActive, gradient)
        when (uiState.heatmapMode) {
            HeatmapMode.TRACES ->
                TrackRenderer.updateAllTracksOverlay(currentStyle, uiState.tracksByTrip, aboveRoads = tracesAboveRoads)
            HeatmapMode.CLASSIC ->
                TrackRenderer.updateAllTracksOverlay(
                    currentStyle,
                    uiState.tracksByTrip,
                    aboveRoads = tracesAboveRoads,
                    colorHex = TrackRenderer.CLASSIC_COLOR,
                    opacity = 1f,
                )
            HeatmapMode.HALO ->
                TrackRenderer.updateHeatmapHalo(currentStyle, uiState.allPoints, aboveRoads = tracesAboveRoads)
            HeatmapMode.SPEED -> memo.renderSpeed(currentStyle, gradient, tracesAboveRoads)
            HeatmapMode.ALTITUDE -> memo.renderAltitude(currentStyle, gradient, tracesAboveRoads)
        }
    }
}
