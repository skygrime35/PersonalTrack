package com.personaltrack.ui.stats.charts

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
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
import com.personaltrack.stats.MonthlyExploration
import com.personaltrack.ui.common.rememberAppLocale
import java.time.format.TextStyle

/**
 * Mini bar chart of newly discovered cells per month. Uses the secondary theme color to read as a
 * distinct chart from the primary-colored period/rhythm charts above it; it is never shown alongside
 * them, so no legend is needed.
 */
@Composable
fun ExplorationTrendChart(
    monthly: List<MonthlyExploration>,
    emptyLabel: String,
    modifier: Modifier = Modifier,
) {
    if (monthly.isEmpty()) {
        EmptyChartPlaceholder(emptyLabel, modifier)
        return
    }
    val locale = rememberAppLocale()
    val maxValue = monthly.maxOf { it.newCells }.coerceAtLeast(1).toDouble()
    val barColor = MaterialTheme.colorScheme.secondary
    val last = remember(monthly) { monthly.last() }
    val monthLabel = remember(last, locale) { last.month.month.getDisplayName(TextStyle.FULL, locale) }
    val trend =
        if (monthly.size >= 2) {
            val previousNewCells = monthly[monthly.size - 2].newCells
            when {
                last.newCells > previousNewCells -> stringResource(R.string.stats_chart_exploration_trend_up, previousNewCells)
                last.newCells < previousNewCells -> stringResource(R.string.stats_chart_exploration_trend_down, previousNewCells)
                else -> stringResource(R.string.stats_chart_exploration_trend_flat)
            }
        } else {
            ""
        }
    val chartSummary = stringResource(R.string.stats_chart_exploration_summary, monthLabel, last.newCells, trend)

    LazyRow(
        modifier = modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = chartSummary },
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        itemsIndexed(monthly) { index, month ->
            Column(modifier = Modifier.width(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Canvas(modifier = Modifier.height(60.dp).width(14.dp)) {
                    val barHeight = (month.newCells / maxValue).toFloat() * size.height
                    drawBar(
                        topLeft = Offset(0f, size.height - barHeight),
                        size = Size(size.width, barHeight.coerceAtLeast(1.5f)),
                        color = barColor,
                        cornerRadiusPx = 3.dp.toPx(),
                    )
                }
                val isEdge = index == 0 || index == monthly.lastIndex
                Text(
                    text = if (isEdge) month.month.month.getDisplayName(TextStyle.SHORT, locale) else "",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
        }
    }
}
