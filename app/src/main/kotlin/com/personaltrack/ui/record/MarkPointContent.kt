package com.personaltrack.ui.record

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.personaltrack.R
import com.personaltrack.data.db.WaypointShape
import com.personaltrack.data.settings.MapMode
import com.personaltrack.ui.common.MediaActionRow
import com.personaltrack.ui.common.PinStyle
import com.personaltrack.ui.common.WaypointAdvancedSection
import com.personaltrack.ui.common.WaypointShapeSaver
import com.personaltrack.ui.common.WaypointStyleButton

/**
 * The sheet's form fields that are not media: text, pin style, and the Advanced overrides. Every
 * state is a `rememberSaveable` [MutableState] handed in from [rememberMarkPointFormState], so the
 * saved keys and their ordering are exactly those of the former inline declarations.
 *
 * The three Advanced fields stay `null` until the user actually overrides something: an untouched
 * timestamp must stay null so the ViewModel stamps the real save time, and untouched coordinates must
 * keep following the live fix instead of freezing at the moment the sheet opened.
 */
@Stable
internal class MarkPointFormState(
    nameState: MutableState<String>,
    noteState: MutableState<String>,
    colorState: MutableState<String?>,
    shapeState: MutableState<WaypointShape>,
    emojiState: MutableState<String?>,
    tsState: MutableState<Long?>,
    latState: MutableState<Double?>,
    lonState: MutableState<Double?>,
    /** Display-only stand-in for "now" while the timestamp is still untouched (the saved value is the ViewModel's own now). */
    val openedAtMillis: Long,
) {
    var name by nameState
    var note by noteState
    var pinColorHex by colorState
    var pinShape by shapeState
    var pinEmoji by emojiState
    var editedTs by tsState
    var movedLat by latState
    var movedLon by lonState

    val pinStyle: PinStyle get() = PinStyle(pinColorHex, pinShape, pinEmoji)
}

@Composable
internal fun rememberMarkPointFormState(): MarkPointFormState {
    val name = rememberSaveable { mutableStateOf("") }
    val note = rememberSaveable { mutableStateOf("") }
    val color = rememberSaveable { mutableStateOf<String?>(null) }
    val shape = rememberSaveable(stateSaver = WaypointShapeSaver) { mutableStateOf(WaypointShape.CIRCLE) }
    val emoji = rememberSaveable { mutableStateOf<String?>(null) }
    val ts = rememberSaveable { mutableStateOf<Long?>(null) }
    val lat = rememberSaveable { mutableStateOf<Double?>(null) }
    val lon = rememberSaveable { mutableStateOf<Double?>(null) }
    val openedAtMillis = rememberSaveable { System.currentTimeMillis() }
    return remember { MarkPointFormState(name, note, color, shape, emoji, ts, lat, lon, openedAtMillis) }
}

@Composable
internal fun MarkPointContent(
    form: MarkPointFormState,
    hasFix: Boolean,
    initialLat: Double,
    initialLon: Double,
    mapMode: MapMode,
    drafts: List<MediaDraft>,
    onDraftsChange: (List<MediaDraft>) -> Unit,
    onDiscardCapture: (String) -> Unit,
    onPhoto: () -> Unit,
    onVideo: () -> Unit,
    onGallery: () -> Unit,
    onCancel: () -> Unit,
    onSave: (name: String, note: String, style: PinStyle, ts: Long?, lat: Double, lon: Double) -> Unit,
) {
    Column(
        Modifier
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        if (!hasFix) {
            Text(
                stringResource(R.string.record_mark_no_fix),
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        NameAndNoteFields(form.name, { form.name = it }, form.note, { form.note = it }, hasFix)
        WaypointStyleButton(
            colorHex = form.pinColorHex,
            shape = form.pinShape,
            emoji = form.pinEmoji,
            onChange = { newColorHex, newShape, newEmoji ->
                form.pinColorHex = newColorHex
                form.pinShape = newShape
                form.pinEmoji = newEmoji
            },
        )
        MediaDraftList(drafts, onDraftsChange, onDiscardCapture)
        MediaActionRow(enabled = hasFix, onPhoto = onPhoto, onVideo = onVideo, onGallery = onGallery)
        // Gated on the fix like every other control here: without one there are no coordinates to
        // relocate from, and Save stays disabled anyway (SPECS must-have 6).
        if (hasFix) {
            WaypointAdvancedSection(
                timestamp = form.editedTs ?: form.openedAtMillis,
                onTimestampChange = { form.editedTs = it },
                lat = form.movedLat ?: initialLat,
                lon = form.movedLon ?: initialLon,
                pinStyle = form.pinStyle,
                mapMode = mapMode,
                onLocationChange = { newLat, newLon ->
                    form.movedLat = newLat
                    form.movedLon = newLon
                },
                modifier = Modifier.padding(top = 8.dp),
            )
        }
        SheetButtons(
            saveEnabled = hasFix && form.name.isNotBlank(),
            onCancel = onCancel,
            onSave = {
                onSave(
                    form.name.trim(),
                    form.note.trim(),
                    form.pinStyle,
                    form.editedTs,
                    form.movedLat ?: initialLat,
                    form.movedLon ?: initialLon,
                )
            },
        )
    }
}
