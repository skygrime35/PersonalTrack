package com.personaltrack.map

import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.expressions.Expression.eq
import org.maplibre.android.style.expressions.Expression.get
import org.maplibre.android.style.expressions.Expression.literal
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property.LINE_CAP_BUTT
import org.maplibre.android.style.layers.Property.LINE_JOIN_ROUND
import org.maplibre.android.style.layers.PropertyFactory.lineCap
import org.maplibre.android.style.layers.PropertyFactory.lineJoin
import org.maplibre.android.style.layers.PropertyValue

/**
 * The dashed-join twin of a track line layer: same source, same paint, but only the features
 * [tripFeaturesOf] marks as dashed joins ([DashedJoins]), whose geometry already is the dashes
 * ([DashedJoins.dashesOf]), drawn with butt caps so each dash keeps its length; the solid layer (and
 * the direction chevrons and flow on the trip source) filter them out ([solidFilter]). No
 * `line-dasharray`: MapLibre Native 13.4.1 drew a constant dash pattern as nothing at all on the
 * emulator (`AGENTS/errors/map/2026-10-12-dashed-join-not-drawn.md`). Allocates native objects:
 * exercised on the emulator; the dash geometry and the filter expressions are JVM-tested
 * (`DashedJoinsTest`).
 */
internal object DashedJoinLayers {
    /** Keeps the solid parts of the line (everything but a dashed join). */
    fun solidFilter(): Expression = eq(get(DashedJoins.PROPERTY), literal(false))

    /** Keeps only the dashed joins. */
    fun joinFilter(): Expression = eq(get(DashedJoins.PROPERTY), literal(true))

    fun idOf(layerId: String): String = "$layerId-dashed-join"

    /** The dashed join layer of the solid line layer [layerId] on [sourceId], painted with [paint]. */
    fun twin(
        layerId: String,
        sourceId: String,
        vararg paint: PropertyValue<*>,
    ): LineLayer =
        LineLayer(idOf(layerId), sourceId)
            .withProperties(*paint, lineCap(LINE_CAP_BUTT), lineJoin(LINE_JOIN_ROUND))
            .withFilter(joinFilter())
}
