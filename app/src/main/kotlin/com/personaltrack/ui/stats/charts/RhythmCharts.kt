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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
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
    val maxValue = (profile.maxOrNull() ?: 0.0).coerceAtLeast(1.0)
    val barColor = MaterialTheme.colorScheme.primary
    val textColor = MaterialTheme.colorScheme.onSurfaceVariant
    val activeHours = remember(profile) { profile.count { it > 0.0 } }
    val peakText =
        if (peakHour != null) {
            stringResource(R.string.stats_chart_hour_peak, formatHour(peakHour, locale))
        } else {
            stringResource(R.string.stats_chart_hour_no_peak)
        }
    val chartSummary = stringResource(R.string.stats_chart_hour_summary, peakText, activeHours)

    Column(modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = chartSummary }) {
        Row(
            modifier = Modifier.fillMaxWidth().height(100.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            profile.forEachIndexed { hour, value ->
                Canvas(modifier = Modifier.weight(1f).fillMaxHeight()) {
                    val barHeight = (value / maxValue).toFloat() * size.height
                    drawBar(
                        topLeft = Offset(0f, size.height - barHeight),
                        size = Size(size.width, barHeight.coerceAtLeast(1.5f)),
                        color = if (hour == peakHour) barColor else barColor.copy(alpha = 0.5f),
                        cornerRadiusPx = 3.dp.toPx(),
                    )
                }
            }
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            profile.indices.forEach { hour ->
                Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.Center) {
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
    val maxValue = (profile.maxOrNull() ?: 0.0).coerceAtLeast(1.0)
    val barColor = MaterialTheme.colorScheme.primary
    val textColor = MaterialTheme.colorScheme.onSurfaceVariant
    val activeDays = remember(profile) { profile.count { it > 0.0 } }
    val peakText =
        if (peakDay != null) {
            stringResource(R.string.stats_chart_weekday_peak, weekdayFullName(peakDay, locale))
        } else {
            stringResource(R.string.stats_chart_weekday_no_peak)
        }
    val chartSummary = stringResource(R.string.stats_chart_weekday_summary, peakText, activeDays)

    Column(modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = chartSummary }) {
        Row(
            modifier = Modifier.fillMaxWidth().height(100.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            profile.forEachIndexed { day, value ->
                Canvas(modifier = Modifier.weight(1f).fillMaxHeight()) {
                    val barHeight = (value / maxValue).toFloat() * size.height
                    drawBar(
                        topLeft = Offset(0f, size.height - barHeight),
                        size = Size(size.width, barHeight.coerceAtLeast(1.5f)),
                        color = if (day == peakDay) barColor else barColor.copy(alpha = 0.5f),
                        cornerRadiusPx = 4.dp.toPx(),
                    )
                }
            }
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            profile.indices.forEach { day ->
                Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    Text(
                        text = weekdayLetter(day, locale),
                        style = MaterialTheme.typography.labelSmall,
                        color = textColor,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}
