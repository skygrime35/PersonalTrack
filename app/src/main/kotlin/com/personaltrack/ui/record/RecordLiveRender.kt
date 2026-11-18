package com.personaltrack.ui.record

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.personaltrack.data.settings.HeatmapMode
import com.personaltrack.map.AltitudeColorScale
import com.personaltrack.map.AltitudeTrackCalculator
import com.personaltrack.map.AltitudeTrackRenderer
import com.personaltrack.map.LiveGradientGate
import com.personaltrack.map.LiveRenderGate
import com.personaltrack.map.SpeedColorScale
import com.personaltrack.map.SpeedTrackCalculator
import com.personaltrack.map.SpeedTrackRenderer
import com.personaltrack.map.TrackRenderer
import com.personaltrack.map.toGradientSegment
import kotlinx.coroutines.delay
import org.maplibre.android.maps.Style

/** Throttle window for TRACES/CLASSIC/HALO's live point-set upload — also the longest a postponed
 *  draw can wait before [LiveRenderGate] replays it (see [LiveTrackRender.uploadLiveTrack]).
 *  Same cadence as [LiveGradientGate]'s own default, kept as an explicit local constant
 *  since that default is private to that class. */
private const val TRACK_RENDER_THROTTLE_MS = 5_000L

/**
 * What the last completed draw was rendered with. Kept as plain remember (NOT keyed on style) so a
 * map-mode-triggered style reload doesn't lose track of what's already rendered; the inputs that
 * force a full clear + re-add are a mode switch, an anchor flip, a hillshade presence flip, or the
 * SPEED/ALTITUDE ramp itself moving.
 */
internal class RenderMemo {
    var mode: HeatmapMode? = null
    var aboveRoads: Boolean? = null
    var hillshadeActive: Boolean? = null
}

/**
 * Gates SPEED/ALTITUDE's recompute+re-render while the trip is live-growing: recomputing the
 * full segment list (and re-running setGeoJson on up to PAIR_THRESHOLD mini-features) on
 * every single GPS fix would visibly stall the UI — see LiveGradientGate's doc. Recreated on
 * every style change: a fresh style has nothing rendered yet, so its ramp should always be
 * (re)computed rather than reused from a superseded style's gate.
 *
 * [track] is the same throttle for TRACES/CLASSIC/HALO's raw-point upload: re-serializing the full
 * trip FeatureCollection via setGeoJson on every accepted fix is just as costly as SPEED/ALTITUDE's
 * segment re-render once a trip runs into the thousands of points (Ultra precision = 1 fix/s). No
 * color ramp here, so the bare timing gate is enough. Keyed on style like the other two, so a
 * fresh/reloaded style has no window armed yet and always draws on its first tick.
 */
internal class LiveRenderGates(
    val speed: LiveGradientGate<SpeedTrackCalculator.SpeedSegment, SpeedColorScale.Bounds>,
    val altitude: LiveGradientGate<AltitudeTrackCalculator.AltitudeSegment, AltitudeColorScale.Bounds>,
    val track: LiveRenderGate<List<TrackRenderer.TrackPoint>>,
)

@Composable
internal fun rememberLiveRenderGates(style: Style?): LiveRenderGates {
    val speedGate: LiveGradientGate<SpeedTrackCalculator.SpeedSegment, SpeedColorScale.Bounds> =
        remember(style) {
            LiveGradientGate { pts ->
                val segments = SpeedTrackCalculator.speedSegments(mapOf(0L to pts))
                segments to SpeedColorScale.bounds(segments.map { it.speedMps })
            }
        }
    val altitudeGate: LiveGradientGate<AltitudeTrackCalculator.AltitudeSegment, AltitudeColorScale.Bounds> =
        remember(style) {
            LiveGradientGate { pts ->
                val segments = AltitudeTrackCalculator.altitudeSegments(mapOf(0L to pts))
                segments to AltitudeColorScale.bounds(segments.map { it.altitudeM })
            }
        }
    val liveTrackGate: LiveRenderGate<List<TrackRenderer.TrackPoint>> =
        remember(style) {
            LiveRenderGate<List<TrackRenderer.TrackPoint>>(
                TRACK_RENDER_THROTTLE_MS,
                drawsNothing = { it.size < 2 },
                reachMs = { it.lastOrNull()?.ts },
            )
        }
    return LiveRenderGates(speedGate, altitudeGate, liveTrackGate)
}

/**
 * One run of the live track render effect. The track render is an idempotent function of (loaded
 * style, points, mode, options): each of those is an effect key, so any change replays the draw and
 * nothing else can trigger one. Two invariants keep that true under cancellation — the effect
 * restarts on every sampled fix, so it is cancelled far more often than it completes:
 *   - the throttle only ever *postpones* a draw (LiveRenderGate.Decision.RenderAfter carries
 *     the window's remaining time, replayed at its end); it never drops one, and an upload
 *     with nothing to draw never arms the window in the first place — see LiveRenderGate's
 *     doc for why that one rule is what kept the live track invisible on a fresh screen;
 *   - the [memo] sentinels are committed only after the draw actually ran, so a
 *     cancellation between clear() and the draw can never record "already rendered" over an
 *     empty map: the next run simply clears and draws again.
 */
internal class LiveTrackRender(
    private val style: Style,
    private val state: RecordMapState,
    private val trackPoints: List<TrackRenderer.TrackPoint>,
    private val heatmapMode: HeatmapMode,
    private val tracesAboveRoads: Boolean,
    private val hillshadeActive: Boolean,
    private val gates: LiveRenderGates,
    private val memo: RenderMemo,
    private val onTripSourceDrawn: () -> Unit,
) {
    suspend fun render() {
        when (heatmapMode) {
            HeatmapMode.TRACES ->
                uploadLiveTrack {
                    TrackRenderer.updateTripTrack(
                        style,
                        trackPoints,
                        aboveRoads = tracesAboveRoads,
                        opacity = 0.25f,
                        widthDp = 3f,
                    )
                    onTripSourceDrawn()
                }
            HeatmapMode.CLASSIC ->
                uploadLiveTrack {
                    TrackRenderer.updateTripTrack(
                        style,
                        trackPoints,
                        aboveRoads = tracesAboveRoads,
                        accentColorHex = TrackRenderer.CLASSIC_COLOR,
                        opacity = 1f,
                    )
                    onTripSourceDrawn()
                }
            HeatmapMode.HALO ->
                uploadLiveTrack { TrackRenderer.updateHeatmapHalo(style, trackPoints, aboveRoads = tracesAboveRoads) }
            HeatmapMode.SPEED -> renderSpeed()
            HeatmapMode.ALTITUDE -> renderAltitude()
        }
    }

    // True when an input other than the points moved. Anchor, color ramp and mode are baked
    // into the layers at creation time, so those transitions need a full clear + rebuild —
    // and must bypass the throttle: the user just tapped the FAB or flipped a toggle.
    private fun rebuildNeeded(rampChanged: Boolean = false) =
        memo.mode != heatmapMode ||
            (memo.aboveRoads != null && memo.aboveRoads != tracesAboveRoads) ||
            (memo.hillshadeActive != null && memo.hillshadeActive != hillshadeActive) ||
            rampChanged

    private fun commitOptions() {
        memo.mode = heatmapMode
        memo.aboveRoads = tracesAboveRoads
        memo.hillshadeActive = hillshadeActive
    }

    // Waits out whatever is left of the throttle window, then reports whether a draw is due.
    // False only when this exact point list is already on screen. A newer fix landing during
    // the wait cancels and restarts the whole effect, which re-decides against the fresher
    // list — never a race, never a lost frame.
    private suspend fun renderDue(
        gate: LiveRenderGate<List<TrackRenderer.TrackPoint>>,
        force: Boolean,
    ): Boolean =
        when (val decision = gate.decide(trackPoints, System.currentTimeMillis(), force)) {
            LiveRenderGate.Decision.RenderNow -> true
            LiveRenderGate.Decision.UpToDate -> false
            is LiveRenderGate.Decision.RenderAfter -> {
                delay(decision.delayMs)
                true
            }
        }

    private suspend fun uploadLiveTrack(draw: () -> Unit) {
        val rebuild = rebuildNeeded()
        if (!renderDue(gates.track, force = rebuild)) return
        if (rebuild) TrackRenderer.clear(style)
        draw()
        gates.track.commit(trackPoints, System.currentTimeMillis())
        commitOptions()
    }

    private suspend fun renderSpeed() {
        if (!renderDue(gates.speed.timing, force = rebuildNeeded())) return
        val render = gates.speed.render(trackPoints, System.currentTimeMillis())
        if (rebuildNeeded(render.rampChanged)) TrackRenderer.clear(style)
        val bounds = render.boundsKey ?: SpeedColorScale.bounds(emptyList())
        SpeedTrackRenderer.updateSpeedTracks(style, render.segments, bounds, aboveRoads = tracesAboveRoads)
        state.speedBounds = bounds
        commitOptions()
    }

    private suspend fun renderAltitude() {
        if (!renderDue(gates.altitude.timing, force = rebuildNeeded())) return
        val render = gates.altitude.render(trackPoints, System.currentTimeMillis())
        if (rebuildNeeded(render.rampChanged)) TrackRenderer.clear(style)
        val bounds = render.boundsKey
        if (bounds != null) {
            AltitudeTrackRenderer.update(
                style,
                render.segments.map { it.toGradientSegment() },
                AltitudeColorScale.STOPS.map { stopSpec ->
                    val altitudeAtStop = bounds.minM + stopSpec.fraction * (bounds.maxM - bounds.minM)
                    altitudeAtStop.toFloat() to stopSpec.colorHex
                },
                bounds.minM,
                bounds.maxM,
                aboveRoads = tracesAboveRoads,
            )
        } else {
            AltitudeTrackRenderer.remove(style)
        }
        state.altitudeBounds = bounds
        commitOptions()
    }
}
