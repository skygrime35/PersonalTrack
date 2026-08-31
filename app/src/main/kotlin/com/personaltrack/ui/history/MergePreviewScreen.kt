package com.personaltrack.ui.history

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.personaltrack.R
import com.personaltrack.data.AppContainer
import com.personaltrack.data.db.TripEntity
import com.personaltrack.data.settings.MapMode
import com.personaltrack.data.trips.TripNaming
import com.personaltrack.map.TrackMap
import com.personaltrack.map.TrackRenderer
import com.personaltrack.map.toTrackPoints
import com.personaltrack.ui.common.rememberDateFormatter
import com.personaltrack.ui.common.rememberMeasureFormatter
import com.personaltrack.ui.common.rememberTrackMapState
import com.personaltrack.ui.theme.WaypointPalette
import com.personaltrack.ui.theme.hexToComposeColor
import java.time.Instant
import java.time.ZoneId

/**
 * Cyclic, readable categorical palette for the merge preview's per-trip colors (see
 * [TrackRenderer.addColoredTracks]). The first 7 entries are [WaypointPalette]'s own swatches (same
 * hex values [com.personaltrack.ui.common.WaypointStylePicker] uses), extended with one extra 8th
 * color absent from that palette for a comfortable cycle length — a merge selection realistically
 * never exceeds a handful of trips, but cycling (rather than clamping) keeps every trip colored
 * instead of falling back to a shared default past the 8th.
 */
private const val PALETTE_BROWN = "#6D4C41"

private val MERGE_PREVIEW_PALETTE =
    listOf(
        WaypointPalette.RED,
        WaypointPalette.BLUE,
        WaypointPalette.GREEN,
        WaypointPalette.ORANGE,
        WaypointPalette.PURPLE,
        WaypointPalette.TURQUOISE,
        WaypointPalette.YELLOW,
        PALETTE_BROWN,
    )

/**
 * Full-screen merge preview (replaces the old plain confirmation dialog): a map with each
 * candidate trip drawn in its own color, a compact legend, a summary line, and Cancel/Merge
 * actions. [preview] and its lifecycle come from [HistoryViewModel.mergePreview] /
 * [HistoryViewModel.openMergePreview] / [HistoryViewModel.closeMergePreview] — this composable owns
 * only the map's own `MapLibreMap`/`Style` handles, same split as [TripDetailScreen].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MergePreviewScreen(
    preview: HistoryViewModel.MergePreview,
    container: AppContainer,
    onBack: () -> Unit,
    onMerge: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val mapMode by container.settings.mapMode.collectAsStateWithLifecycle(initialValue = MapMode.STANDARD)
    val trackMapState = rememberTrackMapState()
    // `by`, not `=`: see TrackMapState's doc — the effect below must read the live value when it
    // runs, not a Style frozen at composition time that a map-mode switch has superseded since.
    val map by trackMapState.mapState
    val style by trackMapState.styleState

    BackHandler(onBack = onBack)

    val colorsByTrip =
        remember(preview.trips) {
            preview.trips.mapIndexed { index, trip -> trip.id to MERGE_PREVIEW_PALETTE[index % MERGE_PREVIEW_PALETTE.size] }.toMap()
        }

    // Draws once per preview open (style, preview) rather than per-frame: unlike TripDetailScreen's
    // live edit preview, this screen's data never changes while it's on screen.
    LaunchedEffect(style, preview) {
        val s = style ?: return@LaunchedEffect
        val tracksByTrip =
            preview.trips.associate { trip ->
                trip.id to (preview.pointsByTrip[trip.id] ?: emptyList()).toTrackPoints()
            }
        TrackRenderer.addColoredTracks(s, tracksByTrip, colorsByTrip)
        val m = map
        val allPoints = tracksByTrip.values.flatten()
        if (m != null && allPoints.isNotEmpty()) {
            TrackRenderer.cameraToBounds(m, allPoints)
        }
    }

    Column(modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text(stringResource(R.string.history_merge_preview_title)) },
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.history_back))
                }
            },
        )

        Box(Modifier.fillMaxWidth().height(240.dp)) {
            TrackMap(
                mapMode = mapMode,
                onStyleLoading = trackMapState.onStyleLoading,
                onMapReady = trackMapState.onMapReady,
            )
        }

        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp)) {
            MergeSummary(preview)
            Spacer(Modifier.padding(top = 12.dp))
            MergeLegend(preview, colorsByTrip)
        }

        Row(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
        ) {
            TextButton(onClick = onBack) { Text(stringResource(R.string.history_cancel)) }
            Button(onClick = onMerge) { Text(stringResource(R.string.history_merge_confirm)) }
        }
    }
}

@Composable
private fun MergeSummary(preview: HistoryViewModel.MergePreview) {
    val fmt = rememberMeasureFormatter()
    val dateFormatter = rememberDateFormatter()
    val totalDistance = preview.trips.sumOf { it.distanceMeters }
    val earliestTs = preview.trips.minOf { it.startTs }
    val latestTs = preview.trips.maxOf { it.endTs ?: it.startTs }
    val earliestDate = Instant.ofEpochMilli(earliestTs).atZone(ZoneId.systemDefault()).toLocalDate()
    val latestDate = Instant.ofEpochMilli(latestTs).atZone(ZoneId.systemDefault()).toLocalDate()
    val detail = "${fmt.distance(totalDistance)} · ${dateFormatter.format(earliestDate)} – ${dateFormatter.format(latestDate)}"
    Text(
        text = pluralStringResource(R.plurals.history_merge_summary, preview.trips.size, preview.trips.size, detail),
        style = MaterialTheme.typography.bodyLarge,
    )
}

@Composable
private fun MergeLegend(
    preview: HistoryViewModel.MergePreview,
    colorsByTrip: Map<Long, String>,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        preview.trips.forEach { trip -> LegendRow(trip, colorsByTrip[trip.id]) }
    }
}

@Composable
private fun LegendRow(
    trip: TripEntity,
    colorHex: String?,
) {
    val fmt = rememberMeasureFormatter()
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier =
                Modifier.size(12.dp)
                    .background((colorHex ?: TrackRenderer.DEFAULT_OVERLAY_COLOR).hexToComposeColor(), CircleShape),
        )
        Spacer(Modifier.width(12.dp))
        Text(
            text = trip.name ?: TripNaming.defaultName(trip.startTs),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
            textAlign = TextAlign.Start,
        )
        Text(
            text = fmt.distance(trip.distanceMeters),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
