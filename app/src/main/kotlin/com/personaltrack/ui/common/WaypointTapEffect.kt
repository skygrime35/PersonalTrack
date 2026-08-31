package com.personaltrack.ui.common

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import com.personaltrack.ui.map.WaypointTap
import org.maplibre.android.maps.MapLibreMap

/**
 * [androidx.compose.runtime.saveable.rememberSaveable] has no built-in [Saver] for a nullable
 * [List]; null stands for "no waypoint tapped" (as opposed to an empty selection) —
 * [rememberWaypointTapEffect]'s callers only ever set a non-empty list, so the null <-> empty-list
 * round trip is safe. Shared by every screen using [rememberWaypointTapEffect] (TripDetailScreen,
 * GlobalMapScreen) — replaces two near-identical private copies each of them used to keep.
 * `ui/record/RecordScreen.kt` keeps its own separate, out-of-scope copy.
 */
val WaypointSelectionSaver: Saver<List<Long>?, Any> =
    listSaver(
        save = { it ?: emptyList() },
        restore = { if (it.isEmpty()) null else it },
    )

/**
 * Waypoint tap-to-open listener shared by TripDetailScreen and GlobalMapScreen: installs a
 * [MapLibreMap.OnMapClickListener] that resolves the id(s) of whichever waypoint marker(s) sit
 * under the tap (see [WaypointTap.findWaypointIds]) and hands them to [onTap] when non-empty.
 *
 * A [DisposableEffect] keyed on [map] alone (not [enabled]/[onTap]) on purpose: `onMapReady` refires
 * on every style reload (mode/theme switch), which would stack duplicate click listeners if this
 * effect also re-ran on every [enabled]/[onTap] change. The latest [enabled]/[onTap] are read via
 * [rememberUpdatedState] instead, so those can change freely across recompositions without
 * rebinding the listener.
 *
 * [enabled] gates the whole listener — GlobalMapScreen only reacts while its waypoints toggle is
 * on; defaults to always-on, matching TripDetailScreen, where waypoints have no visibility toggle.
 */
@Composable
fun rememberWaypointTapEffect(
    map: MapLibreMap?,
    tapTolerancePx: Float,
    enabled: () -> Boolean = { true },
    onTap: (List<Long>) -> Unit,
) {
    val currentEnabled = rememberUpdatedState(enabled)
    val currentOnTap = rememberUpdatedState(onTap)
    DisposableEffect(map) {
        val currentMap = map ?: return@DisposableEffect onDispose {}
        val listener =
            MapLibreMap.OnMapClickListener { latLng ->
                if (!currentEnabled.value()) return@OnMapClickListener false
                val ids = WaypointTap.findWaypointIds(currentMap, latLng, tapTolerancePx)
                if (ids.isNotEmpty()) {
                    currentOnTap.value(ids)
                    true
                } else {
                    false
                }
            }
        currentMap.addOnMapClickListener(listener)
        onDispose { currentMap.removeOnMapClickListener(listener) }
    }
}
