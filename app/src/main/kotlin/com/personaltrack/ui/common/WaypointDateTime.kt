package com.personaltrack.ui.common

import android.text.format.DateFormat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Event
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.personaltrack.R
import com.personaltrack.data.settings.MapMode
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Pure date/time arithmetic behind the waypoint sheets' "Advanced" section — kept out of the
 * composables so the UTC/local-zone conversions Material 3's pickers demand are JVM-testable.
 *
 * The trap this exists for: [androidx.compose.material3.DatePickerState.selectedDateMillis] is
 * **UTC midnight of the picked calendar day**, not an instant in the user's zone. Feeding it back
 * as a waypoint timestamp would shift the waypoint by the UTC offset (and drop its time of day);
 * [withDate] recombines it with the local time of day instead.
 */
object WaypointDateTimeMath {
    /** UTC-midnight millis of [millis]' calendar day in [zone] — what `DatePicker` expects as its initial selection. */
    fun utcDateMillis(
        millis: Long,
        zone: ZoneId,
    ): Long = Instant.ofEpochMilli(millis).atZone(zone).toLocalDate().atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()

    /**
     * [millis] moved to the day the picker returned ([pickedUtcDateMillis], UTC midnight), keeping its
     * local time of day. A time of day that doesn't exist on the target day (DST spring-forward gap) is
     * pushed forward by the gap, `java.time`'s default resolution.
     */
    fun withDate(
        millis: Long,
        pickedUtcDateMillis: Long,
        zone: ZoneId,
    ): Long {
        val time = Instant.ofEpochMilli(millis).atZone(zone).toLocalTime()
        val date: LocalDate = Instant.ofEpochMilli(pickedUtcDateMillis).atZone(ZoneOffset.UTC).toLocalDate()
        return date.atTime(time).atZone(zone).toInstant().toEpochMilli()
    }

    /** [millis] moved to [hour]:[minute] on its own local day (same DST resolution as [withDate]). */
    fun withTime(
        millis: Long,
        hour: Int,
        minute: Int,
        zone: ZoneId,
    ): Long = Instant.ofEpochMilli(millis).atZone(zone).toLocalDate().atTime(hour, minute).atZone(zone).toInstant().toEpochMilli()

    /** Local hour-of-day of [millis], for the time picker's initial state. */
    fun hourOf(
        millis: Long,
        zone: ZoneId,
    ): Int = Instant.ofEpochMilli(millis).atZone(zone).hour

    /** Local minute-of-hour of [millis], for the time picker's initial state. */
    fun minuteOf(
        millis: Long,
        zone: ZoneId,
    ): Int = Instant.ofEpochMilli(millis).atZone(zone).minute
}

/** [formatWaypointDateTime]'s [DateTimeFormatter], cached per [Locale] instead of rebuilt on every call. */
private val waypointDateTimeFormatters = ConcurrentHashMap<Locale, DateTimeFormatter>()

/** Localized medium-date + short-time rendering of a waypoint timestamp (shared by the detail and edit sheets). */
fun formatWaypointDateTime(
    ts: Long,
    locale: Locale,
    zone: ZoneId = ZoneId.systemDefault(),
): String {
    val formatter =
        waypointDateTimeFormatters.getOrPut(locale) {
            DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT).withLocale(locale)
        }
    return Instant.ofEpochMilli(ts).atZone(zone).toLocalDateTime().format(formatter)
}

/**
 * Collapsible "Advanced" block shared by [com.personaltrack.ui.record.MarkPointSheet] (creation) and
 * [WaypointDetailSheet]'s EDIT mode: the waypoint's date/time and its position.
 *
 * [timestamp] is always a concrete instant for display; a creation sheet that hasn't been touched
 * passes "now" and keeps its own `null` marker so the ViewModel stamps the real save time instead —
 * see [com.personaltrack.ui.record.MarkPointSheet].
 *
 * [onLocationChange] fires only when the user confirms a new position in [WaypointRelocateDialog];
 * dismissing it leaves [lat]/[lon] untouched. [mapMode] is forwarded to that dialog so its map matches
 * the base-map style the caller is otherwise showing.
 *
 * The section label reuses `record_mark_advanced`: the block was introduced for the mark-point sheet
 * and the edit sheet shows it verbatim, so both share one key rather than duplicating the string.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WaypointAdvancedSection(
    timestamp: Long,
    onTimestampChange: (Long) -> Unit,
    lat: Double,
    lon: Double,
    pinStyle: PinStyle,
    mapMode: MapMode,
    onLocationChange: (lat: Double, lon: Double) -> Unit,
    modifier: Modifier = Modifier,
) {
    val zone = remember { ZoneId.systemDefault() }
    var expanded by rememberSaveable { mutableStateOf(false) }
    var showDatePicker by rememberSaveable { mutableStateOf(false) }
    var showTimePicker by rememberSaveable { mutableStateOf(false) }
    var showRelocate by rememberSaveable { mutableStateOf(false) }

    Column(modifier.fillMaxWidth()) {
        TextButton(onClick = { expanded = !expanded }, modifier = Modifier.padding(top = 4.dp)) {
            Text(stringResource(R.string.record_mark_advanced))
            Icon(
                if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                contentDescription = null,
                modifier = Modifier.padding(start = 4.dp),
            )
        }
        if (expanded) {
            WaypointAdvancedBody(
                timestamp = timestamp,
                lat = lat,
                lon = lon,
                onPickDate = { showDatePicker = true },
                onPickTime = { showTimePicker = true },
                onRelocate = { showRelocate = true },
            )
        }
    }

    if (showDatePicker) {
        WaypointDatePickerDialog(timestamp, zone, onTimestampChange, onDismiss = { showDatePicker = false })
    }

    if (showTimePicker) {
        WaypointTimePickerDialog(timestamp, zone, onTimestampChange, onDismiss = { showTimePicker = false })
    }

    if (showRelocate) {
        WaypointRelocateDialog(
            initialLat = lat,
            initialLon = lon,
            pinStyle = pinStyle,
            mapMode = mapMode,
            onConfirm = { newLat, newLon ->
                showRelocate = false
                onLocationChange(newLat, newLon)
            },
            onDismiss = { showRelocate = false },
        )
    }
}

@Composable
private fun WaypointAdvancedBody(
    timestamp: Long,
    lat: Double,
    lon: Double,
    onPickDate: () -> Unit,
    onPickTime: () -> Unit,
    onRelocate: () -> Unit,
) {
    val locale = rememberAppLocale()
    val zone = remember { ZoneId.systemDefault() }
    Text(
        stringResource(R.string.waypoint_datetime_label),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Text(
        formatWaypointDateTime(timestamp, locale, zone),
        style = MaterialTheme.typography.bodyMedium,
        modifier = Modifier.padding(top = 2.dp),
    )
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        OutlinedButton(onClick = { onPickDate() }, modifier = Modifier.weight(1f)) {
            Icon(Icons.Filled.Event, contentDescription = null, modifier = Modifier.size(18.dp))
            Text(stringResource(R.string.waypoint_datetime_date), modifier = Modifier.padding(start = 6.dp))
        }
        OutlinedButton(onClick = { onPickTime() }, modifier = Modifier.weight(1f)) {
            Icon(Icons.Filled.Schedule, contentDescription = null, modifier = Modifier.size(18.dp))
            Text(stringResource(R.string.waypoint_datetime_time), modifier = Modifier.padding(start = 6.dp))
        }
    }
    Text(
        stringResource(R.string.waypoint_coordinates, lat, lon),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 12.dp),
    )
    OutlinedButton(onClick = { onRelocate() }, modifier = Modifier.padding(top = 4.dp)) {
        Icon(Icons.Filled.Place, contentDescription = null, modifier = Modifier.size(18.dp))
        Text(stringResource(R.string.record_mark_relocate), modifier = Modifier.padding(start = 6.dp))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WaypointDatePickerDialog(
    timestamp: Long,
    zone: ZoneId,
    onTimestampChange: (Long) -> Unit,
    onDismiss: () -> Unit,
) {
    val state = rememberDatePickerState(initialSelectedDateMillis = WaypointDateTimeMath.utcDateMillis(timestamp, zone))
    DatePickerDialog(
        onDismissRequest = { onDismiss() },
        confirmButton = {
            TextButton(onClick = {
                state.selectedDateMillis?.let { onTimestampChange(WaypointDateTimeMath.withDate(timestamp, it, zone)) }
                onDismiss()
            }) {
                Text(stringResource(R.string.waypoint_datetime_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = { onDismiss() }) { Text(stringResource(R.string.waypoint_sheet_cancel)) }
        },
    ) {
        DatePicker(state = state)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WaypointTimePickerDialog(
    timestamp: Long,
    zone: ZoneId,
    onTimestampChange: (Long) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val state =
        rememberTimePickerState(
            initialHour = WaypointDateTimeMath.hourOf(timestamp, zone),
            initialMinute = WaypointDateTimeMath.minuteOf(timestamp, zone),
            is24Hour = DateFormat.is24HourFormat(context),
        )
    AlertDialog(
        onDismissRequest = { onDismiss() },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                TimePicker(state = state)
            }
        },
        confirmButton = {
            TextButton(onClick = {
                onTimestampChange(WaypointDateTimeMath.withTime(timestamp, state.hour, state.minute, zone))
                onDismiss()
            }) {
                Text(stringResource(R.string.waypoint_datetime_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = { onDismiss() }) { Text(stringResource(R.string.waypoint_sheet_cancel)) }
        },
    )
}
