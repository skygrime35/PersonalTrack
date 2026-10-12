package com.personaltrack.ui.map
import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import com.google.android.gms.location.FusedLocationProviderClient
import com.personaltrack.R
import com.personaltrack.core.HudMetric
import com.personaltrack.data.db.TripEntity
import com.personaltrack.data.settings.HeatmapMode
import com.personaltrack.data.trips.TripNaming
import com.personaltrack.recording.RecordingSnapshot
import com.personaltrack.recording.RecordingStatus
import com.personaltrack.stats.TripSummary
import com.personaltrack.ui.common.AltitudeLegend
import com.personaltrack.ui.common.FeedbackHintHost
import com.personaltrack.ui.common.FeedbackHintState
import com.personaltrack.ui.common.MAP_CONTROL_HEIGHT
import com.personaltrack.ui.common.SpeedLegend
import com.personaltrack.ui.common.StatsHud
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap

/**
 * The "center on me" action of the map FAB menu. Map and snapshot are read through accessors at call time (not
 * captured values) because the menu items that call this are memoized and built before the map finished loading.
 */
internal class MapCentering(
    private val context: Context,
    private val scope: CoroutineScope,
    private val fusedClient: FusedLocationProviderClient,
    private val snackbarHostState: SnackbarHostState,
    private val viewModel: GlobalMapViewModel,
    private val currentMap: () -> MapLibreMap?,
    private val currentSnapshot: () -> RecordingSnapshot,
) {
    private fun centerOn(
        lat: Double,
        lon: Double,
    ) {
        currentMap()?.easeCamera(CameraUpdateFactory.newLatLngZoom(LatLng(lat, lon), CENTER_ON_ME_ZOOM))
    }

    private suspend fun centerOnLastKnownPointOrWarn() {
        val last = viewModel.lastKnownTrackPoint()
        if (last != null) {
            centerOn(last.lat, last.lon)
        } else {
            snackbarHostState.showSnackbar(context.getString(R.string.global_map_no_known_position))
        }
    }

    fun centerOnMe() {
        val recordingSnapshot = currentSnapshot()
        // While recording, the live anchored fix from RecordingController is more current than a
        // fresh one-shot fused-location call would be, and avoids a redundant lookup.
        val liveLat = recordingSnapshot.lastLat
        val liveLon = recordingSnapshot.lastLon
        if (recordingSnapshot.status == RecordingStatus.RECORDING && liveLat != null && liveLon != null) {
            centerOn(liveLat, liveLon)
            return
        }
        val hasFineLocation =
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED
        if (!hasFineLocation) {
            scope.launch { snackbarHostState.showSnackbar(context.getString(R.string.global_map_location_permission_denied)) }
            return
        }
        fusedClient.lastLocation
            .addOnSuccessListener { location ->
                if (location != null) {
                    centerOn(location.latitude, location.longitude)
                } else {
                    scope.launch { centerOnLastKnownPointOrWarn() }
                }
            }
            .addOnFailureListener {
                scope.launch { centerOnLastKnownPointOrWarn() }
            }
    }
}

@Composable
internal fun rememberFilterLabel(
    displayFilter: TripDisplayFilter,
    completedTrips: List<TripEntity>,
): String {
    // stringResource/pluralStringResource must be called directly from composition (Compose
    // disallows composable calls inside a `remember` calculation), so every possible label is
    // resolved here first; the selection among them below is what's actually remembered.
    val allTimeLabel = stringResource(R.string.global_map_filter_all_time)
    val thisYearLabel = stringResource(R.string.global_map_filter_this_year)
    val thisMonthLabel = stringResource(R.string.global_map_filter_this_month)
    val thisWeekLabel = stringResource(R.string.global_map_filter_this_week)
    val customPeriodLabel = stringResource(R.string.global_map_filter_custom)
    val activeOnlyLabel = stringResource(R.string.global_map_filter_button_recording)
    val selectionFilter = displayFilter as? TripDisplayFilter.Selection
    val selectionTripsLabel =
        selectionFilter?.let {
            pluralStringResource(R.plurals.global_map_filter_button_trips, it.tripIds.size, it.tripIds.size)
        }
    return remember(
        displayFilter,
        completedTrips,
        allTimeLabel,
        thisYearLabel,
        thisMonthLabel,
        thisWeekLabel,
        customPeriodLabel,
        activeOnlyLabel,
        selectionTripsLabel,
    ) {
        when (val filter = displayFilter) {
            is TripDisplayFilter.Period ->
                when (filter.period) {
                    PeriodFilter.AllTime -> allTimeLabel
                    PeriodFilter.ThisYear -> thisYearLabel
                    PeriodFilter.ThisMonth -> thisMonthLabel
                    PeriodFilter.ThisWeek -> thisWeekLabel
                    is PeriodFilter.Custom -> customPeriodLabel
                }
            TripDisplayFilter.ActiveOnly -> activeOnlyLabel
            is TripDisplayFilter.Selection -> {
                val singleTripId = filter.tripIds.singleOrNull()
                val singleTrip = singleTripId?.let { id -> completedTrips.find { it.id == id } }
                singleTrip?.let { it.name ?: TripNaming.defaultName(it.startTs) } ?: selectionTripsLabel.orEmpty()
            }
        }
    }
}

@Composable
internal fun BoxScope.GlobalMapTopBar(
    uiState: GlobalMapUiState,
    completedTrips: List<TripEntity>,
    mapHudSummary: TripSummary?,
    hudMetrics: List<HudMetric>,
    recordingSnapshot: RecordingSnapshot,
    onOpenStats: (Long) -> Unit,
    onOpenFilter: () -> Unit,
) {
    val currentFilterLabel = rememberFilterLabel(uiState.displayFilter, completedTrips)
    // HUD (start) and the period filter (end) share one row, at the same inset/padding/height
    // (MAP_CONTROL_HEIGHT) as RecordScreen's own HUD+Stop row — mirrors that screen's fix for
    // the same top-row alignment. The HUD's own horizontalScroll (an owner-picked, unbounded
    // metric count) is capped by weight(1f, fill = false) so a wide selection never grows under
    // the filter chip. The chip gets an opaque surface + elevation (instead of the M3 default's
    // near-transparent unselected style) so it reads clearly over every base map, including
    // SATELLITE.
    Row(
        modifier = Modifier.align(Alignment.TopStart).fillMaxWidth().statusBarsPadding().padding(12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(modifier = Modifier.weight(1f, fill = false)) {
            // Aggregated over the current display filter (all HudMetrics aggregate: sum/max/min,
            // never an average-of-averages — see HudAggregationCalculator), not the single-trip
            // live summary RecordScreen's own HUD shows. null, not false, when nothing is
            // recording: StatsHud then hides its dot entirely rather than showing a fixed one.
            mapHudSummary?.let { summary ->
                StatsHud(
                    summary = summary,
                    metrics = hudMetrics,
                    autoPaused = if (recordingSnapshot.status == RecordingStatus.RECORDING) recordingSnapshot.autoPaused else null,
                    onClick = { recordingSnapshot.tripId?.let(onOpenStats) },
                )
            }
        }
        FilterChip(
            modifier = Modifier.height(MAP_CONTROL_HEIGHT),
            selected = uiState.displayFilter != TripDisplayFilter.Period(PeriodFilter.AllTime),
            onClick = { onOpenFilter() },
            leadingIcon = { Icon(Icons.Filled.FilterList, contentDescription = null) },
            label = { Text(currentFilterLabel) },
            colors =
                FilterChipDefaults.filterChipColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    labelColor = MaterialTheme.colorScheme.onSurface,
                    iconColor = MaterialTheme.colorScheme.onSurface,
                ),
            elevation = FilterChipDefaults.filterChipElevation(elevation = 4.dp),
        )
    }
}

@Composable
internal fun BoxScope.GlobalMapStateOverlay(
    uiState: GlobalMapUiState,
    onResetFilter: () -> Unit,
) {
    if (uiState.isLoading) {
        CircularProgressIndicator(Modifier.align(Alignment.Center))
    } else if (!uiState.hasAnyTripEver) {
        EmptyOverlay(
            title = stringResource(R.string.global_map_empty_no_trips_title),
            body = stringResource(R.string.global_map_empty_no_trips_body),
            modifier = Modifier.align(Alignment.Center),
        )
    } else if (uiState.allPoints.isEmpty()) {
        EmptyOverlay(
            title = stringResource(R.string.global_map_empty_no_points_in_period_title),
            body = stringResource(R.string.global_map_empty_no_points_in_period_body),
            modifier = Modifier.align(Alignment.Center),
            actionLabel = stringResource(R.string.global_map_reset_filter),
            onAction = onResetFilter,
        )
    }
}

@Composable
internal fun BoxScope.GlobalMapLegend(
    uiState: GlobalMapUiState,
    gradient: GlobalGradientData,
    legendShowUnits: Boolean,
) {
    val speedBounds = gradient.speedBounds
    val altitudeBounds = gradient.altitudeBounds
    val legendModifier =
        Modifier
            .align(Alignment.BottomStart)
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(start = 12.dp, end = 12.dp, bottom = 8.dp)
    if (uiState.heatmapMode == HeatmapMode.SPEED) {
        SpeedLegend(bounds = speedBounds, showUnits = legendShowUnits, modifier = legendModifier)
    } else if (uiState.heatmapMode == HeatmapMode.ALTITUDE) {
        if (altitudeBounds != null) {
            AltitudeLegend(bounds = altitudeBounds, showUnits = legendShowUnits, modifier = legendModifier)
        } else {
            Surface(
                modifier = legendModifier,
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.9f),
                shape = MaterialTheme.shapes.medium,
            ) {
                Text(
                    stringResource(R.string.altitude_no_data),
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.padding(8.dp),
                )
            }
        }
    }
}

@Composable
internal fun BoxScope.GlobalMapMessageHosts(
    snackbarHostState: SnackbarHostState,
    feedbackHints: FeedbackHintState,
) {
    SnackbarHost(
        hostState = snackbarHostState,
        modifier = Modifier.align(Alignment.BottomCenter).windowInsetsPadding(WindowInsets.safeDrawing).padding(bottom = 96.dp),
    ) { data -> Snackbar(data) }

    FeedbackHintHost(
        state = feedbackHints,
        modifier = Modifier.align(Alignment.BottomCenter).windowInsetsPadding(WindowInsets.safeDrawing).padding(bottom = 96.dp),
    )
}
