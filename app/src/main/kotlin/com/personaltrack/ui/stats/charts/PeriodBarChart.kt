package com.personaltrack.ui.stats.charts

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.personaltrack.R
import com.personaltrack.stats.Granularity
import com.personaltrack.stats.PeriodBucket
import com.personaltrack.ui.common.rememberAppLocale
import com.personaltrack.ui.stats.shortBucketLabel

/** Above this bucket count, TalkBack custom actions are bounded to non-empty buckets only. */
private const val CUSTOM_ACTION_BUCKET_THRESHOLD = 20

/**
 * Evolution bar chart for [PeriodBucket]s: one Canvas bar per bucket, scrollable so long histories
 * never crowd. Tapping a bar reveals its exact value above it (selective labeling — never one label
 * per bar at once).
 */
@Composable
fun PeriodBarChart(
    buckets: List<PeriodBucket>,
    granularity: Granularity,
    emptyLabel: String,
    valueOf: (PeriodBucket) -> Double,
    valueLabel: (Double) -> String,
    modifier: Modifier = Modifier,
) {
    if (buckets.isEmpty()) {
        EmptyChartPlaceholder(emptyLabel, modifier)
        return
    }
    val locale = rememberAppLocale()
    val weekPrefix = stringResource(R.string.stats_week_prefix)
    var selectedIndex by remember(buckets) { mutableStateOf<Int?>(null) }
    val maxValue = remember(buckets) { buckets.maxOf(valueOf).coerceAtLeast(1.0) }
    val barColor = MaterialTheme.colorScheme.primary
    val axisColor = MaterialTheme.colorScheme.outlineVariant
    val textColor = MaterialTheme.colorScheme.onSurfaceVariant
    val values = remember(buckets) { buckets.map(valueOf) }
    val trendUp = stringResource(R.string.stats_chart_period_trend_up)
    val trendDown = stringResource(R.string.stats_chart_period_trend_down)
    val trendFlat = stringResource(R.string.stats_chart_period_trend_flat)
    val trendStable = stringResource(R.string.stats_chart_period_trend_stable)
    val trendWord =
        remember(values, trendUp, trendDown, trendFlat, trendStable) {
            when {
                values.size < 2 -> trendStable
                values.last() > values.first() -> trendUp
                values.last() < values.first() -> trendDown
                else -> trendFlat
            }
        }
    val chartSummary =
        stringResource(
            R.string.stats_chart_period_summary,
            buckets.size,
            valueLabel(values.min()),
            valueLabel(values.max()),
            valueLabel(values.average()),
            trendWord,
        )
    val revealActions =
        remember(buckets, granularity, locale, weekPrefix) {
            val indexed = buckets.withIndex().toList()
            val candidates =
                if (buckets.size > CUSTOM_ACTION_BUCKET_THRESHOLD) {
                    indexed.filter { (_, bucket) -> valueOf(bucket) > 0.0 }
                } else {
                    indexed
                }
            candidates.map { (index, bucket) ->
                index to "${shortBucketLabel(bucket, granularity, locale, weekPrefix)}: ${valueLabel(valueOf(bucket))}"
            }
        }

    LazyRow(
        modifier =
            modifier.fillMaxWidth().clearAndSetSemantics {
                contentDescription = chartSummary
                customActions =
                    revealActions.map { (index, label) ->
                        CustomAccessibilityAction(label = label) {
                            selectedIndex = index
                            true
                        }
                    }
            },
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        itemsIndexed(buckets) { index, bucket ->
            val value = valueOf(bucket)
            val isSelected = selectedIndex == index
            Column(
                modifier = Modifier.width(44.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = if (isSelected) valueLabel(value) else "",
                    style = MaterialTheme.typography.labelSmall,
                    color = textColor,
                    maxLines = 1,
                    overflow = TextOverflow.Clip,
                )
                Box(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .height(140.dp)
                            .clickable { selectedIndex = if (isSelected) null else index },
                    contentAlignment = Alignment.BottomCenter,
                ) {
                    Canvas(modifier = Modifier.fillMaxHeight().width(24.dp)) {
                        val barHeight = (value / maxValue).toFloat() * size.height
                        drawBar(
                            topLeft = Offset(0f, size.height - barHeight),
                            size = Size(size.width, barHeight.coerceAtLeast(2f)),
                            color = if (isSelected) barColor else barColor.copy(alpha = 0.75f),
                            cornerRadiusPx = 4.dp.toPx(),
                        )
                        drawLine(
                            color = axisColor,
                            start = Offset(0f, size.height),
                            end = Offset(size.width, size.height),
                            strokeWidth = 1.dp.toPx(),
                        )
                    }
                }
                Text(
                    text = shortBucketLabel(bucket, granularity, locale, weekPrefix),
                    style = MaterialTheme.typography.labelSmall,
                    color = textColor,
                    maxLines = 1,
                    overflow = TextOverflow.Clip,
                )
            }
        }
    }
}
