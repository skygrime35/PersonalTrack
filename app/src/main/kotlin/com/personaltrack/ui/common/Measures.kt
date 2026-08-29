package com.personaltrack.ui.common

import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import com.personaltrack.core.UnitSystem
import com.personaltrack.stats.MeasureFormatter
import java.util.Locale

/**
 * Current unit system (see [UnitSystem]), provided app-wide by the composition root from
 * `SettingsViewModel.unitSystem`. Defaults to METRIC when nothing provides it (previews, tests).
 */
val LocalUnitSystem = compositionLocalOf { UnitSystem.METRIC }

/**
 * A [MeasureFormatter] bound to the current Compose locale ([rememberAppLocale]) and
 * [LocalUnitSystem] — recomposes automatically when either changes.
 */
@Composable
fun rememberMeasureFormatter(): MeasureFormatter {
    val locale = rememberAppLocale()
    val units = LocalUnitSystem.current
    return remember(locale, units) { MeasureFormatter(locale, units) }
}

/**
 * The app's current display locale, read from [LocalConfiguration] — never `Locale.getDefault()`,
 * which would reflect the device locale rather than this app's per-app language override on API
 * 33+ (see `com.personaltrack.data.settings.AppLocale`'s KDoc).
 */
@Composable
fun rememberAppLocale(): Locale = LocalConfiguration.current.locales[0]
