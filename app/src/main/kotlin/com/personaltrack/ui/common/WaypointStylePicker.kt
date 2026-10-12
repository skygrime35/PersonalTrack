package com.personaltrack.ui.common

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.personaltrack.R
import com.personaltrack.data.db.WaypointShape
import com.personaltrack.ui.map.WaypointPinBitmaps
import com.personaltrack.ui.theme.SlateSurfaceLight
import com.personaltrack.ui.theme.WaypointPalette
import com.personaltrack.ui.theme.hexToComposeColor
import java.text.BreakIterator

/** Maps a palette hex (or `null` for the theme-default swatch) to its accessibility label. */
private fun colorNameRes(hex: String?): Int =
    when (hex) {
        null -> R.string.waypoint_style_color_default
        WaypointPalette.RED -> R.string.waypoint_style_color_red
        WaypointPalette.ORANGE -> R.string.waypoint_style_color_orange
        WaypointPalette.YELLOW -> R.string.waypoint_style_color_yellow
        WaypointPalette.GREEN -> R.string.waypoint_style_color_green
        WaypointPalette.TURQUOISE -> R.string.waypoint_style_color_turquoise
        WaypointPalette.BLUE -> R.string.waypoint_style_color_blue
        WaypointPalette.PURPLE -> R.string.waypoint_style_color_purple
        else -> R.string.waypoint_style_color_default
    }

private fun WaypointShape.nameRes(): Int =
    when (this) {
        WaypointShape.CIRCLE -> R.string.waypoint_style_shape_circle
        WaypointShape.SQUARE -> R.string.waypoint_style_shape_square
        WaypointShape.TRIANGLE -> R.string.waypoint_style_shape_triangle
        WaypointShape.DIAMOND -> R.string.waypoint_style_shape_diamond
        WaypointShape.STAR -> R.string.waypoint_style_shape_star
    }

private const val SWATCH_SIZE_DP = 28
private const val SHAPE_PREVIEW_SIZE_DP = 32
private const val PREVIEW_SIZE_DP = 40
private const val BUTTON_PREVIEW_SIZE_DP = 32
private const val DIMMED_ALPHA = 0.4f

/** Minimum touch target (Android accessibility guideline) for the color/shape swatches below, whose
 * own visuals (28/32 dp) are smaller: each swatch keeps its compact look centered inside a target
 * this size, so the tap area meets the guideline without changing what's drawn. */
private const val SWATCH_TOUCH_TARGET_DP = 48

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
 * Compact, clickable summary of the current pin style (bitmap preview + "Pin style" label + edit
 * icon) that opens [WaypointStylePicker] in a [AlertDialog] instead of leaving it inline in the
 * sheet. Changes apply live via [onChange] as soon as they're made — there is no staged/cancelable
 * state, "Done" only dismisses the dialog. Used by both [com.personaltrack.ui.record.MarkPointSheet]
 * and [com.personaltrack.ui.common.WaypointDetailSheet]'s EDIT mode.
 */
@Composable
fun WaypointStyleButton(
    colorHex: String?,
    shape: WaypointShape,
    emoji: String?,
    onChange: (colorHex: String?, shape: WaypointShape, emoji: String?) -> Unit,
) {
    val context = LocalContext.current
    var showDialog by remember { mutableStateOf(false) }
    val previewBitmap = remember(colorHex, shape, emoji) { WaypointPinBitmaps.render(context, colorHex, shape, emoji) }
    val styleSummary =
        if (!emoji.isNullOrBlank()) {
            stringResource(R.string.waypoint_style_button_summary_emoji, emoji)
        } else {
            val colorName = stringResource(colorNameRes(colorHex))
            val shapeName = stringResource(shape.nameRes())
            stringResource(R.string.waypoint_style_button_summary_color, colorName, shapeName)
        }

    Row(
        modifier =
            Modifier.fillMaxWidth().clickable { showDialog = true }.semantics { stateDescription = styleSummary },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Image(
            bitmap = previewBitmap.asImageBitmap(),
            contentDescription = null,
            modifier = Modifier.size(BUTTON_PREVIEW_SIZE_DP.dp),
        )
        Text(
            stringResource(R.string.waypoint_style_section),
            style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.padding(start = 8.dp).weight(1f),
        )
        Icon(Icons.Filled.Edit, contentDescription = null)
    }

    if (showDialog) {
        AlertDialog(
            onDismissRequest = { showDialog = false },
            text = {
                WaypointStylePicker(colorHex = colorHex, shape = shape, emoji = emoji, onChange = onChange)
            },
            confirmButton = {
                TextButton(onClick = { showDialog = false }) {
                    Text(stringResource(R.string.waypoint_style_done))
                }
            },
        )
    }
}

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
@OptIn(ExperimentalLayoutApi::class) // FlowRow: experimental in the resolved foundation version.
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

    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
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

        ColorSwatchRow(colorHex, shape, emoji, hasEmoji, onChange)

        ShapeSwatchRow(colorHex, shape, hasEmoji, onChange)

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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ColorSwatchRow(
    colorHex: String?,
    shape: WaypointShape,
    emoji: String?,
    hasEmoji: Boolean,
    onChange: (colorHex: String?, shape: WaypointShape, emoji: String?) -> Unit,
) {
    FlowRow(
        modifier =
            Modifier.fillMaxWidth().padding(top = 8.dp).alpha(if (hasEmoji) DIMMED_ALPHA else 1f).selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(0.dp),
        verticalArrangement = Arrangement.spacedBy(0.dp),
    ) {
        // isNullOrBlank, not == null: the app itself only ever stores null or a palette hex,
        // but externally-written rows (backup restore, manual seeding) may carry "" — a blank
        // must still select the default swatch so the radio group never reads as "none selected".
        ColorSwatch(
            swatchColor = SlateSurfaceLight,
            contentDescription = stringResource(colorNameRes(null)),
            selected = colorHex.isNullOrBlank(),
            onClick = { onChange(null, shape, emoji) },
        )
        WaypointPalette.COLORS.forEach { hex ->
            ColorSwatch(
                swatchColor = hex.hexToComposeColor(),
                contentDescription = stringResource(colorNameRes(hex)),
                selected = colorHex?.equals(hex, ignoreCase = true) == true,
                onClick = { onChange(hex, shape, emoji) },
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ShapeSwatchRow(
    colorHex: String?,
    shape: WaypointShape,
    hasEmoji: Boolean,
    onChange: (colorHex: String?, shape: WaypointShape, emoji: String?) -> Unit,
) {
    FlowRow(
        modifier =
            Modifier.fillMaxWidth().padding(top = 8.dp).alpha(if (hasEmoji) DIMMED_ALPHA else 1f).selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(0.dp),
        verticalArrangement = Arrangement.spacedBy(0.dp),
    ) {
        WaypointShape.entries.forEach { candidate ->
            ShapeSwatch(
                colorHex = colorHex,
                shape = candidate,
                contentDescription = stringResource(candidate.nameRes()),
                selected = !hasEmoji && shape == candidate,
                onClick = { onChange(colorHex, candidate, null) },
            )
        }
    }
}

/**
 * The [selectable] interactive zone is the full [SWATCH_TOUCH_TARGET_DP] box (accessibility minimum);
 * the visible swatch stays [SWATCH_SIZE_DP], centered inside it, so the compact look is unchanged.
 */
@Composable
private fun ColorSwatch(
    swatchColor: Color,
    contentDescription: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val borderColor = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
    Box(
        modifier =
            Modifier
                .size(SWATCH_TOUCH_TARGET_DP.dp)
                .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
                .semantics { this.contentDescription = contentDescription },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier =
                Modifier
                    .size(SWATCH_SIZE_DP.dp)
                    .clip(CircleShape)
                    .background(swatchColor)
                    .border(width = if (selected) 2.dp else 1.dp, color = borderColor, shape = CircleShape),
        )
    }
}

/**
 * Same 48 dp touch-target-around-compact-visual pattern as [ColorSwatch] — see
 * [SWATCH_TOUCH_TARGET_DP].
 */
@Composable
private fun ShapeSwatch(
    colorHex: String?,
    shape: WaypointShape,
    contentDescription: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val context = LocalContext.current
    val bitmap = remember(colorHex, shape) { WaypointPinBitmaps.render(context, colorHex, shape, null) }
    val borderColor = if (selected) MaterialTheme.colorScheme.primary else Color.Transparent
    Box(
        modifier =
            Modifier
                .size(SWATCH_TOUCH_TARGET_DP.dp)
                .selectable(selected = selected, role = Role.RadioButton, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier =
                Modifier
                    .size(SHAPE_PREVIEW_SIZE_DP.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .border(width = 2.dp, color = borderColor, shape = RoundedCornerShape(8.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Image(bitmap = bitmap.asImageBitmap(), contentDescription = contentDescription, contentScale = ContentScale.Fit)
        }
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
