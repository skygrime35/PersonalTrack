package com.personaltrack.ui.stats.charts

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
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
    val values = remember(buckets) { buckets.map(valueOf) }
    val chartSummary = rememberPeriodChartSummary(buckets.size, values, valueLabel)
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
            val isSelected = selectedIndex == index
            PeriodBar(
                value = valueOf(bucket),
                maxValue = maxValue,
                isSelected = isSelected,
                label = shortBucketLabel(bucket, granularity, locale, weekPrefix),
                valueLabel = valueLabel,
                onClick = { selectedIndex = if (isSelected) null else index },
            )
        }
    }
}
