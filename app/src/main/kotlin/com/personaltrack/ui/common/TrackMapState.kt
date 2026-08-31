package com.personaltrack.ui.common

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style

/**
 * Shared `map`/`style` holder behind [com.personaltrack.map.TrackMap]'s `onStyleLoading`/
 * `onMapReady` pair. TripDetailScreen, MergePreviewScreen and GlobalMapScreen each used to repeat
 * their own `mutableStateOf<MapLibreMap?>` + `mutableStateOf<Style?>` + two-lambda wiring; this is
 * the single copy. [onStyleLoading] nulls [style] out — see [com.personaltrack.map.TrackMap]'s own
 * doc for why every effect reading it must stay `style ?: return@...` guarded, since a mode/theme
 * switch invalidates the previous [Style] instance before [onMapReady] delivers the new one.
 */
class TrackMapState internal constructor() {
    var map: MapLibreMap? by mutableStateOf(null)
        private set

    var style: Style? by mutableStateOf(null)
        private set

    val onStyleLoading: () -> Unit = { style = null }

    val onMapReady: (MapLibreMap, Style) -> Unit = { newMap, newStyle ->
        map = newMap
        style = newStyle
    }
}

/** Remembers one [TrackMapState] for the composable's lifetime — see its own doc. */
@Composable
fun rememberTrackMapState(): TrackMapState = remember { TrackMapState() }
