package com.personaltrack.ui.map

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import com.personaltrack.data.db.WaypointShape
import com.personaltrack.ui.theme.SlateSurfaceDark
import com.personaltrack.ui.theme.SlateSurfaceLight
import com.personaltrack.ui.theme.toMapLibreHex
import kotlin.math.cos
import kotlin.math.sin
import android.graphics.Color as AndroidColor

/**
 * Bitmap generation for waypoint pins ([WaypointMarkerRenderer]'s `SymbolLayer` icons). MapLibre's
 * bundled fonts don't carry emoji glyphs, so a waypoint styled with one can't be a text/icon-image
 * expression the style engine draws itself — instead each distinct (color, shape, emoji)
 * combination is rasterized once here via [android.graphics.Canvas]/[Paint.drawText] and registered
 * as a named style image ([WaypointMarkerRenderer] handles the registration and caching by key).
 */
object WaypointPinBitmaps {
    /** Bitmap canvas side, in dp — large enough to fit a legible emoji glyph or a 5-point star. */
    private const val ICON_SIZE_DP = 28f

    /** Same absolute footprint as the pre-bitmap `CircleLayer` (`circleRadius`/`circleStrokeWidth`)
     * so an unstyled waypoint's CIRCLE pin renders visually equivalent to before. */
    private const val SHAPE_RADIUS_DP = 5f
    private const val STROKE_WIDTH_DP = 1.5f

    private const val EMOJI_TEXT_SIZE_DP = 18f

    private const val STAR_INNER_RATIO = 0.45f
    private const val SQUARE_HALF_RATIO = 0.9f
    private const val TRIANGLE_HALF_WIDTH_RATIO = 0.95f
    private const val TRIANGLE_BASE_Y_RATIO = 0.75f

    // Theme-owned tokens (see Theme.kt), same source the old CircleLayer paint properties used.
    private val DEFAULT_FILL_COLOR = SlateSurfaceLight.toMapLibreHex()
    private val STROKE_COLOR = SlateSurfaceDark.toMapLibreHex()

    /**
     * Stable, unique cache key for a (color, shape, emoji) combination — used both as the style
     * image name and as the feature's `pinIcon` property. An emoji, when present, fully overrides
     * shape/color at display time (matching [com.personaltrack.data.db.WaypointEntity.emoji]'s own
     * contract), so it alone determines the key. Blank/whitespace-only emoji is treated as absent
     * (e.g. a cleared text field that saved `""` instead of `null`). Hex is uppercased so `#ff5722`
     * and `#FF5722` share one bitmap/cache entry instead of silently duplicating it.
     */
    fun styleKey(
        colorHex: String?,
        shape: WaypointShape,
        emoji: String?,
    ): String {
        val trimmedEmoji = emoji?.trim()
        if (!trimmedEmoji.isNullOrEmpty()) return "emoji:$trimmedEmoji"
        val normalizedColor = colorHex?.trim()?.uppercase()?.takeIf { it.isNotEmpty() } ?: "default"
        return "shape:${shape.name}:$normalizedColor"
    }

    /** Rasterizes one pin. Android-only (Canvas/Paint/Bitmap) — not JVM unit-testable, see [styleKey]. */
    fun render(
        context: Context,
        colorHex: String?,
        shape: WaypointShape,
        emoji: String?,
    ): Bitmap {
        val density = context.resources.displayMetrics.density
        val sizePx = (ICON_SIZE_DP * density).toInt().coerceAtLeast(1)
        val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val cx = sizePx / 2f
        val cy = sizePx / 2f
        val trimmedEmoji = emoji?.trim()
        if (!trimmedEmoji.isNullOrEmpty()) {
            drawEmoji(canvas, cx, cy, trimmedEmoji, density)
        } else {
            drawShape(canvas, cx, cy, shape, colorHex, density)
        }
        return bitmap
    }

    private fun drawShape(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        shape: WaypointShape,
        colorHex: String?,
        density: Float,
    ) {
        val radiusPx = SHAPE_RADIUS_DP * density
        val strokePx = STROKE_WIDTH_DP * density
        val fillPaint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
                color = parseColorOrNull(colorHex) ?: AndroidColor.parseColor(DEFAULT_FILL_COLOR)
            }
        val strokePaint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = strokePx
                color = AndroidColor.parseColor(STROKE_COLOR)
            }
        val path = shapePath(cx, cy, radiusPx, shape)
        canvas.drawPath(path, fillPaint)
        canvas.drawPath(path, strokePaint)
    }

    private fun drawEmoji(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        emoji: String,
        density: Float,
    ) {
        val textPaint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                textSize = EMOJI_TEXT_SIZE_DP * density
                textAlign = Paint.Align.CENTER
            }
        // Baseline centered on cy via fontMetrics, not a naive `cy + textSize / 2` — ascent/descent
        // aren't symmetric around the baseline for every glyph/font.
        val metrics = textPaint.fontMetrics
        val baselineY = cy - (metrics.ascent + metrics.descent) / 2f
        canvas.drawText(emoji, cx, baselineY, textPaint)
    }

    /** Malformed user-entered hex (or null) falls back to the default color rather than crashing the render. */
    private fun parseColorOrNull(hex: String?): Int? = hex?.let { runCatching { AndroidColor.parseColor(it) }.getOrNull() }

    private fun shapePath(
        cx: Float,
        cy: Float,
        r: Float,
        shape: WaypointShape,
    ): Path =
        Path().apply {
            when (shape) {
                WaypointShape.CIRCLE -> addCircle(cx, cy, r, Path.Direction.CW)
                WaypointShape.SQUARE -> {
                    val half = r * SQUARE_HALF_RATIO
                    addRect(cx - half, cy - half, cx + half, cy + half, Path.Direction.CW)
                }
                WaypointShape.TRIANGLE -> {
                    val halfWidth = r * TRIANGLE_HALF_WIDTH_RATIO
                    val baseY = cy + r * TRIANGLE_BASE_Y_RATIO
                    moveTo(cx, cy - r)
                    lineTo(cx + halfWidth, baseY)
                    lineTo(cx - halfWidth, baseY)
                    close()
                }
                WaypointShape.DIAMOND -> {
                    moveTo(cx, cy - r)
                    lineTo(cx + r, cy)
                    lineTo(cx, cy + r)
                    lineTo(cx - r, cy)
                    close()
                }
                WaypointShape.STAR -> addStar(cx, cy, r)
            }
        }

    /** 5-point star, one point facing up — alternates outer/inner radius across 10 vertices. */
    private fun Path.addStar(
        cx: Float,
        cy: Float,
        outerRadius: Float,
    ) {
        val innerRadius = outerRadius * STAR_INNER_RATIO
        val points = 5
        val angleStep = Math.PI.toFloat() / points
        var angle = -Math.PI.toFloat() / 2f
        for (i in 0 until points * 2) {
            val radius = if (i % 2 == 0) outerRadius else innerRadius
            val x = cx + radius * cos(angle)
            val y = cy + radius * sin(angle)
            if (i == 0) moveTo(x, y) else lineTo(x, y)
            angle += angleStep
        }
        close()
    }
}
