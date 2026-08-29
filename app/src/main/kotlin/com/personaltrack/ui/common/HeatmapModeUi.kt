package com.personaltrack.ui.common

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Landscape
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Timeline
import androidx.compose.material.icons.filled.Whatshot
import androidx.compose.material.icons.outlined.Whatshot
import androidx.compose.ui.graphics.vector.ImageVector
import com.personaltrack.R
import com.personaltrack.data.settings.HeatmapMode

// Cycle order and display resources for HeatmapMode, shared by every screen that exposes a
// "Display: <mode>" menu item (currently the global map) plus the view model backing it
// (GlobalMapViewModel) — kept in one place so the cycle order and its labels/hints/icons can never
// drift apart between call sites. Mirrors MapModeUi's shape.

/** The mode the FAB switches *to* on the next tap: TRACES -> CLASSIC -> HALO -> SPEED -> ALTITUDE -> TRACES. */
fun nextHeatmapMode(mode: HeatmapMode): HeatmapMode =
    when (mode) {
        HeatmapMode.TRACES -> HeatmapMode.CLASSIC
        HeatmapMode.CLASSIC -> HeatmapMode.HALO
        HeatmapMode.HALO -> HeatmapMode.SPEED
        HeatmapMode.SPEED -> HeatmapMode.ALTITUDE
        HeatmapMode.ALTITUDE -> HeatmapMode.TRACES
    }

fun heatmapModeLabelRes(mode: HeatmapMode): Int =
    when (mode) {
        HeatmapMode.TRACES -> R.string.global_map_mode_traces
        HeatmapMode.CLASSIC -> R.string.global_map_mode_classic
        HeatmapMode.HALO -> R.string.global_map_mode_halo
        HeatmapMode.SPEED -> R.string.global_map_mode_speed
        HeatmapMode.ALTITUDE -> R.string.global_map_mode_altitude
    }

fun heatmapModeHintRes(mode: HeatmapMode): Int =
    when (mode) {
        HeatmapMode.TRACES -> R.string.global_map_hint_mode_traces
        HeatmapMode.CLASSIC -> R.string.global_map_hint_mode_classic
        HeatmapMode.HALO -> R.string.global_map_hint_mode_halo
        HeatmapMode.SPEED -> R.string.global_map_hint_mode_speed
        HeatmapMode.ALTITUDE -> R.string.global_map_hint_mode_altitude
    }

fun heatmapModeIcon(mode: HeatmapMode): ImageVector =
    when (mode) {
        HeatmapMode.TRACES -> Icons.Outlined.Whatshot
        HeatmapMode.CLASSIC -> Icons.Filled.Timeline
        HeatmapMode.HALO -> Icons.Filled.Whatshot
        HeatmapMode.SPEED -> Icons.Filled.Speed
        HeatmapMode.ALTITUDE -> Icons.Filled.Landscape
    }
