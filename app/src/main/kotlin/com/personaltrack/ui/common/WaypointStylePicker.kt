package com.personaltrack.ui.common

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.personaltrack.R
import com.personaltrack.data.db.WaypointShape
import com.personaltrack.ui.map.WaypointPinBitmaps
import com.personaltrack.ui.theme.SlateSurfaceLight
import com.personaltrack.ui.theme.hexToComposeColor
import java.text.BreakIterator

/** Fixed, theme-independent pin color choices (see [WaypointPinBitmaps] for the bitmap they feed). */
private const val COLOR_RED = "#E53935"
private const val COLOR_ORANGE = "#FB8C00"
private const val COLOR_YELLOW = "#FDD835"
private const val COLOR_GREEN = "#43A047"
private const val COLOR_TURQUOISE = "#00ACC1"
private const val COLOR_BLUE = "#1E88E5"
private const val COLOR_PURPLE = "#8E24AA"

private val PALETTE_COLORS = listOf(COLOR_RED, COLOR_ORANGE, COLOR_YELLOW, COLOR_GREEN, COLOR_TURQUOISE, COLOR_BLUE, COLOR_PURPLE)

private const val SWATCH_SIZE_DP = 28
private const val SHAPE_PREVIEW_SIZE_DP = 32
private const val PREVIEW_SIZE_DP = 40
private const val DIMMED_ALPHA = 0.4f

/** The three pin-style fields [WaypointStylePicker] edits, bundled for callers that carry them across
 * a save boundary ([com.personaltrack.ui.record.MarkPointSheet.onSave],
 * [com.personaltrack.ui.record.RecordViewModel.saveWaypoint]). */
data class PinStyle(
    val colorHex: String? = null,
    val shape: WaypointShape = WaypointShape.CIRCLE,
    val emoji: String? = null,
)

/** Ordinal/name-based saver: [WaypointShape] is a plain enum, so [androidx.compose.runtime.saveable.rememberSaveable]
 * needs an explicit saver (same pattern as [com.personaltrack.ui.history.TripDetailScreen]'s `EditModeSaver`). */
val WaypointShapeSaver: Saver<WaypointShape, String> =
    Saver(
        save = { it.name },
        restore = { WaypointShape.valueOf(it) },
    )

/**
 * Shared pin-style editor: color (+ default), shape, or an emoji override. Used both at waypoint
 * creation ([com.personaltrack.ui.record.MarkPointSheet]) and edit time
 * ([com.personaltrack.ui.common.WaypointDetailSheet]'s EDIT mode) — [WaypointPinBitmaps] renders the
 * same bitmap this picker previews with, so what's shown here matches the pin drawn on the map exactly.
 *
 * An emoji, when non-blank, fully replaces the shape at display time (see
 * [com.personaltrack.data.db.WaypointEntity.emoji]'s contract): the color/shape rows stay visible but
 * dimmed rather than disappearing, and stay clickable — picking a shape while an emoji is set clears
 * the emoji (reverting to shape-based display); picking a color only updates the stored color, which
 * takes effect once the emoji is cleared.
 */
@Composable
fun WaypointStylePicker(
    colorHex: String?,
    shape: WaypointShape,
    emoji: String?,
    onChange: (colorHex: String?, shape: WaypointShape, emoji: String?) -> Unit,
) {
    val context = LocalContext.current
    val hasEmoji = !emoji.isNullOrBlank()
    val previewBitmap = remember(colorHex, shape, emoji) { WaypointPinBitmaps.render(context, colorHex, shape, emoji) }

    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Image(
                bitmap = previewBitmap.asImageBitmap(),
                contentDescription = null,
                modifier = Modifier.size(PREVIEW_SIZE_DP.dp),
            )
            Text(
                stringResource(R.string.waypoint_style_section),
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.padding(start = 8.dp),
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp).alpha(if (hasEmoji) DIMMED_ALPHA else 1f),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ColorSwatch(
                swatchColor = SlateSurfaceLight,
                selected = colorHex == null,
                onClick = { onChange(null, shape, emoji) },
            )
            PALETTE_COLORS.forEach { hex ->
                ColorSwatch(
                    swatchColor = hex.hexToComposeColor(),
                    selected = colorHex?.equals(hex, ignoreCase = true) == true,
                    onClick = { onChange(hex, shape, emoji) },
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp).alpha(if (hasEmoji) DIMMED_ALPHA else 1f),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            WaypointShape.entries.forEach { candidate ->
                ShapeSwatch(
                    colorHex = colorHex,
                    shape = candidate,
                    selected = !hasEmoji && shape == candidate,
                    onClick = { onChange(colorHex, candidate, null) },
                )
            }
        }

        OutlinedTextField(
            value = emoji ?: "",
            onValueChange = { input -> onChange(colorHex, shape, firstGrapheme(input)) },
            label = { Text(stringResource(R.string.waypoint_style_emoji_label)) },
            singleLine = true,
            trailingIcon = {
                if (hasEmoji) {
                    IconButton(onClick = { onChange(colorHex, shape, null) }) {
                        Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.waypoint_style_emoji_clear))
                    }
                }
            },
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        )
    }
}

@Composable
private fun ColorSwatch(
    swatchColor: Color,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val borderColor = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
    Box(
        modifier =
            Modifier
                .size(SWATCH_SIZE_DP.dp)
                .clip(CircleShape)
                .background(swatchColor)
                .border(width = if (selected) 2.dp else 1.dp, color = borderColor, shape = CircleShape)
                .clickable(onClick = onClick),
    )
}

@Composable
private fun ShapeSwatch(
    colorHex: String?,
    shape: WaypointShape,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val context = LocalContext.current
    val bitmap = remember(colorHex, shape) { WaypointPinBitmaps.render(context, colorHex, shape, null) }
    val borderColor = if (selected) MaterialTheme.colorScheme.primary else Color.Transparent
    Box(
        modifier =
            Modifier
                .size(SHAPE_PREVIEW_SIZE_DP.dp)
                .clip(RoundedCornerShape(8.dp))
                .border(width = 2.dp, color = borderColor, shape = RoundedCornerShape(8.dp))
                .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Image(bitmap = bitmap.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Fit)
    }
}

/**
 * Keeps the first Unicode grapheme cluster of [input] and drops the rest — a naive `take(1)`
 * (UTF-16 code unit) would split a multi-codepoint emoji (surrogate pair, ZWJ sequence, or a base
 * glyph + variation selector) in half, leaving an unrenderable fragment.
 */
private fun firstGrapheme(input: String): String? {
    if (input.isEmpty()) return null
    val iterator = BreakIterator.getCharacterInstance()
    iterator.setText(input)
    val end = iterator.next()
    if (end == BreakIterator.DONE) return null
    return input.substring(0, end)
}
