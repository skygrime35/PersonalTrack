package com.personaltrack.ui.offline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.personaltrack.R
import com.personaltrack.data.AppContainer
import com.personaltrack.data.settings.MapMode
import com.personaltrack.map.GeoBounds
import com.personaltrack.map.OfflineAreaManager
import com.personaltrack.map.OfflineContentSelection
import com.personaltrack.map.TileEstimate
import com.personaltrack.map.TrackMap
import com.personaltrack.map.dem.DemSpec
import com.personaltrack.map.includesBaseMap
import com.personaltrack.map.includesTerrain
import com.personaltrack.ui.common.rememberAppLocale
import org.maplibre.android.maps.MapLibreMap

private const val CUSTOM_MIN_ZOOM = 0
private const val CUSTOM_MAX_ZOOM_FLOOR = 12
private const val CUSTOM_MAX_ZOOM_CEILING = 16

/** Floor below which the interactive map (drag-to-draw) must never be squeezed — landscape/IME safety. */
private val CustomAreaMapMinHeight = 200.dp

/** Floor for the scrollable controls card when the map floor + controls no longer both fit (extreme IME case). */
private val CustomAreaControlsMinHeight = 120.dp

/** Width of the side controls pane in the landscape (side-by-side) layout. */
private val CustomAreaControlsPaneWidth = 340.dp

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

    DisposableEffect(mapLibreMap) {
        val map = mapLibreMap
        val listener =
            MapLibreMap.OnCameraIdleListener {
                val region = map?.projection?.visibleRegion ?: return@OnCameraIdleListener
                visibleBounds =
                    GeoBounds(
                        minLat = region.latLngBounds.latitudeSouth,
                        minLon = region.latLngBounds.longitudeWest,
                        maxLat = region.latLngBounds.latitudeNorth,
                        maxLon = region.latLngBounds.longitudeEast,
                    )
            }
        map?.addOnCameraIdleListener(listener)
        onDispose { map?.removeOnCameraIdleListener(listener) }
    }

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
        // Adaptive split, decided by aspect ratio: stacking map-over-controls only works when the
        // height can hold both (portrait). A landscape phone's content area (~240dp high) cannot
        // fit the map's 200dp floor plus usable controls — no stacked floor/cap arithmetic can
        // (E2E-measured: the map ended up squeezed to ~71dp), because heightIn(min) can never
        // exceed the max constraint a weighted slot hands down. So landscape goes side-by-side:
        // map full-height on the left, a fixed-width scrollable controls pane on the right.
        BoxWithConstraints(Modifier.padding(padding).fillMaxSize().imePadding()) {
            val mapBox: @Composable (Modifier) -> Unit = { mapModifier ->
                Box(mapModifier) {
                    TrackMap(
                        modifier = Modifier.fillMaxSize(),
                        mapMode = mapMode,
                        onMapReady = { map, _ ->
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
                    )
                }
            }
            val controls: @Composable (Modifier) -> Unit = { controlsModifier ->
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
            }
            if (maxWidth >= maxHeight) {
                Row(Modifier.fillMaxSize()) {
                    mapBox(Modifier.weight(1f).fillMaxHeight())
                    controls(Modifier.width(CustomAreaControlsPaneWidth).fillMaxHeight())
                }
            } else {
                // Portrait stack. The controls card is capped, not the map: unweighted children are
                // measured before weighted ones, so an uncapped scrollable card would absorb the
                // full height and starve the weighted map (heightIn(min) cannot exceed an incoming
                // max constraint of 0). Portrait content sits far below the cap — pixel-identical.
                val controlsMaxHeight = (maxHeight - CustomAreaMapMinHeight).coerceAtLeast(CustomAreaControlsMinHeight)
                Column(Modifier.fillMaxSize()) {
                    mapBox(Modifier.fillMaxWidth().weight(1f).heightIn(min = CustomAreaMapMinHeight))
                    controls(Modifier.heightIn(max = controlsMaxHeight))
                }
            }
        }
    }
}

@Composable
private fun CustomAreaControls(
    modifier: Modifier = Modifier,
    bounds: GeoBounds?,
    maxZoom: Float,
    onMaxZoomChange: (Float) -> Unit,
    areaName: String,
    onAreaNameChange: (String) -> Unit,
    selection: OfflineContentSelection,
    onSelectionChange: (OfflineContentSelection) -> Unit,
    notOnWifi: Boolean,
    onDownload: (GeoBounds) -> Unit,
) {
    val includeBase = selection.includesBaseMap
    val includeTerrain = selection.includesTerrain
    val baseEstimate = remember(bounds, maxZoom) { bounds?.let { OfflineAreaManager.estimate(it, CUSTOM_MIN_ZOOM, maxZoom.toInt()) } }
    val terrainEstimate = remember(bounds, maxZoom) { bounds?.let { DemSpec.estimate(it, maxZoom.toInt()) } }
    val locale = rememberAppLocale()

    val baseOk = !includeBase || baseEstimate is TileEstimate.Ok
    val terrainOk = !includeTerrain || terrainEstimate is TileEstimate.Ok

    Card(modifier.padding(16.dp).fillMaxWidth()) {
        Column(Modifier.padding(16.dp).verticalScroll(rememberScrollState())) {
            Text(stringResource(R.string.offline_custom_instructions), style = MaterialTheme.typography.bodyMedium)

            OutlinedTextField(
                value = areaName,
                onValueChange = onAreaNameChange,
                label = { Text(stringResource(R.string.offline_custom_name_label)) },
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                singleLine = true,
            )

            OfflineContentSelector(
                selection = selection,
                onSelectionChange = onSelectionChange,
                modifier = Modifier.padding(top = 12.dp),
            )

            val detailLabel = stringResource(R.string.offline_custom_detail_label, maxZoom.toInt())
            Text(
                detailLabel,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(top = 12.dp),
            )
            Slider(
                value = maxZoom,
                onValueChange = onMaxZoomChange,
                valueRange = CUSTOM_MAX_ZOOM_FLOOR.toFloat()..CUSTOM_MAX_ZOOM_CEILING.toFloat(),
                steps = CUSTOM_MAX_ZOOM_CEILING - CUSTOM_MAX_ZOOM_FLOOR - 1,
                modifier = Modifier.semantics { contentDescription = detailLabel },
            )

            if (includeBase) {
                when (baseEstimate) {
                    is TileEstimate.Ok ->
                        Text(
                            stringResource(
                                R.string.offline_custom_estimate,
                                baseEstimate.tileCount.toString(),
                                formatBytes(baseEstimate.sizeBytes, locale),
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    is TileEstimate.TooLarge ->
                        Text(
                            stringResource(
                                R.string.offline_custom_too_large,
                                baseEstimate.tileCount.toString(),
                                baseEstimate.limit.toString(),
                            ),
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    null -> Unit
                }
            }

            if (includeTerrain) {
                when (terrainEstimate) {
                    is TileEstimate.Ok ->
                        Text(
                            stringResource(
                                R.string.offline_custom_terrain_line,
                                DemSpec.demMaxZoom(maxZoom.toInt()),
                                terrainEstimate.tileCount.toString(),
                                formatBytes(terrainEstimate.sizeBytes, locale),
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    is TileEstimate.TooLarge ->
                        Text(
                            stringResource(
                                R.string.offline_custom_too_large,
                                terrainEstimate.tileCount.toString(),
                                terrainEstimate.limit.toString(),
                            ),
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    null -> Unit
                }
            }

            if (notOnWifi) {
                Text(
                    stringResource(R.string.offline_not_on_wifi),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }

            Button(
                onClick = { bounds?.let(onDownload) },
                enabled = bounds != null && baseOk && terrainOk,
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
            ) {
                Text(stringResource(R.string.offline_custom_download))
            }
        }
    }
}
