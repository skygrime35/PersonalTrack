package com.personaltrack.ui.common

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import android.provider.Settings as SystemSettings

private fun readReduceMotion(context: Context): Boolean =
    runCatching {
        SystemSettings.Global.getFloat(context.contentResolver, SystemSettings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    }.getOrDefault(false)

/**
 * Whether the system's "remove animations" accessibility setting is on, detected via
 * [SystemSettings.Global.ANIMATOR_DURATION_SCALE] being 0. Shared by any composable that should
 * skip motion (slide/rotate) on transient UI and keep only a fade, or no animation at all.
 * Re-read on every [Lifecycle.Event.ON_RESUME] so a change made in system Settings while this
 * screen was backgrounded (Recents, Settings app) takes effect without needing a recomposition
 * trigger of its own.
 */
@Composable
fun rememberReduceMotion(): Boolean {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var reduceMotion by remember { mutableStateOf(readReduceMotion(context)) }

    DisposableEffect(lifecycleOwner) {
        val observer =
            LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) reduceMotion = readReduceMotion(context)
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    return reduceMotion
}
