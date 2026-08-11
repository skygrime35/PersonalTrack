package com.personaltrack.ui.common

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.personaltrack.data.settings.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import android.provider.Settings as SystemSettings

private const val FEEDBACK_HINT_DURATION_MS = 3_000L
private const val ANIMATION_MS = 180
private const val SLIDE_DISTANCE_DP = 24

/**
 * Hoistable state for a single transient confirmation hint (a small popup near the bottom of the
 * screen). Only one message is shown at a time — a new [show] replaces whatever is currently up.
 * Gated by [SettingsRepository.feedbackHintsEnabled]: build via [rememberFeedbackHintState] so
 * [show] is automatically a no-op while the setting is off, without every call site checking it.
 */
@Stable
class FeedbackHintState internal constructor(
    private val scope: CoroutineScope,
    private val enabled: () -> Boolean,
) {
    var message by mutableStateOf<String?>(null)
        private set

    private var dismissJob: Job? = null

    /**
     * Shows [text] for 3s, or does nothing if confirmation hints are disabled. [force] bypasses the
     * gate — meant only for the hints on/off toggle itself, whose own confirmation must show
     * regardless of the setting's not-yet-recomposed value at the moment of the click.
     */
    fun show(
        text: String,
        force: Boolean = false,
    ) {
        if (!force && !enabled()) return
        dismissJob?.cancel()
        message = text
        dismissJob =
            scope.launch {
                delay(FEEDBACK_HINT_DURATION_MS)
                message = null
            }
    }

    /** Dismisses the current hint immediately (tap-to-dismiss). */
    fun dismiss() {
        dismissJob?.cancel()
        message = null
    }
}

/** Creates a [FeedbackHintState] wired to [SettingsRepository.feedbackHintsEnabled]. */
@Composable
fun rememberFeedbackHintState(settings: SettingsRepository): FeedbackHintState {
    val scope = rememberCoroutineScope()
    val enabled by settings.feedbackHintsEnabled.collectAsStateWithLifecycle(initialValue = true)
    val enabledState = rememberUpdatedState(enabled)
    return remember(scope) { FeedbackHintState(scope) { enabledState.value } }
}

/**
 * Renders [state]'s current message, if any, as a small rounded pill: fade+slide in/out, auto-
 * dismissing after 3s (owned by [state]) and dismissible with a tap. Honors the system's "remove
 * animations" accessibility setting by skipping the slide and only fading.
 */
@Composable
fun FeedbackHintHost(
    state: FeedbackHintState,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val reduceMotion =
        remember {
            runCatching {
                SystemSettings.Global.getFloat(context.contentResolver, SystemSettings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
            }.getOrDefault(false)
        }
    val slideDistance = if (reduceMotion) 0 else SLIDE_DISTANCE_DP

    AnimatedVisibility(
        visible = state.message != null,
        modifier = modifier,
        enter = fadeIn(tween(ANIMATION_MS)) + slideInVertically(tween(ANIMATION_MS)) { slideDistance },
        exit = fadeOut(tween(ANIMATION_MS)) + slideOutVertically(tween(ANIMATION_MS)) { slideDistance },
    ) {
        val text = state.message
        if (text != null) {
            Surface(
                onClick = { state.dismiss() },
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.inverseSurface,
                contentColor = MaterialTheme.colorScheme.inverseOnSurface,
                shadowElevation = 4.dp,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            ) {
                Text(
                    text = text,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                )
            }
        }
    }
}
