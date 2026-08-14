package com.personaltrack.ui.common

import com.personaltrack.R
import com.personaltrack.data.settings.MapMode

// Cycle order and display resources for MapMode, shared by every screen that exposes a
// "Map: <mode>" menu item (currently the global map and trip detail) plus the view models backing
// them (GlobalMapViewModel, HistoryViewModel) — kept in one place so the cycle order and its
// labels/hints can never drift apart between call sites.

/** The mode the menu item switches *to* on the next tap: STANDARD -> TERRAIN -> SATELLITE -> IGN -> MINIMAL -> STANDARD. */
fun nextMapMode(mode: MapMode): MapMode =
    when (mode) {
        MapMode.STANDARD -> MapMode.TERRAIN
        MapMode.TERRAIN -> MapMode.SATELLITE
        MapMode.SATELLITE -> MapMode.IGN
        MapMode.IGN -> MapMode.MINIMAL
        MapMode.MINIMAL -> MapMode.STANDARD
    }

fun mapModeLabelRes(mode: MapMode): Int =
    when (mode) {
        MapMode.STANDARD -> R.string.global_map_mapmode_standard
        MapMode.TERRAIN -> R.string.global_map_mapmode_terrain
        MapMode.SATELLITE -> R.string.global_map_mapmode_satellite
        MapMode.IGN -> R.string.global_map_mapmode_ign
        MapMode.MINIMAL -> R.string.global_map_mapmode_minimal
    }

fun mapModeHintRes(mode: MapMode): Int =
    when (mode) {
        MapMode.STANDARD -> R.string.global_map_hint_mapmode_standard
        MapMode.TERRAIN -> R.string.global_map_hint_mapmode_terrain
        MapMode.SATELLITE -> R.string.global_map_hint_mapmode_satellite
        MapMode.IGN -> R.string.global_map_hint_mapmode_ign
        MapMode.MINIMAL -> R.string.global_map_hint_mapmode_minimal
    }
