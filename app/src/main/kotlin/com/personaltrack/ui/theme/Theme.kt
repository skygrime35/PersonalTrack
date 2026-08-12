package com.personaltrack.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.graphics.Color

// Design tokens — trail-green accent over neutral slate, light & dark.
val TrailGreen = Color(0xFF16A34A)
val TrailGreenBright = Color(0xFF4ADE80)

// primaryContainer/onPrimaryContainer tokens: left unset, Material 3's default scheme falls back to
// a lavender container derived from the seed color, not this app's green accent — the "blue" FABs
// users otherwise see. Wired into both color schemes below.
val TrailGreenContainerLight = Color(0xFFDCFCE7)
val OnTrailGreenContainerLight = Color(0xFF14532D)
val TrailGreenContainerDark = Color(0xFF166534)
val OnTrailGreenContainerDark = Color(0xFFDCFCE7)

val SlateDark = Color(0xFF0F172A)
val SlateSurfaceDark = Color(0xFF1E293B)
val SlateLight = Color(0xFFF8FAFC)
val SlateSurfaceLight = Color(0xFFFFFFFF)

// AccentOrange is tuned per scheme: the dark-theme value fails ~3:1 contrast against a white
// light-theme surface, so light mode uses a deeper shade of the same hue instead of one shared value.
val AccentOrangeLight = Color(0xFFC2410C)
val AccentOrangeDark = Color(0xFFF97316)
val DangerRed = Color(0xFFDC2626)

// Map-layer tokens: native MapLibre paint properties take hex strings, not Compose Color, and
// can't read MaterialTheme at style-build time. These are still theme-owned single sources of
// truth — call sites derive their hex via [toMapLibreHex] instead of redeclaring literals.
val LocationPuckLight = Color(0xFF3B82F6)
val LocationPuckDark = Color(0xFF60A5FA)

/** Renders a Compose [Color] as the "#RRGGBB" hex string MapLibre paint properties expect. */
fun Color.toMapLibreHex(): String {
    val r = (red * 255).toInt()
    val g = (green * 255).toInt()
    val b = (blue * 255).toInt()
    return "#%02X%02X%02X".format(r, g, b)
}

/** Inverse of [toMapLibreHex]: parses a "#RRGGBB" string into a Compose [Color]. */
fun String.hexToComposeColor(): Color = Color(android.graphics.Color.parseColor(this))

private val LightColors =
    lightColorScheme(
        primary = TrailGreen,
        onPrimary = Color.White,
        primaryContainer = TrailGreenContainerLight,
        onPrimaryContainer = OnTrailGreenContainerLight,
        secondary = AccentOrangeLight,
        background = SlateLight,
        surface = SlateSurfaceLight,
        error = DangerRed,
    )

private val DarkColors =
    darkColorScheme(
        primary = TrailGreenBright,
        onPrimary = SlateDark,
        primaryContainer = TrailGreenContainerDark,
        onPrimaryContainer = OnTrailGreenContainerDark,
        secondary = AccentOrangeDark,
        background = SlateDark,
        surface = SlateSurfaceDark,
        error = Color(0xFFF87171),
    )

/**
 * Whether the app is currently rendering in dark mode, as resolved by [PersonalTrackTheme] from
 * the user's theme setting (system / light / dark — see [com.personaltrack.data.settings.ThemeMode]).
 * Map screens read this instead of [isSystemInDarkTheme] directly, so a forced light/dark choice in
 * Settings also drives which OpenFreeMap style ([com.personaltrack.map.MapStyles]) they load.
 */
val LocalAppDarkTheme = compositionLocalOf { false }

@Composable
fun PersonalTrackTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(LocalAppDarkTheme provides darkTheme) {
        MaterialTheme(
            colorScheme = if (darkTheme) DarkColors else LightColors,
            content = content,
        )
    }
}
