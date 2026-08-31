package com.personaltrack.ui.stats.charts

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.dp

/**
 * A bar with a rounded data-end and a square baseline: a full rounded rect, then a flat patch over
 * its bottom [cornerRadiusPx] so the two bottom corners read square against the axis (mark spec:
 * "4px rounded data-end, square at the baseline").
 */
fun DrawScope.drawBar(
    topLeft: Offset,
    size: Size,
    color: Color,
    cornerRadiusPx: Float,
) {
    drawRoundRect(color = color, topLeft = topLeft, size = size, cornerRadius = CornerRadius(cornerRadiusPx, cornerRadiusPx))
    if (size.height > cornerRadiusPx) {
        drawRect(
            color = color,
            topLeft = Offset(topLeft.x, topLeft.y + size.height - cornerRadiusPx),
            size = Size(size.width, cornerRadiusPx),
        )
    }
}

/**
 * A single bar whose height is [value]'s ratio to [maxValue] of this [DrawScope]'s own height,
 * floored at [minVisiblePx] so a near-zero value still reads as a sliver rather than vanishing —
 * the "height from value/max + coerceAtLeast + drawBar" arithmetic shared by every bar chart
 * (period, hourly/weekday rhythm, exploration). Drawn flush with the bottom via [drawBar].
 */
fun DrawScope.drawValueBar(
    value: Double,
    maxValue: Double,
    color: Color,
    cornerRadiusPx: Float,
    minVisiblePx: Float,
) {
    val barHeight = (value / maxValue).toFloat() * size.height
    drawBar(
        topLeft = Offset(0f, size.height - barHeight),
        size = Size(size.width, barHeight.coerceAtLeast(minVisiblePx)),
        color = color,
        cornerRadiusPx = cornerRadiusPx,
    )
}

/** Engaging empty-state placeholder for a chart with nothing to plot yet. */
@Composable
fun EmptyChartPlaceholder(
    text: String,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier.fillMaxWidth().height(100.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
