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
import com.personaltrack.data.settings.MapMode
import com.personaltrack.ui.theme.LocalAppDarkTheme
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapLibreMapOptions
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style

// MapLibre's default (20°) demands near-perfectly horizontal fingers for a two-finger tilt; 45°
// gives the forgiving margin of a Google Maps-style tilt gesture without eating into the angular
// range rotate/scale gestures rely on.
private const val SHOVE_MAX_ANGLE_DEGREES = 45f

/**
 * MapLibre map surface wrapping [MapView] via [AndroidView], wired to a base-map style resolved by
 * [MapStyles.forModeAndTheme] ([mapMode] × theme) and to the host [androidx.lifecycle.Lifecycle] so
 * the native renderer starts and stops in step with the composable's own lifecycle (Compose does not
 * otherwise drive `MapView.onStart`/`onResume`/etc. — [MapView] is a classic Android view, not a
 * MapLibre-Compose primitive, which does not ship in the 13.x artifact used here).
 *
 * [onMapReady] fires once the style has finished loading, exposing both the [MapLibreMap] and the
 * loaded [Style] so callers (record/history/global-map screens) can hand them to [TrackRenderer]
 * without this composable needing to know what gets drawn.
 *
 * [onStyleLoading] fires synchronously right before a (re)load starts — including every reload
 * triggered by [mapMode]/[darkTheme] changing the resolved [styleUrl], not just the first one.
 * MapLibre invalidates the *previous* [Style] object the instant a new one starts loading (any
 * mutating call on it past that point throws `IllegalStateException("...newer style is
 * loading/has loaded")`), which lands well before [onMapReady] delivers the new instance. A caller
 * that stashes [Style] in its own state (every screen using this composable to draw tracks) MUST
 * null that state out here, so its own effects bail out (`style ?: return@...`) instead of racing
 * to mutate the now-dead object — see the SATELLITE/MINIMAL mode-cycling crash this was written to
 * fix (0.5.0): switching base-map mode reloads the style far more often than a rare theme flip
 * used to, which is what turned this from a latent race into a routine crash.
 *
 * On-map attribution is on: MapLibre's compact "i" button lists the credits each loaded source declares
 * (OpenFreeMap/OpenMapTiles/OSM from the OpenFreeMap styles, Esri in SATELLITE, Géoplateforme in IGN,
 * Mapzen/Tilezen when the hillshade source is added), so the text follows the active style and mode. The
 * MapLibre logo stays off. Settings > About repeats the full credits.
 *
 * Two-finger tilt/rotate stay available on every map; the 3D toggle only drives hillshade +
 * default camera pitch (TERRAIN mode adds the same hillshade at a flat camera — see call sites).
 *
 * [onMapViewReady] fires once, right when the underlying [MapView] is created (from
 * [AndroidView]'s `factory`, which Compose only ever invokes a single time per call site) — for
 * callers that need the raw view itself rather than [MapLibreMap]/[Style], e.g.
 * [com.personaltrack.ui.common.WaypointRelocateDialog]'s pin-drag [android.view.View.OnTouchListener].
 *
 * [textureMode] switches the underlying [MapView] to `TextureView` rendering
 * ([MapLibreMapOptions.textureMode]) instead of the default `SurfaceView`. Leave it `false` for every
 * normal, always-on-screen map: `SurfaceView` is cheaper. Set it `true` only for a map hosted inside an
 * Android [androidx.compose.ui.window.Dialog] window — a `SurfaceView`'s separate compositor layer
 * renders black behind a dialog's own window there, which `TextureView` avoids.
 */
@Composable
fun TrackMap(
    modifier: Modifier = Modifier,
    darkTheme: Boolean = LocalAppDarkTheme.current,
    mapMode: MapMode = MapMode.STANDARD,
    textureMode: Boolean = false,
    onStyleLoading: () -> Unit = {},
    onMapReady: (MapLibreMap, Style) -> Unit = { _, _ -> },
    onMapViewReady: (MapView) -> Unit = {},
) {
    val context = LocalContext.current
    val styleUrl = MapStyles.forModeAndTheme(mapMode, darkTheme)

    val mapView =
        remember {
            MapLibreInit.ensure(context)
            MapView(context, MapLibreMapOptions.createFromAttributes(context).textureMode(textureMode))
        }

    MapViewLifecycleEffect(mapView)

    DisposableEffect(styleUrl) {
        onStyleLoading()
        mapView.getMapAsync { map ->
            map.uiSettings.isAttributionEnabled = true
            map.uiSettings.isLogoEnabled = false
            map.gesturesManager.shoveGestureDetector.maxShoveAngle = SHOVE_MAX_ANGLE_DEGREES
            map.setStyle(styleUrl) { style ->
                // Only STANDARD/TERRAIN share the liberty/dark styles this lightening was built for;
                // SATELLITE (near-black background by design) and MINIMAL (positron, already light in
                // both themes) must not be touched.
                if (darkTheme && (mapMode == MapMode.STANDARD || mapMode == MapMode.TERRAIN)) {
                    DarkStyleLightener.apply(style)
                }
                onMapReady(map, style)
            }
        }
        onDispose { }
    }

    AndroidView(
        modifier = modifier.fillMaxSize(),
        factory = {
            onMapViewReady(mapView)
            mapView
        },
    )
}

/** Drives [mapView]'s lifecycle from the host lifecycle and forwards the system memory-trim callbacks to it. */
@Composable
private fun MapViewLifecycleEffect(mapView: MapView) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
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
                // Deliberate no-op: MapLibre's MapView has no configuration hook to forward
                // (Compose remeasures the AndroidView on size changes), unlike the memory
                // callbacks below which the native engine does need.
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
}
