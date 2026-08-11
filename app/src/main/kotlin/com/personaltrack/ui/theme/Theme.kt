package com.personaltrack.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

// Design tokens — trail-green accent over neutral slate, light & dark.
val TrailGreen = Color(0xFF16A34A)
val TrailGreenBright = Color(0xFF4ADE80)
val SlateDark = Color(0xFF0F172A)
val SlateSurfaceDark = Color(0xFF1E293B)
val SlateLight = Color(0xFFF8FAFC)
val SlateSurfaceLight = Color(0xFFFFFFFF)
val AccentOrange = Color(0xFFF97316)
val DangerRed = Color(0xFFDC2626)

private val LightColors =
    lightColorScheme(
        primary = TrailGreen,
        onPrimary = Color.White,
        secondary = AccentOrange,
        background = SlateLight,
        surface = SlateSurfaceLight,
        error = DangerRed,
    )

private val DarkColors =
    darkColorScheme(
        primary = TrailGreenBright,
        onPrimary = SlateDark,
        secondary = AccentOrange,
        background = SlateDark,
        surface = SlateSurfaceDark,
        error = Color(0xFFF87171),
    )

@Composable
fun PersonalTrackTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        content = content,
    )
}
