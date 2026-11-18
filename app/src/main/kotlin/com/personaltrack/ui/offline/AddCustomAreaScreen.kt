package com.personaltrack.ui.offline

import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.personaltrack.R
import com.personaltrack.data.AppContainer
import com.personaltrack.data.settings.MapMode
import com.personaltrack.map.GeoBounds
import com.personaltrack.map.OfflineAreaManager
import com.personaltrack.map.OfflineContentSelection
import com.personaltrack.map.TrackMap
import org.maplibre.android.maps.MapLibreMap

internal const val CUSTOM_MIN_ZOOM = 0

/** Saves the drawn [GeoBounds] (four doubles) so an in-progress custom area survives configuration changes. */
private val GeoBoundsSaver: Saver<GeoBounds?, List<Double>> =
    Saver(
        save = { bounds -> bounds?.let { listOf(it.minLat, it.minLon, it.maxLat, it.maxLon) } ?: emptyList() },
        restore = { saved -> if (saved.size == 4) GeoBounds(saved[0], saved[1], saved[2], saved[3]) else null },
    )

/**
 * Custom-area picker (must-have #4): the user frames a live [TrackMap], the visible bounds and a
 * detail-level slider (z12-z16) drive a live [OfflineAreaManager.estimate], recomputed on every
 * camera-idle event and slider change.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddCustomAreaScreen(
    container: AppContainer,
    onBack: () -> Unit,
    onDownload: (name: String, bounds: GeoBounds, minZoom: Int, maxZoom: Int, selection: OfflineContentSelection) -> Unit,
) {
    val context = LocalContext.current
    // Display only: the picker's live preview follows the user's chosen base map mode, but the
    // actual offline download always uses liberty/dark (see OfflineMapsScreen/MapStyles' doc) — no
    // hillshade wiring here either, matching RecordScreen (see AGENTS.md/0.5.0 notes).
    val mapMode by container.settings.mapMode.collectAsStateWithLifecycle(initialValue = MapMode.STANDARD)
    var mapLibreMap by remember { mutableStateOf<MapLibreMap?>(null) }
    var visibleBounds by rememberSaveable(stateSaver = GeoBoundsSaver) { mutableStateOf<GeoBounds?>(null) }
    var maxZoom by rememberSaveable { mutableStateOf(OfflineAreaManager.CUSTOM_AREA_DEFAULT_MAX_ZOOM.toFloat()) }
    var areaName by rememberSaveable { mutableStateOf("") }
    var selection by rememberSaveable { mutableStateOf(OfflineContentSelection.BASE_MAP) }
    val isOnWifi by rememberIsOnWifi()

    CameraIdleBoundsEffect(mapLibreMap) { visibleBounds = it }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.offline_custom_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.offline_back))
                    }
                },
            )
        },
    ) { padding ->
        CustomAreaLayout(
            modifier = Modifier.padding(padding),
            mapMode = mapMode,
            onMapReady = { map ->
                mapLibreMap = map
                val region = map.projection.visibleRegion
                visibleBounds =
                    GeoBounds(
                        region.latLngBounds.latitudeSouth,
                        region.latLngBounds.longitudeWest,
                        region.latLngBounds.latitudeNorth,
                        region.latLngBounds.longitudeEast,
                    )
            },
            controls = { controlsModifier ->
                CustomAreaControls(
                    modifier = controlsModifier,
                    bounds = visibleBounds,
                    maxZoom = maxZoom,
                    onMaxZoomChange = { maxZoom = it },
                    areaName = areaName,
                    onAreaNameChange = { areaName = it },
                    selection = selection,
                    onSelectionChange = { selection = it },
                    notOnWifi = !isOnWifi,
                    onDownload = { bounds ->
                        val name = areaName.ifBlank { context.getString(R.string.offline_add_custom) }
                        onDownload(name, bounds, CUSTOM_MIN_ZOOM, maxZoom.toInt(), selection)
                    },
                )
            },
        )
    }
}
