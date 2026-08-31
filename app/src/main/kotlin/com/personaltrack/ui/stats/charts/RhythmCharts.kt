package com.personaltrack.ui.stats.charts

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.personaltrack.R
import com.personaltrack.ui.common.rememberAppLocale
import com.personaltrack.ui.stats.formatHour
import com.personaltrack.ui.stats.weekdayFullName
import com.personaltrack.ui.stats.weekdayLetter

/** Hours always labeled on the axis: enough anchors to read the shape without crowding all 24. */
private val LABELED_HOURS = setOf(0, 6, 12, 18)

/** Distance per hour of day (24 bars), the peak hour drawn full-strength, the rest dimmed. */
@Composable
fun HourlyProfileChart(
    profile: DoubleArray,
    peakHour: Int?,
    emptyLabel: String,
    modifier: Modifier = Modifier,
) {
    if (profile.all { it <= 0.0 }) {
        EmptyChartPlaceholder(emptyLabel, modifier)
        return
    }
    val locale = rememberAppLocale()
    val textColor = MaterialTheme.colorScheme.onSurfaceVariant
    val activeHours = remember(profile) { profile.count { it > 0.0 } }
    val peakText =
        if (peakHour != null) {
            stringResource(R.string.stats_chart_hour_peak, formatHour(peakHour, locale))
        } else {
            stringResource(R.string.stats_chart_hour_no_peak)
        }
    val chartSummary = stringResource(R.string.stats_chart_hour_summary, peakText, activeHours)

    ProfileBarChart(
        profile = profile,
        peakIndex = peakHour,
        chartSummary = chartSummary,
        barSpacing = 2.dp,
        cornerRadius = 3.dp,
        modifier = modifier,
    ) { hour ->
        if (hour in LABELED_HOURS) {
            Text(
                text = formatHour(hour, locale).replace(" ", ""),
                style = MaterialTheme.typography.labelSmall,
                color = textColor,
                maxLines = 1,
            )
        }
    }
}

/** Distance per weekday (7 bars, Monday..Sunday), the peak day drawn full-strength, the rest dimmed. */
@Composable
fun WeekdayProfileChart(
    profile: DoubleArray,
    peakDay: Int?,
    emptyLabel: String,
    modifier: Modifier = Modifier,
) {
    if (profile.all { it <= 0.0 }) {
        EmptyChartPlaceholder(emptyLabel, modifier)
        return
    }
    val locale = rememberAppLocale()
    val textColor = MaterialTheme.colorScheme.onSurfaceVariant
    val activeDays = remember(profile) { profile.count { it > 0.0 } }
    val peakText =
        if (peakDay != null) {
            stringResource(R.string.stats_chart_weekday_peak, weekdayFullName(peakDay, locale))
        } else {
            stringResource(R.string.stats_chart_weekday_no_peak)
        }
    val chartSummary = stringResource(R.string.stats_chart_weekday_summary, peakText, activeDays)

    ProfileBarChart(
        profile = profile,
        peakIndex = peakDay,
        chartSummary = chartSummary,
        barSpacing = 4.dp,
        cornerRadius = 4.dp,
        modifier = modifier,
    ) { day ->
        Text(
            text = weekdayLetter(day, locale),
            style = MaterialTheme.typography.labelSmall,
            color = textColor,
            maxLines = 1,
        )
    }
}

/**
 * Shared bar-chart body behind [HourlyProfileChart] (24 bars) and [WeekdayProfileChart] (7 bars):
 * each bar's height is its own value's ratio to [profile]'s max ([drawValueBar], 1.5px minimum
 * visible height so a near-zero bar still reads), with the [peakIndex] bar drawn full-strength and
 * every other one dimmed. [barSpacing]/[cornerRadius] preserve each caller's own look — 2dp/3dp for
 * the 24-bar hourly chart, 4dp/4dp for the 7-bar weekday one — an existing visual drift between the
 * two kept deliberately rather than unified. [axisLabel] renders each bar's own axis text (hourly
 * shows only [LABELED_HOURS]; weekday shows every letter).
 */
@Composable
private fun ProfileBarChart(
    profile: DoubleArray,
    peakIndex: Int?,
    chartSummary: String,
    barSpacing: Dp,
    cornerRadius: Dp,
    modifier: Modifier = Modifier,
    axisLabel: @Composable (index: Int) -> Unit,
) {
    val maxValue = remember(profile) { (profile.maxOrNull() ?: 0.0).coerceAtLeast(1.0) }
    val barColor = MaterialTheme.colorScheme.primary

    Column(modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = chartSummary }) {
        Row(
            modifier = Modifier.fillMaxWidth().height(100.dp),
            horizontalArrangement = Arrangement.spacedBy(barSpacing),
        ) {
            profile.forEachIndexed { index, value ->
                Canvas(modifier = Modifier.weight(1f).fillMaxHeight()) {
                    drawValueBar(
                        value = value,
                        maxValue = maxValue,
                        color = if (index == peakIndex) barColor else barColor.copy(alpha = 0.5f),
                        cornerRadiusPx = cornerRadius.toPx(),
                        minVisiblePx = 1.5f,
                    )
                }
            }
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(barSpacing)) {
            profile.indices.forEach { index ->
                Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    axisLabel(index)
                }
            }
        }
    }
}
