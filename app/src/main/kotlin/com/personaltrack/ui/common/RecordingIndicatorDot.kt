package com.personaltrack.ui.common

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.unit.dp

/** Dot size and blink half-cycle (full period is twice this, alpha ramping 1 -> 0.2 -> 1 via
 *  [RepeatMode.Reverse]) for [RecordingIndicatorDot]. */
private const val RECORDING_DOT_SIZE_DP = 8
private const val RECORDING_DOT_BLINK_MS = 1_000

/**
 * Small colored REC dot shared by `RecordScreen`'s `TripNameButton` and `StatsHud`: blinking red
 * while actively recording, a fixed (non-blinking) outline-colored dot while [autoPaused]. Sole
 * *visible* carrier of recording status now that the "Recording"/"Auto-paused" text labels are
 * accessibility-only (`contentDescription`/`semantics`), on both RecordScreen and GlobalMapScreen.
 *
 * Reduced-motion (system "remove animations" accessibility setting, see [rememberReduceMotion])
 * drops the blink but keeps the dot itself fully opaque and correctly colored — flashing content
 * is exactly what that setting asks to avoid, unlike the dot's color, which still carries live
 * status.
 */
@Composable
fun RecordingIndicatorDot(autoPaused: Boolean) {
    val reduceMotion = rememberReduceMotion()
    val alpha: Float
    if (!autoPaused && !reduceMotion) {
        val infiniteTransition = rememberInfiniteTransition(label = "recordingIndicator")
        val animatedAlpha by
            infiniteTransition.animateFloat(
                initialValue = 1f,
                targetValue = 0.2f,
                animationSpec =
                    infiniteRepeatable(
                        animation = tween(RECORDING_DOT_BLINK_MS, easing = LinearEasing),
                        repeatMode = RepeatMode.Reverse,
                    ),
                label = "recordingIndicatorAlpha",
            )
        alpha = animatedAlpha
    } else {
        alpha = 1f
    }
    val color = if (autoPaused) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.error
    Box(Modifier.size(RECORDING_DOT_SIZE_DP.dp).alpha(alpha).background(color, CircleShape))
}
