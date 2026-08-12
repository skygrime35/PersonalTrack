package com.personaltrack.ui.common

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import android.provider.Settings as SystemSettings

/**
 * Whether the system's "remove animations" accessibility setting is on, detected via
 * [SystemSettings.Global.ANIMATOR_DURATION_SCALE] being 0. Shared by any composable that should
 * skip motion (slide/rotate) on transient UI and keep only a fade, or no animation at all.
 */
@Composable
fun rememberReduceMotion(): Boolean {
    val context = LocalContext.current
    return remember {
        runCatching {
            SystemSettings.Global.getFloat(context.contentResolver, SystemSettings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
        }.getOrDefault(false)
    }
}
