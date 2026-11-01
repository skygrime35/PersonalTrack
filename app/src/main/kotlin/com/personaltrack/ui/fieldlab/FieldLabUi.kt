package com.personaltrack.ui.fieldlab

import android.content.Context
import android.net.Uri
import android.text.format.Formatter
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.personaltrack.BuildConfig
import com.personaltrack.R
import com.personaltrack.data.AppContainer
import com.personaltrack.data.settings.AppLocale
import com.personaltrack.data.settings.RecordingSettings
import com.personaltrack.fieldlab.FieldLab
import com.personaltrack.fieldlab.RandomSettingsMode
import com.personaltrack.ui.settings.SwitchSettingRow
import kotlinx.coroutines.launch
import java.io.OutputStream
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Date

/**
 * Settings > Field test (preprod): the random settings mode switch, the combination in force and the next change, a
 * "change now" button, and the export of every field log. Shown only when [AppContainer.fieldLab] exists
 * (`BuildConfig.FIELD_LAB`).
 */
@Composable
fun FieldLabSection(container: AppContainer) {
    if (!BuildConfig.FIELD_LAB) return
    val lab = container.fieldLab ?: return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by lab.random.state.collectAsStateWithLifecycle(RandomSettingsMode.State(false, null))
    val current by container.settings.recordingSettings.collectAsStateWithLifecycle(null)
    var logs by remember { mutableStateOf(lab.files.all()) }
    LaunchedEffect(state) { logs = lab.files.all() }
    val exportAll =
        rememberZipExport(context, "fieldlogs") { out ->
            lab.exportAll(out)
            true
        }

    Column {
        Text(stringResource(R.string.field_lab_section), style = MaterialTheme.typography.titleMedium)
        SwitchSettingRow(
            label = stringResource(R.string.field_lab_random),
            description = stringResource(R.string.field_lab_random_description),
            checked = state.enabled,
            onCheckedChange = { on -> scope.launch { lab.random.setEnabled(on) } },
            modifier = Modifier.padding(top = 12.dp),
        )
        current?.let { Text(stringResource(R.string.field_lab_current, combinationLabel(it)), Modifier.padding(top = 8.dp)) }
        val next = state.nextChangeAtMillis
        if (state.enabled && next != null) {
            val time = DateFormat.getTimeInstance(DateFormat.SHORT, AppLocale.locale(context)).format(Date(next))
            Text(stringResource(R.string.field_lab_next_change, time), style = MaterialTheme.typography.bodySmall)
        }
        Text(
            stringResource(R.string.field_lab_logs, logs.size, Formatter.formatShortFileSize(context, logs.sumOf { it.length() })),
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(top = 8.dp),
        )
        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { scope.launch { lab.random.changeNow() } }) { Text(stringResource(R.string.field_lab_change_now)) }
            OutlinedButton(onClick = exportAll) { Text(stringResource(R.string.field_lab_export_all)) }
        }
    }
}

/** The trip detail's "export with field log" action, or null outside preprod. */
@Composable
fun rememberFieldTripExport(
    container: AppContainer,
    tripId: Long,
): (() -> Unit)? {
    if (!BuildConfig.FIELD_LAB) return null
    val lab: FieldLab = container.fieldLab ?: return null
    return rememberZipExport(LocalContext.current, "trip-$tripId") { out -> lab.exportTrip(tripId, out) }
}

@Composable
private fun combinationLabel(settings: RecordingSettings): String {
    val on = stringResource(R.string.state_on)
    val off = stringResource(R.string.state_off)
    return stringResource(
        R.string.field_lab_combination,
        settings.intervalSeconds,
        if (settings.ultraPrecision) on else off,
        if (settings.autoPause) on else off,
    )
}

/** A save-as flow for a ZIP named `<stem>-<timestamp>.zip`, written by [write]; the result is toasted. */
@Composable
private fun rememberZipExport(
    context: Context,
    stem: String,
    write: suspend (OutputStream) -> Boolean,
): () -> Unit {
    val scope = rememberCoroutineScope()
    val launcher =
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri: Uri? ->
            if (uri != null) {
                scope.launch {
                    val ok = runCatching { context.contentResolver.openOutputStream(uri)?.use { write(it) } ?: false }.getOrDefault(false)
                    val message = if (ok) R.string.field_lab_export_done else R.string.field_lab_export_failed
                    Toast.makeText(context, context.getString(message), Toast.LENGTH_SHORT).show()
                }
            }
        }
    return { launcher.launch("$stem-${SimpleDateFormat("yyyyMMdd-HHmm", java.util.Locale.US).format(Date())}.zip") }
}
