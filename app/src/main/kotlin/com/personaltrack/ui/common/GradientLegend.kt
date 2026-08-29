package com.personaltrack.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.personaltrack.map.AltitudeColorScale
import com.personaltrack.map.SpeedColorScale
import com.personaltrack.ui.theme.hexToComposeColor

/** Shared bar width for every gradient legend (SPEED, ALTITUDE, ...) — kept pixel-identical across modes. */
private val LEGEND_WIDTH = 172.dp

/**
 * Generic "gradient bar + min/mid/max labels" legend, extracted from the SPEED-only private
 * composable that used to live in GlobalMapScreen so every gradient heatmap mode (SPEED,
 * ALTITUDE, ...) shares one pixel-identical rendering — only the colors and label text differ per
 * mode. See [SpeedLegend]/[AltitudeLegend] for the per-mode facades that build [colors]/labels from
 * their own color scale.
 */
@Composable
fun GradientLegend(
    colors: List<Color>,
    minLabel: String,
    midLabel: String,
    maxLabel: String,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.height(MAP_CONTROL_HEIGHT),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.9f),
        shape = MaterialTheme.shapes.medium,
    ) {
        // Content is vertically centered within the fixed MAP_CONTROL_HEIGHT so the legend lines up
        // with the FAB column/RecordingActions button sharing this same bottom control row.
        Column(
            modifier = Modifier.fillMaxHeight().padding(horizontal = 8.dp),
            verticalArrangement = Arrangement.Center,
        ) {
            Box(
                modifier =
                    Modifier
                        .width(LEGEND_WIDTH)
                        .height(8.dp)
                        .background(Brush.horizontalGradient(colors), shape = MaterialTheme.shapes.small),
            )
            Row(
                modifier = Modifier.width(LEGEND_WIDTH).padding(top = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                // Compact integer labels: three full-precision strings ("12.4 km/h") overlap on a
                // bar this narrow.
                Text(minLabel, style = MaterialTheme.typography.labelSmall)
                Text(midLabel, style = MaterialTheme.typography.labelSmall)
                Text(maxLabel, style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

/**
 * SPEED mode's on-screen legend: a gradient bar plus min/mid/max labels, built from the exact same
 * [SpeedColorScale.STOPS]/[bounds] the MapLibre ramp uses (see `SpeedTrackRenderer`) — a color on
 * the map always matches the same speed range shown here. Pixel-identical to the legend prior to
 * its extraction into [GradientLegend].
 */
@Composable
fun SpeedLegend(
    bounds: SpeedColorScale.Bounds,
    modifier: Modifier = Modifier,
    // Mirrors SettingsRepository.legendShowUnits (default true): false drops "km/h"/"mph" from the
    // max label, matching AltitudeLegend's own showUnits below.
    showUnits: Boolean = true,
) {
    val fmt = rememberMeasureFormatter()
    val gradientColors = remember { SpeedColorScale.STOPS.map { it.colorHex.hexToComposeColor() } }
    GradientLegend(
        colors = gradientColors,
        minLabel = fmt.compactSpeed(bounds.minMps),
        midLabel = fmt.compactSpeed((bounds.minMps + bounds.maxMps) / 2.0),
        maxLabel = if (showUnits) "${fmt.compactSpeed(bounds.maxMps)} ${fmt.speedUnit()}" else fmt.compactSpeed(bounds.maxMps),
        modifier = modifier,
    )
}

/**
 * ALTITUDE mode's on-screen legend: a gradient bar plus min/mid/max labels, built from the exact
 * same [AltitudeColorScale.STOPS]/[bounds] the MapLibre ramp uses (see `AltitudeTrackRenderer`).
 * Labels are compact whole meters; the unit ("m") is shown only on the max label — e.g.
 * "400 | 800 | 1200 m" — mirroring [SpeedLegend]'s "km/h only on the max" convention.
 */
@Composable
fun AltitudeLegend(
    bounds: AltitudeColorScale.Bounds,
    modifier: Modifier = Modifier,
    // See SpeedLegend's own showUnits doc — same SettingsRepository.legendShowUnits switch.
    showUnits: Boolean = true,
) {
    val fmt = rememberMeasureFormatter()
    val gradientColors = remember { AltitudeColorScale.STOPS.map { it.colorHex.hexToComposeColor() } }
    GradientLegend(
        colors = gradientColors,
        minLabel = fmt.compactElevation(bounds.minM),
        midLabel = fmt.compactElevation((bounds.minM + bounds.maxM) / 2.0),
        maxLabel = if (showUnits) "${fmt.compactElevation(bounds.maxM)} ${fmt.elevationUnit()}" else fmt.compactElevation(bounds.maxM),
        modifier = modifier,
    )
}
