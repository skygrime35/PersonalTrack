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

// primary (light only): TrailGreen against white onPrimary measures 3.30:1, below the 4.5:1 AA
// floor for the default M3 CTAs used across the app. This deepened shade restores AA (~5.02:1)
// without touching TrailGreen itself, which stays live as SplitPreviewRenderer's map paint color —
// a distinct token rather than a shared shift. Dark's primary (TrailGreenBright, ~10.25:1) is untouched.
val TrailGreenPrimaryLight = Color(0xFF15803D)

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

// secondaryContainer/onSecondaryContainer: the app's "selected" tint (GlobalMapScreen and
// HistoryScreen "Show on map" state) — a second, distinct tone from the same green family as
// primaryContainer rather than a reused value, so selection reads as its own state.
val SelectedContainerLight = Color(0xFFBBF7D0)
val OnSelectedContainerLight = Color(0xFF14532D)
val SelectedContainerDark = Color(0xFF14532D)
val OnSelectedContainerDark = Color(0xFFDCFCE7)

// tertiary/tertiaryContainer/onTertiaryContainer: orange-accent family, reserved for the "live
// recording" banner (HistoryScreen, StatsScreen) so it reads distinctly from the green
// primary/secondary roles instead of falling back to Material's baseline mauve tertiary.
val LiveTertiaryContainerLight = Color(0xFFFFEDD5)
val OnLiveTertiaryContainerLight = Color(0xFF7C2D12)
val LiveTertiaryContainerDark = Color(0xFF7C2D12)
val OnLiveTertiaryContainerDark = Color(0xFFFED7AA)

// Neutral surface/outline tokens: Material's baseline neutrals carry a violet tint even after the
// accent colors above are wired in. These are plain slate greys (no green or violet bias) so
// dividers, disabled text and variant surfaces stay neutral instead of drifting mauve.
val SurfaceVariantLight = Color(0xFFE2E8F0)
val OnSurfaceVariantLight = Color(0xFF334155)
val OutlineLight = Color(0xFF64748B)
val OutlineVariantLight = Color(0xFFCBD5E1)
val SurfaceVariantDark = Color(0xFF334155)
val OnSurfaceVariantDark = Color(0xFFCBD5E1)
val OutlineDark = Color(0xFF94A3B8)
val OutlineVariantDark = Color(0xFF475569)

val ErrorContainerLight = Color(0xFFFEE2E2)
val OnErrorContainerLight = Color(0xFF7F1D1D)
val ErrorContainerDark = Color(0xFF7F1D1D)
val OnErrorContainerDark = Color(0xFFFEE2E2)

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

/**
 * Fixed, theme-independent pin-color palette behind [com.personaltrack.ui.common.WaypointStylePicker]'s
 * color swatches (see [com.personaltrack.ui.map.WaypointPinBitmaps] for the bitmap they feed) — not
 * tied to [LightColors]/[DarkColors] above, so the same seven hexes read the same in light, dark and
 * satellite map modes. Shared so another palette editor (e.g. a future migration of
 * `ui/history/MergePreviewScreen.kt`'s own, currently separate, palette) can reuse the same swatches.
 */
object WaypointPalette {
    const val RED = "#E53935"
    const val ORANGE = "#FB8C00"
    const val YELLOW = "#FDD835"
    const val GREEN = "#43A047"
    const val TURQUOISE = "#00ACC1"
    const val BLUE = "#1E88E5"
    const val PURPLE = "#8E24AA"

    val COLORS = listOf(RED, ORANGE, YELLOW, GREEN, TURQUOISE, BLUE, PURPLE)
}

private val LightColors =
    lightColorScheme(
        primary = TrailGreenPrimaryLight,
        onPrimary = Color.White,
        primaryContainer = TrailGreenContainerLight,
        onPrimaryContainer = OnTrailGreenContainerLight,
        secondary = AccentOrangeLight,
        onSecondary = Color.White,
        secondaryContainer = SelectedContainerLight,
        onSecondaryContainer = OnSelectedContainerLight,
        tertiary = AccentOrangeLight,
        tertiaryContainer = LiveTertiaryContainerLight,
        onTertiaryContainer = OnLiveTertiaryContainerLight,
        background = SlateLight,
        // onBackground: left unset, M3's baseline falls back to a violet-tinted near-black — the same
        // mauve drift the neutral tokens above already correct for surface. Mirrored onSurface instead.
        onBackground = SlateDark,
        surface = SlateSurfaceLight,
        onSurface = SlateDark,
        surfaceVariant = SurfaceVariantLight,
        onSurfaceVariant = OnSurfaceVariantLight,
        outline = OutlineLight,
        outlineVariant = OutlineVariantLight,
        inverseSurface = SlateSurfaceDark,
        inverseOnSurface = SlateLight,
        error = DangerRed,
        // onError: left unset, M3's baseline default is still correct here (white), but made explicit
        // for the same reason onBackground now is — a verified, intentional value rather than a fallback.
        onError = Color.White,
        errorContainer = ErrorContainerLight,
        onErrorContainer = OnErrorContainerLight,
    )

private val DarkColors =
    darkColorScheme(
        primary = TrailGreenBright,
        onPrimary = SlateDark,
        primaryContainer = TrailGreenContainerDark,
        onPrimaryContainer = OnTrailGreenContainerDark,
        secondary = AccentOrangeDark,
        onSecondary = SlateDark,
        secondaryContainer = SelectedContainerDark,
        onSecondaryContainer = OnSelectedContainerDark,
        tertiary = AccentOrangeDark,
        tertiaryContainer = LiveTertiaryContainerDark,
        onTertiaryContainer = OnLiveTertiaryContainerDark,
        background = SlateDark,
        // onBackground: mirrors onSurface for the same reason as the light scheme above — M3's
        // unset default is a violet-tinted off-white, not this palette's neutral slate.
        onBackground = SlateLight,
        surface = SlateSurfaceDark,
        onSurface = SlateLight,
        surfaceVariant = SurfaceVariantDark,
        onSurfaceVariant = OnSurfaceVariantDark,
        outline = OutlineDark,
        outlineVariant = OutlineVariantDark,
        inverseSurface = SlateLight,
        inverseOnSurface = SlateDark,
        error = Color(0xFFF87171),
        // onError: SlateDark rather than M3's baseline maroon-black, matching this scheme's convention
        // of pairing bright accent colors (onPrimary, onSecondary) with SlateDark instead of pure black.
        onError = SlateDark,
        errorContainer = ErrorContainerDark,
        onErrorContainer = OnErrorContainerDark,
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
