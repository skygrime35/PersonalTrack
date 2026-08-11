package com.personaltrack.map

import android.graphics.Color
import androidx.core.graphics.ColorUtils
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.BackgroundLayer
import org.maplibre.android.style.layers.FillExtrusionLayer
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.PropertyValue

/**
 * Lightens the OpenFreeMap dark style at runtime.
 *
 * OpenFreeMap ships a single, nearly-black dark style with no intermediate variant, and there is
 * no second network endpoint to fetch a lighter one from (this app's only two allowed endpoints
 * are the base OpenFreeMap style and the Terrarium DEM tiles — see AGENTS.md). Mutating the
 * already-loaded [Style]'s paint properties in place is therefore the only way to get a softer
 * dark theme without adding network traffic.
 *
 * Only solid ([PropertyValue.isExpression] false) colors can be read back as an `Int` — MapLibre's
 * `*AsInt()`/`colorInt` accessors throw or log on expression-backed properties — so any layer whose
 * color is a zoom/data-driven expression is left untouched. That is a known, accepted limitation:
 * the lightening is partial on such layers, not incorrect.
 *
 * [org.maplibre.android.style.layers.SymbolLayer] (labels) is deliberately excluded: OpenFreeMap's
 * dark labels are already light-colored for contrast against the near-black background, and running
 * them through the same lift would wash them out.
 *
 * This is native MapLibre glue (mutates layers on the live [Style] object), so — like
 * [TrackRenderer] (see its class doc) — it is exempt from JVM unit testing and is verified on
 * device instead.
 */
object DarkStyleLightener {
    private const val LIGHTEN_FACTOR = 0.22f

    fun apply(
        style: Style,
        factor: Float = LIGHTEN_FACTOR,
    ) {
        for (layer in style.layers) {
            runCatching {
                when (layer) {
                    is BackgroundLayer ->
                        lightened(layer.backgroundColor, factor)?.let {
                            layer.setProperties(PropertyFactory.backgroundColor(it))
                        }

                    is FillLayer -> {
                        lightened(layer.fillColor, factor)?.let {
                            layer.setProperties(PropertyFactory.fillColor(it))
                        }
                        lightened(layer.fillOutlineColor, factor)?.let {
                            layer.setProperties(PropertyFactory.fillOutlineColor(it))
                        }
                    }

                    is LineLayer ->
                        lightened(layer.lineColor, factor)?.let {
                            layer.setProperties(PropertyFactory.lineColor(it))
                        }

                    is FillExtrusionLayer ->
                        lightened(layer.fillExtrusionColor, factor)?.let {
                            layer.setProperties(PropertyFactory.fillExtrusionColor(it))
                        }

                    else -> Unit
                }
            }
        }
    }

    /** Reads a solid color out of [property], lifted toward white by [factor], or null if unavailable. */
    private fun lightened(
        property: PropertyValue<String>,
        factor: Float,
    ): Int? {
        if (property.isExpression) return null
        val original = property.colorInt ?: return null
        val hsl = FloatArray(3)
        ColorUtils.colorToHSL(original, hsl)
        hsl[2] = hsl[2] + (1 - hsl[2]) * factor
        val lifted = ColorUtils.HSLToColor(hsl)
        return ColorUtils.setAlphaComponent(lifted, Color.alpha(original))
    }
}
