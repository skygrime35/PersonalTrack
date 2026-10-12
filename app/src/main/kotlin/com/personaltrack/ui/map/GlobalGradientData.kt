package com.personaltrack.ui.map
import androidx.compose.material.icons.filled.Map
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.personaltrack.data.settings.HeatmapMode
import com.personaltrack.map.AltitudeColorScale
import com.personaltrack.map.AltitudeTrackCalculator
import com.personaltrack.map.SpeedColorScale
import com.personaltrack.map.SpeedTrackCalculator
import com.personaltrack.map.TrackRenderer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Minimum interval between SPEED/ALTITUDE segment-cache recomputes that are triggered by a live GPS
 * tick alone (the active trip growing) rather than by a genuine historical change — see the
 * LIVE-TICK THROTTLE comment further down. Mirrors [com.personaltrack.map.LiveGradientGate]'s
 * default, applied here to the merged multi-trip history instead of a single live trip.
 */
private const val LIVE_GRADIENT_RECOMPUTE_MIN_INTERVAL_MS = 5_000L

/**
 * Generic per-mode cache for a heavy `tracksByTrip -> (segments, bounds)` computation — backs both
 * SPEED ([SpeedTrackCalculator]/[SpeedColorScale]) and ALTITUDE ([AltitudeTrackCalculator]/
 * [AltitudeColorScale]) in [GlobalMapScreen], which used to each keep an almost-identical copy of
 * this whole cache.
 *
 * REGRESSION this fixes (found while investigating "SPEED is bugged / very slow to load"): a plain
 * `remember(tracksByTrip, heatmapMode)` keeps only ONE remembered slot, for the single
 * most-recently-seen key combination. The Display FAB cycles TRACES -> HALO -> SPEED -> TRACES ->
 * ... on repeated taps, so every tap changes the `heatmapMode` key; by the time SPEED comes back
 * around, the slot last held (tracksByTrip, HALO) has already evicted the (tracksByTrip, SPEED)
 * result computed just one tap earlier, even though `tracksByTrip` itself never changed — so *every*
 * re-entry into SPEED/ALTITUDE re-paid the full O(n) walk over every point of every trip (up to
 * ~200k), synchronously, blocking the UI/composition thread for a multi-frame (potentially
 * multi-second) freeze on *every single tap*.
 *
 * Two fixes, combined: (1) cache the computation by [tracksByTrip]'s identity alone, independent of
 * [active] mode, in state that survives across mode changes — entering the mode costs nothing extra
 * beyond the FIRST time for a given [tracksByTrip]; cycling through the other modes and back is then
 * free, matching the FAB's actual usage pattern. (2) run the heavy [compute] itself off the main
 * thread ([Dispatchers.Default]) inside a [LaunchedEffect] instead of synchronously in the
 * composable body, so entering the mode never blocks a frame even on the very first computation —
 * there is a brief window where the cache still shows the previous mode's leftover value until the
 * async compute lands, which the previous synchronous version didn't have, traded here for never
 * freezing the UI thread.
 *
 * LIVE-TICK THROTTLE (same underlying walk): [tracksByTrip] also gets a brand new identity on every
 * ~1s live GPS tick while recording ([GlobalMapViewModel.applySnapshot] merges the active trip's
 * growing points into a fresh map every time), so the cache-by-identity fix above would still re-pay
 * the SAME full O(n) walk over the WHOLE history once per second while a recording is in progress —
 * exactly the pattern [com.personaltrack.map.LiveGradientGate] throttles for the single-trip Record
 * screen. Telling "the history actually changed" (filter/trip added/removed — must recompute
 * immediately) apart from "only the active trip grew" (must throttle) needs a signal the merged
 * [tracksByTrip] map can't provide by itself, since both cases change its identity the same way —
 * [historicalDataVersion] is that signal, bumped by the ViewModel only on a genuine historical
 * reload. A live-tick-only identity change instead waits for [LIVE_GRADIENT_RECOMPUTE_MIN_INTERVAL_MS]
 * since the last recompute before paying the walk again, using whatever [tracksByTrip] has grown to
 * by then.
 */
@Composable
private fun <S, B> rememberSegmentCache(
    active: Boolean,
    tracksByTrip: Map<Long, List<TrackRenderer.TrackPoint>>,
    historicalDataVersion: Int,
    emptyBounds: B,
    compute: (Map<Long, List<TrackRenderer.TrackPoint>>) -> Pair<List<S>, B>,
): Pair<List<S>, B> {
    var cacheSourceTracks by remember { mutableStateOf<Map<Long, List<TrackRenderer.TrackPoint>>?>(null) }
    var cacheHistoricalVersion by remember { mutableStateOf<Int?>(null) }
    var cacheRecomputedAtMs by remember { mutableStateOf(0L) }
    var cacheSegments by remember { mutableStateOf<List<S>>(emptyList()) }
    var cacheBounds by remember { mutableStateOf(emptyBounds) }

    // A cheap `!==` identity check (mirrors the original synchronous version's own check) bumps this
    // counter, which is what LaunchedEffect actually keys on below — NOT `tracksByTrip` itself.
    // Keying directly on the map would make Compose's key-changed check call `Map.equals()` on every
    // recomposition just to decide whether to relaunch the effect: an O(n) structural walk over up
    // to ~200k points, on EVERY recomposition (not just a mode entry) — exactly the cost this whole
    // cache exists to avoid paying outside the throttle window.
    var recomputeTrigger by remember { mutableStateOf(0) }
    if (active && cacheSourceTracks !== tracksByTrip) {
        recomputeTrigger++
    }

    LaunchedEffect(active, recomputeTrigger) {
        if (!active || cacheSourceTracks === tracksByTrip) return@LaunchedEffect
        val historicalChanged = cacheHistoricalVersion != historicalDataVersion
        val liveTickThrottled =
            cacheSourceTracks != null && !historicalChanged &&
                System.currentTimeMillis() - cacheRecomputedAtMs < LIVE_GRADIENT_RECOMPUTE_MIN_INTERVAL_MS
        if (liveTickThrottled) return@LaunchedEffect
        val (freshSegments, freshBounds) = withContext(Dispatchers.Default) { compute(tracksByTrip) }
        cacheSegments = freshSegments
        cacheBounds = freshBounds
        cacheSourceTracks = tracksByTrip
        cacheHistoricalVersion = historicalDataVersion
        cacheRecomputedAtMs = System.currentTimeMillis()
    }

    return if (active) cacheSegments to cacheBounds else emptyList<S>() to emptyBounds
}

/** SPEED / ALTITUDE per-pair segments with the ramp bounds derived from them, shared by the map and the legend. */
internal class GlobalGradientData(
    val speedSegments: List<SpeedTrackCalculator.SpeedSegment>,
    val speedBounds: SpeedColorScale.Bounds,
    val altitudeSegments: List<AltitudeTrackCalculator.AltitudeSegment>,
    val altitudeBounds: AltitudeColorScale.Bounds?,
)

@Composable
internal fun rememberGlobalGradientData(uiState: GlobalMapUiState): GlobalGradientData {
    // Pure math (no MapLibre types): SPEED/ALTITUDE modes' per-pair segments and the legend/ramp
    // bounds derived from them (single source of truth shared with SpeedTrackRenderer/
    // AltitudeTrackRenderer's color expressions), always computed together so the map's ramp and
    // the legend can never disagree for even one frame. See [rememberSegmentCache]'s own doc for
    // the REGRESSION this cache-by-tracksByTrip-identity + LIVE-TICK THROTTLE scheme fixes (was
    // "SPEED is bugged / very slow to load" — a synchronous O(n) walk on every mode re-entry) —
    // both modes used to duplicate this whole cache near-identically; this is the single copy.
    val (speedSegments, speedBounds) =
        rememberSegmentCache<SpeedTrackCalculator.SpeedSegment, SpeedColorScale.Bounds>(
            active = uiState.heatmapMode == HeatmapMode.SPEED,
            tracksByTrip = uiState.tracksByTrip,
            historicalDataVersion = uiState.historicalDataVersion,
            emptyBounds = SpeedColorScale.bounds(emptyList()),
        ) { tracks ->
            val segments = SpeedTrackCalculator.speedSegments(tracks)
            segments to SpeedColorScale.bounds(segments.map { it.speedMps })
        }

    // Null (not a zero-span Bounds, unlike SPEED): distinguishes "ALTITUDE mode but no point
    // carries an altitude" from "a real, if narrow, altitude spread" — see the "No altitude
    // data" placard below, which reads this same value.
    val (altitudeSegments, altitudeBounds) =
        rememberSegmentCache<AltitudeTrackCalculator.AltitudeSegment, AltitudeColorScale.Bounds?>(
            active = uiState.heatmapMode == HeatmapMode.ALTITUDE,
            tracksByTrip = uiState.tracksByTrip,
            historicalDataVersion = uiState.historicalDataVersion,
            emptyBounds = null,
        ) { tracks ->
            val segments = AltitudeTrackCalculator.altitudeSegments(tracks)
            segments to AltitudeColorScale.bounds(segments.map { it.altitudeM })
        }
    return GlobalGradientData(speedSegments, speedBounds, altitudeSegments, altitudeBounds)
}
