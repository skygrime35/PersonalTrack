package com.personaltrack.ui.common

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style

/**
 * Shared map/style holder behind [com.personaltrack.map.TrackMap]'s `onStyleLoading`/`onMapReady`
 * pair. TripDetailScreen, MergePreviewScreen and GlobalMapScreen each used to repeat their own
 * `mutableStateOf<MapLibreMap?>` + `mutableStateOf<Style?>` + two-lambda wiring; this is the single
 * copy.
 *
 * Both handles are exposed as [State] and MUST be bound with `by`
 * (`val style by trackMapState.styleState`), never copied into a plain `val` with `=` — which is
 * why no plain `Style?`/`MapLibreMap?` property exists here. A `by` binding makes every lambda
 * capture the [State] object, so an effect body reads the value at the moment it *runs*; an `=`
 * binding freezes the composition-time value inside the lambda. That distinction is the 0.17.2
 * regression: the screens' `style ?: return@...` guards kept seeing a captured, already-superseded
 * [Style] instead of the nulled-out state, and a map-mode switch crashed with
 * `IllegalStateException: Calling removeLayer when a newer style is loading/has loaded`.
 *
 * [styleState] additionally hides a [Style] MapLibre has already superseded: [Style.isFullyLoaded]
 * reads the very flag [Style]'s internal `validateState` throws on (see
 * [com.personaltrack.map.DirectionRenderer]'s doc). [onStyleLoading]'s null-out alone cannot close
 * that window — it flips a state Compose only observes on its own schedule, while `setStyle()`
 * invalidates the old instance synchronously — so the two together are what make a
 * `style ?: return@...` guard mean "still the live style" rather than merely "not yet replaced".
 */
class TrackMapState internal constructor() {
    private val currentMap = mutableStateOf<MapLibreMap?>(null)
    private val currentStyle = mutableStateOf<Style?>(null)

    /** The map, or null until the first style load completes. Bind with `by` — see the class doc. */
    val mapState: State<MapLibreMap?> = currentMap

    /** The live style, or null while one is (re)loading and once MapLibre has superseded it. */
    val styleState: State<Style?> =
        object : State<Style?> {
            override val value: Style?
                get() = currentStyle.value?.takeIf { it.isFullyLoaded }
        }

    val onStyleLoading: () -> Unit = { currentStyle.value = null }

    val onMapReady: (MapLibreMap, Style) -> Unit = { newMap, newStyle ->
        currentMap.value = newMap
        currentStyle.value = newStyle
    }
}

/** Remembers one [TrackMapState] for the composable's lifetime — see its own doc. */
@Composable
fun rememberTrackMapState(): TrackMapState = remember { TrackMapState() }
