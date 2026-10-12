package com.personaltrack.map

import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.expressions.Expression.eq
import org.maplibre.android.style.expressions.Expression.get
import org.maplibre.android.style.expressions.Expression.literal
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property.LINE_CAP_BUTT
import org.maplibre.android.style.layers.Property.LINE_JOIN_ROUND
import org.maplibre.android.style.layers.PropertyFactory.lineCap
import org.maplibre.android.style.layers.PropertyFactory.lineDasharray
import org.maplibre.android.style.layers.PropertyFactory.lineJoin
import org.maplibre.android.style.layers.PropertyValue

/**
 * The dashed twin of a track line layer: same source, same paint, but only the features
 * [tripFeaturesOf] marks as dashed joins ([DashedJoins]), drawn with a dash pattern; the solid layer
 * filters them out ([solidFilter]). Two layers rather than a data-driven `line-dasharray`, whose
 * support on MapLibre Native 13.4 is not verified: a constant dash pattern on its own layer works on
 * every version. Allocates native objects: exercised on the emulator; the geometry split itself is
 * JVM-tested (`DashedJoinsTest`).
 */
internal object DashedJoinLayers {
    /** Dash and gap lengths, in line widths: long enough to read as a dashed line at every zoom. */
    private val DASH_PATTERN = arrayOf(1.6f, 1.4f)

    /** Keeps the solid parts of the line (everything but a dashed join). */
    fun solidFilter(): Expression = eq(get(DashedJoins.PROPERTY), literal(false))

    fun idOf(layerId: String): String = "$layerId-dashed-join"

    /** The dashed join layer of the solid line layer [layerId] on [sourceId], painted with [paint]. */
    fun twin(
        layerId: String,
        sourceId: String,
        vararg paint: PropertyValue<*>,
    ): LineLayer =
        LineLayer(idOf(layerId), sourceId)
            .withProperties(*paint, lineCap(LINE_CAP_BUTT), lineJoin(LINE_JOIN_ROUND), lineDasharray(DASH_PATTERN))
            .withFilter(eq(get(DashedJoins.PROPERTY), literal(true)))
}
