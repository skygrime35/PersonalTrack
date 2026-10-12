package com.personaltrack.ui.stats.charts

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.personaltrack.R

@Composable
internal fun rememberPeriodChartSummary(
    bucketCount: Int,
    values: List<Double>,
    valueLabel: (Double) -> String,
): String {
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
    return stringResource(
        R.string.stats_chart_period_summary,
        bucketCount,
        valueLabel(values.min()),
        valueLabel(values.max()),
        valueLabel(values.average()),
        trendWord,
    )
}

/** One bar column: the tap-revealed value above, the clickable Canvas bar, and the bucket label below. */
@Composable
internal fun PeriodBar(
    value: Double,
    maxValue: Double,
    isSelected: Boolean,
    label: String,
    valueLabel: (Double) -> String,
    onClick: () -> Unit,
) {
    val barColor = MaterialTheme.colorScheme.primary
    val axisColor = MaterialTheme.colorScheme.outlineVariant
    val textColor = MaterialTheme.colorScheme.onSurfaceVariant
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
                    .clickable(onClick = onClick),
            contentAlignment = Alignment.BottomCenter,
        ) {
            Canvas(modifier = Modifier.fillMaxHeight().width(24.dp)) {
                drawValueBar(
                    value = value,
                    maxValue = maxValue,
                    color = if (isSelected) barColor else barColor.copy(alpha = 0.75f),
                    cornerRadiusPx = 4.dp.toPx(),
                    minVisiblePx = 2f,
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
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = textColor,
            maxLines = 1,
            overflow = TextOverflow.Clip,
        )
    }
}
