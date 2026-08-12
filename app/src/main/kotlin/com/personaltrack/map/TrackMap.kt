package com.personaltrack.map

import android.content.ComponentCallbacks2
import android.content.res.Configuration
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.personaltrack.ui.theme.LocalAppDarkTheme
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style

// MapLibre's default (20°) demands near-perfectly horizontal fingers for a two-finger tilt; 45°
// gives the forgiving margin of a Google Maps-style tilt gesture without eating into the angular
// range rotate/scale gestures rely on.
private const val SHOVE_MAX_ANGLE_DEGREES = 45f

/**
 * MapLibre map surface wrapping [MapView] via [AndroidView], wired to the light/dark OpenFreeMap
 * style ([MapStyles]) and to the host [androidx.lifecycle.Lifecycle] so the native renderer starts
 * and stops in step with the composable's own lifecycle (Compose does not otherwise drive
 * `MapView.onStart`/`onResume`/etc. — [MapView] is a classic Android view, not a MapLibre-Compose
 * primitive, which does not ship in the 13.x artifact used here).
 *
 * [onMapReady] fires once the style has finished loading, exposing both the [MapLibreMap] and the
 * loaded [Style] so callers (record/history/global-map screens) can hand them to [TrackRenderer]
 * without this composable needing to know what gets drawn.
 *
 * On-map attribution is off: OSM/ODbL (and Mapzen/Tilezen terrain) credit is centralized in
 * Settings > About instead — an owner's-choice for this personal, non-distributed app; see
 * AGENTS.md before reusing this composable in a context that ships to other users.
 */
@Composable
fun TrackMap(
    modifier: Modifier = Modifier,
    darkTheme: Boolean = LocalAppDarkTheme.current,
    gestures3d: Boolean? = null,
    onMapReady: (MapLibreMap, Style) -> Unit = { _, _ -> },
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val styleUrl = MapStyles.forTheme(darkTheme)

    val mapView =
        remember {
            MapLibreInit.ensure(context)
            MapView(context)
        }

    DisposableEffect(lifecycleOwner, mapView) {
        val observer =
            LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_CREATE -> mapView.onCreate(null)
                    Lifecycle.Event.ON_START -> mapView.onStart()
                    Lifecycle.Event.ON_RESUME -> mapView.onResume()
                    Lifecycle.Event.ON_PAUSE -> mapView.onPause()
                    Lifecycle.Event.ON_STOP -> mapView.onStop()
                    Lifecycle.Event.ON_DESTROY -> mapView.onDestroy()
                    else -> Unit
                }
            }
        lifecycleOwner.lifecycle.addObserver(observer)

        val componentCallbacks =
            object : ComponentCallbacks2 {
                override fun onConfigurationChanged(newConfig: Configuration) = Unit

                override fun onLowMemory() {
                    mapView.onLowMemory()
                }

                override fun onTrimMemory(level: Int) {
                    if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) mapView.onLowMemory()
                }
            }
        context.applicationContext.registerComponentCallbacks(componentCallbacks)

        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            context.applicationContext.unregisterComponentCallbacks(componentCallbacks)
        }
    }

    DisposableEffect(styleUrl) {
        mapView.getMapAsync { map ->
            map.uiSettings.isAttributionEnabled = false
            map.uiSettings.isLogoEnabled = false
            map.gesturesManager.shoveGestureDetector.maxShoveAngle = SHOVE_MAX_ANGLE_DEGREES
            map.setStyle(styleUrl) { style ->
                if (darkTheme) DarkStyleLightener.apply(style)
                onMapReady(map, style)
            }
        }
        onDispose { }
    }

    // Deliberately its own DisposableEffect, keyed only on gestures3d — not folded into the style
    // effect above, whose key list must never include it: adding it there would reload the whole
    // style (and every layer this composable's caller drew on it) on each 3D toggle.
    DisposableEffect(gestures3d) {
        if (gestures3d != null) {
            mapView.getMapAsync { map ->
                map.uiSettings.setTiltGesturesEnabled(gestures3d)
                map.uiSettings.setRotateGesturesEnabled(gestures3d)
            }
        }
        onDispose { }
    }

    AndroidView(
        modifier = modifier.fillMaxSize(),
        factory = { mapView },
    )
}
