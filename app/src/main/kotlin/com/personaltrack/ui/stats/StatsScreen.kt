package com.personaltrack.ui.stats

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.personaltrack.R
import com.personaltrack.core.HudMetric
import com.personaltrack.data.AppContainer
import com.personaltrack.recording.RecordingStatus
import com.personaltrack.stats.Granularity
import com.personaltrack.stats.PeriodBucket
import com.personaltrack.stats.Records
import com.personaltrack.stats.SpeedEngine
import com.personaltrack.stats.SpeedRecords
import com.personaltrack.stats.format
import com.personaltrack.ui.common.rememberAppLocale
import com.personaltrack.ui.common.rememberMeasureFormatter
import com.personaltrack.ui.common.rememberReduceMotion
import com.personaltrack.ui.stats.charts.ExplorationTrendChart
import com.personaltrack.ui.stats.charts.HourlyProfileChart
import com.personaltrack.ui.stats.charts.PeriodBarChart
import com.personaltrack.ui.stats.charts.WeekdayProfileChart
import com.personaltrack.ui.stats.components.RecordCard
import com.personaltrack.ui.stats.components.StatTile
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StatsScreen(
    container: AppContainer,
    tripId: Long?,
    onOpenRecord: () -> Unit,
    onBack: () -> Unit,
) {
    val viewModel: StatsViewModel = viewModel(factory = StatsViewModel.factory(container, tripId))
    val state by viewModel.state.collectAsStateWithLifecycle()
    val sessionSummary by viewModel.sessionSummary.collectAsStateWithLifecycle()
    val snapshot by container.recordingController.state.collectAsStateWithLifecycle()
    val recording = snapshot.status == RecordingStatus.RECORDING

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.stats_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.stats_back))
                    }
                },
            )
        },
    ) { padding ->
        Column(modifier = Modifier.padding(padding).fillMaxSize()) {
            if (recording) {
                RecordingNowBanner(
                    distanceMeters = snapshot.distanceMeters,
                    elapsedMillis = snapshot.elapsedMillis,
                    onClick = onOpenRecord,
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                )
            }
            when (val current = state) {
                is StatsUiState.Loading -> StatsLoadingSkeleton(Modifier.fillMaxSize())
                is StatsUiState.Loaded ->
                    StatsContent(
                        state = current,
                        sessionSummary = sessionSummary,
                        onGranularitySelected = viewModel::selectGranularity,
                        modifier = Modifier.fillMaxSize(),
                    )
            }
        }
    }
}

/**
 * Full-width live banner for the trip currently RECORDING (feature: in-progress recording
 * surfaced in Stats): sits above [StatsContent]/[StatsLoadingSkeleton] as an indicator and
 * navigation shortcut. [StatsViewModel]'s totals below already include this same trip live (see
 * its class doc), so there is nothing left to caveat here.
 */
@Composable
private fun RecordingNowBanner(
    distanceMeters: Double,
    elapsedMillis: Long,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val fmt = rememberMeasureFormatter()
    Card(
        modifier = modifier.clickable(onClick = onClick),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer),
    ) {
        Row(modifier = Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier =
                    Modifier.size(10.dp)
                        .background(MaterialTheme.colorScheme.error, CircleShape),
            )
            Spacer(Modifier.width(12.dp))
            Column {
                Text(
                    text = stringResource(R.string.stats_recording_now),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                )
                Text(
                    text = "${fmt.distance(distanceMeters)} · ${fmt.duration(elapsedMillis)}",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }
}

@Composable
private fun StatsContent(
    state: StatsUiState.Loaded,
    sessionSummary: SessionSummary?,
    onGranularitySelected: (Granularity) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(28.dp),
    ) {
        if (sessionSummary != null) {
            SessionCard(sessionSummary)
        }
        TotalsSection(
            records = state.records,
            granularity = state.granularity,
            periodSeries = state.periodSeries,
            onGranularitySelected = onGranularitySelected,
        )
        RecordsSection(state.records)
        SpeedSection(
            speedRecords = state.speedRecords,
            granularity = state.granularity,
            periodSeries = state.periodSeries,
        )
        RhythmsSection(state.hourlyProfile, state.weekdayProfile)
        ExplorationSection(state.exploration)
    }
}

/**
 * "Session" card for the trip [StatsScreen] was opened with (see [StatsViewModel.sessionSummary]):
 * trip name (if any), a "Live" badge while it's the trip currently RECORDING, and every
 * [HudMetric] in declaration order as a 2-column grid — unlike the HUD frame itself, this card
 * always shows all ten, regardless of the Customize screen's HUD-metric selection.
 */
@Composable
private fun SessionCard(
    session: SessionSummary,
    modifier: Modifier = Modifier,
) {
    val fmt = rememberMeasureFormatter()
    Card(modifier = modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.stats_session_title), style = MaterialTheme.typography.titleLarge)
                    if (session.tripName != null) {
                        Text(
                            text = session.tripName,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (session.live) {
                    Text(
                        text = stringResource(R.string.stats_session_live),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier =
                            Modifier
                                .background(MaterialTheme.colorScheme.errorContainer, RoundedCornerShape(8.dp))
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            }
            HudMetric.entries.chunked(2).forEach { rowMetrics ->
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    rowMetrics.forEach { metric ->
                        Column(Modifier.weight(1f)) {
                            Text(session.summary.format(metric, fmt), style = MaterialTheme.typography.titleMedium)
                            Text(
                                text = stringResource(hudMetricLabelRes(metric)),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    if (rowMetrics.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun TotalsSection(
    records: Records,
    granularity: Granularity,
    periodSeries: List<com.personaltrack.stats.PeriodBucket>,
    onGranularitySelected: (Granularity) -> Unit,
) {
    val fmt = rememberMeasureFormatter()
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionTitle(stringResource(R.string.stats_section_totals))
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
        ) {
            StatTile(
                stringResource(R.string.stats_tile_distance),
                fmt.distance(records.totalDistanceMeters),
                Modifier.weight(1f).fillMaxHeight(),
            )
            StatTile(
                stringResource(R.string.stats_tile_time),
                fmt.duration(records.totalMovingTimeMillis),
                Modifier.weight(1f).fillMaxHeight(),
            )
            StatTile(
                stringResource(R.string.stats_tile_trips),
                records.totalTrips.toString(),
                Modifier.weight(1f).fillMaxHeight(),
            )
        }
        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
            STATS_GRANULARITIES.forEachIndexed { index, candidate ->
                SegmentedButton(
                    selected = candidate == granularity,
                    onClick = { onGranularitySelected(candidate) },
                    shape = SegmentedButtonDefaults.itemShape(index, STATS_GRANULARITIES.size),
                ) {
                    Text(granularityLabel(candidate))
                }
            }
        }
        Text(stringResource(R.string.stats_chart_distance_title), style = MaterialTheme.typography.titleSmall)
        PeriodBarChart(
            buckets = periodSeries,
            granularity = granularity,
            emptyLabel = stringResource(R.string.stats_empty_chart),
            valueOf = { it.distanceMeters },
            valueLabel = { fmt.distance(it) },
        )
    }
}

@Composable
private fun RecordsSection(records: Records) {
    val fmt = rememberMeasureFormatter()
    val locale = rememberAppLocale()
    val dateFormatter = remember(locale) { DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionTitle(stringResource(R.string.stats_section_records))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            RecordCard(
                label = stringResource(R.string.stats_record_longest_distance),
                value = records.longestTripByDistance?.let { fmt.distance(it.distanceMeters) },
                emptyHint = stringResource(R.string.stats_record_empty_distance),
                modifier = Modifier.weight(1f),
            )
            RecordCard(
                label = stringResource(R.string.stats_record_longest_duration),
                value = records.longestTripByDuration?.let { fmt.duration(it.movingTimeMillis) },
                emptyHint = stringResource(R.string.stats_record_empty_duration),
                modifier = Modifier.weight(1f),
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            RecordCard(
                label = stringResource(R.string.stats_record_biggest_day),
                value = records.biggestDayByDistance?.let { "${fmt.distance(it.distanceMeters)} · ${it.date.format(dateFormatter)}" },
                emptyHint = stringResource(R.string.stats_record_empty_day),
                modifier = Modifier.weight(1f),
            )
            RecordCard(
                label = stringResource(R.string.stats_record_streak),
                value =
                    records.longestActiveDayStreak.takeIf { it > 0 }
                        ?.let { pluralStringResource(R.plurals.stats_record_streak_value, it, it) },
                emptyHint = stringResource(R.string.stats_record_empty_streak),
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun SpeedSection(
    speedRecords: SpeedRecords,
    granularity: Granularity,
    periodSeries: List<PeriodBucket>,
) {
    val fmt = rememberMeasureFormatter()
    val locale = rememberAppLocale()
    val dateFormatter = remember(locale) { DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionTitle(stringResource(R.string.stats_section_speed))
        StatTile(
            stringResource(R.string.stats_tile_avg_speed),
            fmt.speed(speedRecords.globalAvgMovingSpeedMps),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            RecordCard(
                label = stringResource(R.string.stats_record_fastest_trip),
                value = speedRecords.fastestTrip?.let { fmt.speed(speedRecords.fastestTripAvgSpeedMps) },
                emptyHint = stringResource(R.string.stats_record_empty_fastest_trip),
                modifier = Modifier.weight(1f),
            )
            RecordCard(
                label = stringResource(R.string.stats_record_top_speed),
                value =
                    speedRecords.topSpeedDate?.let { date ->
                        "${fmt.speed(speedRecords.topSpeedMps)} · ${date.format(dateFormatter)}"
                    },
                emptyHint = stringResource(R.string.stats_record_empty_top_speed),
                modifier = Modifier.weight(1f),
            )
        }
        Text(stringResource(R.string.stats_chart_speed_title), style = MaterialTheme.typography.titleSmall)
        PeriodBarChart(
            buckets = periodSeries,
            granularity = granularity,
            emptyLabel = stringResource(R.string.stats_empty_chart),
            valueOf = { SpeedEngine.bucketAvgSpeedMps(it) },
            valueLabel = { fmt.speed(it) },
        )
    }
}

@Composable
private fun RhythmsSection(
    hourlyProfile: DoubleArray,
    weekdayProfile: DoubleArray,
) {
    val locale = rememberAppLocale()
    val peakHour = peakIndex(hourlyProfile)
    val peakDay = peakIndex(weekdayProfile)
    val emptyLabel = stringResource(R.string.stats_rhythm_empty)

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionTitle(stringResource(R.string.stats_section_rhythms))
        Text(stringResource(R.string.stats_rhythm_hourly_title), style = MaterialTheme.typography.titleSmall)
        HourlyProfileChart(hourlyProfile, peakHour, emptyLabel)
        if (peakHour != null) {
            Text(
                text = stringResource(R.string.stats_rhythm_peak_hour, formatHour(peakHour, locale)),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(4.dp))
        Text(stringResource(R.string.stats_rhythm_weekday_title), style = MaterialTheme.typography.titleSmall)
        WeekdayProfileChart(weekdayProfile, peakDay, emptyLabel)
        if (peakDay != null) {
            Text(
                text = stringResource(R.string.stats_rhythm_peak_weekday, weekdayFullName(peakDay, locale)),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ExplorationSection(exploration: com.personaltrack.stats.ExplorationStats) {
    val ratio = currentMonthNoveltyRatio(exploration)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionTitle(stringResource(R.string.stats_section_exploration))
        StatTile(stringResource(R.string.stats_exploration_cells), exploration.uniqueCellCount.toString())
        Text(stringResource(R.string.stats_exploration_chart_title), style = MaterialTheme.typography.titleSmall)
        ExplorationTrendChart(exploration.monthly, stringResource(R.string.stats_empty_chart))
        Text(
            text =
                if (ratio != null) {
                    stringResource(R.string.stats_exploration_novelty, formatPercent(ratio))
                } else {
                    stringResource(R.string.stats_exploration_empty)
                },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(text = text, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface)
}

/**
 * A light, subtly pulsing skeleton — no layout jump once the real content lands. Honors the
 * system's "remove animations" accessibility setting by freezing at a static mid alpha instead of
 * pulsing, same treatment as [com.personaltrack.ui.common.FeedbackHintHost].
 */
@Composable
private fun StatsLoadingSkeleton(modifier: Modifier = Modifier) {
    val reduceMotion = rememberReduceMotion()
    val alpha =
        if (reduceMotion) {
            0.6f
        } else {
            val transition = rememberInfiniteTransition(label = "stats-skeleton")
            val animatedAlpha by
                transition.animateFloat(
                    initialValue = 0.4f,
                    targetValue = 0.8f,
                    animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse),
                    label = "stats-skeleton-alpha",
                )
            animatedAlpha
        }
    val skeletonColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = alpha)

    Column(modifier = modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(stringResource(R.string.stats_loading), color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            repeat(3) {
                Column(modifier = Modifier.weight(1f).height(56.dp).background(skeletonColor, RoundedCornerShape(12.dp))) {}
            }
        }
        Column(modifier = Modifier.fillMaxWidth().height(140.dp).background(skeletonColor, RoundedCornerShape(12.dp))) {}
        Column(modifier = Modifier.fillMaxWidth().height(100.dp).background(skeletonColor, RoundedCornerShape(12.dp))) {}
    }
}
