package com.personaltrack.ui.common

import android.graphics.PointF
import android.view.MotionEvent
import androidx.compose.runtime.getValue
import java.util.Locale

/**
 * The two screen-space decisions behind the drag, kept pure so they can be unit-tested without a
 * [MotionEvent] or a live map (everything else in the gesture is MapLibre projection work).
 */
object RelocateMath {
    /**
     * New screen position of the pin for a finger that started at [startFinger] with the pin at
     * [startPin] and is now at [finger]: the pin follows [gain] × the finger's travel, computed from
     * the gesture's start (never accumulated frame by frame — the pin's own movement would otherwise
     * feed back into the next delta).
     */
    fun dragged(
        startPin: PointF,
        startFinger: PointF,
        finger: PointF,
        gain: Float,
    ): PointF =
        PointF(
            startPin.x + (finger.x - startFinger.x) * gain,
            startPin.y + (finger.y - startFinger.y) * gain,
        )

    /** True when [touch] falls within [radiusPx] of [pinScreen] — the test that decides drag-the-pin vs pan-the-map. */
    fun isOnPin(
        pinScreen: PointF,
        touch: PointF,
        radiusPx: Float,
    ): Boolean {
        val dx = touch.x - pinScreen.x
        val dy = touch.y - pinScreen.y
        return dx * dx + dy * dy <= radiusPx * radiusPx
    }
}

/** Bounds a valid latitude/longitude pair, checked against [CoordinateInput.parse]'s result for each axis. */
internal const val LATITUDE_MAX = 90.0
internal const val LONGITUDE_MAX = 180.0

/** Decimal places shown/edited in the relocate dialog's latitude/longitude text fields. */
private const val COORDINATE_DECIMALS = 6

/**
 * Pure parsing behind the relocate dialog's latitude/longitude text fields, kept separate from any
 * [android.widget.EditText]/Compose state so it's unit-testable on its own.
 */
object CoordinateInput {
    /** Parses [text] as a decimal number, accepting both `,` and `.` as the decimal separator; `null` if it isn't one. */
    fun parse(text: String): Double? = text.trim().replace(',', '.').toDoubleOrNull()

    /** Formats [value] with [COORDINATE_DECIMALS] decimals, always with a `.` separator regardless of locale. */
    fun format(value: Double): String = String.format(Locale.US, "%.${COORDINATE_DECIMALS}f", value)
}

/**
 * The single rule deciding whether a touch landing on the map belongs to the coordinate editor
 * (dismiss it) or to the map (place the pin), kept out of the composable so a unit test can pin it.
 */
object CoordinateEditor {
    /**
     * True when the lat/lon editor owns the next touch on the map: it is open (a field holds focus,
     * so the on-screen keyboard belongs to it) *or* it still holds an edit nobody has applied.
     *
     * [fieldFocused] is the load-bearing half, and the one that used to be missing. [textEdited] —
     * `RelocateContent`'s `editingCoords` — only means "the text changed since the last apply", and
     * *every* apply clears it: the one behind the "Next" IME action, and the one the Latitude field's
     * own focus loss fires when the user moves to Longitude. So it is false through most of a live
     * editing session, keyboard up and all, which is exactly when a map tap was still being read as
     * "place the pin here". It stays ORed in because an *invalid* edit survives focus loss
     * (`applyTypedCoordinates` leaves it pending and clears nothing), and that pending edit should be
     * resolved by the same dismissing tap rather than by a pin jump.
     */
    fun ownsMapTouch(
        fieldFocused: Boolean,
        textEdited: Boolean,
    ): Boolean = fieldFocused || textEdited
}

/** A lat/lon pair for [PositionHistory], kept free of any MapLibre type so the undo/redo logic is plain-JVM testable. */
data class GeoPoint(val lat: Double, val lon: Double)

/**
 * Linear undo/redo history of pin placements behind [WaypointRelocateDialog]. [initial] is the
 * starting entry (a fresh history can never be undone past it); each tap, drag end (one entry per
 * drag, not per move), or applied coordinate edit calls [push]. [push] after one or more [undo]s
 * discards the abandoned redo branch, the usual linear-history rule — [undo]/[redo] themselves never
 * call [push], they only walk the existing entries.
 */
class PositionHistory(initial: GeoPoint) {
    private val entries = mutableListOf(initial)
    private var cursor = 0

    val current: GeoPoint get() = entries[cursor]
    val canUndo: Boolean get() = cursor > 0
    val canRedo: Boolean get() = cursor < entries.lastIndex

    /** Records [point] as the new current position, discarding any redo entries beyond the cursor. */
    fun push(point: GeoPoint) {
        while (entries.lastIndex > cursor) entries.removeAt(entries.lastIndex)
        entries.add(point)
        cursor = entries.lastIndex
    }

    /** Moves one step back and returns the position there, or `null` when [canUndo] is false. */
    fun undo(): GeoPoint? {
        if (!canUndo) return null
        cursor--
        return entries[cursor]
    }

    /** Moves one step forward and returns the position there, or `null` when [canRedo] is false. */
    fun redo(): GeoPoint? {
        if (!canRedo) return null
        cursor++
        return entries[cursor]
    }
}
