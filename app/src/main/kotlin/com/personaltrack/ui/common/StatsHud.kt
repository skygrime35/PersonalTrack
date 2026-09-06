package com.personaltrack.ui.common

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.personaltrack.R
import com.personaltrack.core.HudMetric
import com.personaltrack.stats.TripSummary
import com.personaltrack.stats.format

/** Corner radius shared by the [Surface] background and its click-ripple clip, kept as one value so
 *  the ripple never bleeds past the rounded background. */
private val HUD_SHAPE = RoundedCornerShape(16.dp)

/**
 * Compact live-stats frame shown while recording, on both `RecordScreen` and `GlobalMapScreen`
 * (top-start, mirroring the bottom control row's own [MAP_CONTROL_HEIGHT]): one label/value cell
 * per entry of [metrics] — the owner's pick, in [HudMetric] order, from Settings > Personalization
 * (see [com.personaltrack.data.settings.SettingsRepository.hudMetrics]) — tapping the frame opens
 * the Stats "Session" card for the trip [onClick] is wired to. Renders nothing when [metrics] is
 * empty, matching the Personalization screen allowing every metric to be unchecked.
 *
 * [autoPaused] controls the small [RecordingIndicatorDot] this frame carries: `null` hides it
 * entirely (no recording currently feeds this HUD — e.g. GlobalMapScreen showing a purely
 * historical aggregate), a non-null value shows it, blinking red while actively recording or a
 * fixed outline-colored dot while [autoPaused] holds point storage. Neither state has visible text
 * (moved to [contentDescription] instead) — the dot alone carries recording status, same
 * convention as `RecordScreen`'s `TripNameButton`.
 */
@Composable
fun StatsHud(
    summary: TripSummary,
    metrics: List<HudMetric>,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    autoPaused: Boolean? = null,
) {
    if (metrics.isEmpty()) return

    val fmt = rememberMeasureFormatter()
    // Label resolution (which resource id each metric maps to) only depends on the owner's chosen
    // metric list, not on the live summary — cached separately from the per-tick value formatting
    // below, which must re-run on every recomposition (summary changes on every fix while recording).
    val labelRes = remember(metrics) { metrics.map(::hudMetricShortLabelRes) }
    // zip/forEach on a List are inline, so these @Composable calls (stringResource) are allowed
    // inside the lambda — the closure is inlined into this composable's own body, not a separate one.
    val cells = metrics.zip(labelRes) { metric, res -> stringResource(res) to summary.format(metric, fmt) }
    val statsDescription = stringResource(R.string.hud_content_description, cells.joinToString(", ") { (label, value) -> "$label $value" })
    // The dot itself carries no text, so its state is spoken here instead — same strings
    // TripNameButton's own contentDescription already uses for the identical state.
    val recordingStatusText =
        autoPaused?.let { stringResource(if (it) R.string.record_paused_indicator else R.string.record_recording_indicator) }
    val description = recordingStatusText?.let { "$statsDescription $it." } ?: statsDescription

    Surface(
        modifier =
            modifier
                .height(MAP_CONTROL_HEIGHT)
                .clip(HUD_SHAPE)
                .clickable(onClick = onClick)
                .semantics(mergeDescendants = true) { contentDescription = description },
        shape = HUD_SHAPE,
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f),
        shadowElevation = 4.dp,
    ) {
        Row(
            // horizontalScroll: metrics is owner-picked and unbounded in count, so a wide selection
            // on a narrow phone scrolls instead of overflowing the screen edge (see the doc above).
            modifier = Modifier.fillMaxHeight().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            cells.forEach { (label, value) ->
                Column {
                    Text(label, style = MaterialTheme.typography.labelSmall, maxLines = 1)
                    Text(value, style = MaterialTheme.typography.labelLarge, maxLines = 1)
                }
            }
            if (autoPaused != null) {
                RecordingIndicatorDot(autoPaused = autoPaused)
            }
        }
    }
}

/** Short label shown above each metric's value in [StatsHud] — see `strings_hud.xml`. */
fun hudMetricShortLabelRes(metric: HudMetric): Int =
    when (metric) {
        HudMetric.DURATION -> R.string.hud_metric_duration
        HudMetric.DISTANCE -> R.string.hud_metric_distance
        HudMetric.MOVING_TIME -> R.string.hud_metric_moving_time
        HudMetric.AVG_SPEED -> R.string.hud_metric_avg_speed
        HudMetric.TOP_SPEED -> R.string.hud_metric_top_speed
        HudMetric.ALT_MIN -> R.string.hud_metric_alt_min
        HudMetric.ALT_MAX -> R.string.hud_metric_alt_max
        HudMetric.ASCENT -> R.string.hud_metric_ascent
        HudMetric.DESCENT -> R.string.hud_metric_descent
        HudMetric.POINTS -> R.string.hud_metric_points
    }
