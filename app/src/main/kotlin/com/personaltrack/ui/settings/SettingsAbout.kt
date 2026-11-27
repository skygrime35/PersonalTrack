package com.personaltrack.ui.settings

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.personaltrack.R
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
internal fun BackupSection(
    onExport: () -> Unit,
    onRestore: () -> Unit,
) {
    Column {
        Text(stringResource(R.string.settings_section_backup), style = MaterialTheme.typography.titleMedium)

        // heightIn AFTER padding: the chain reads outer-to-inner, so a heightIn placed before the
        // padding would count the 4dp inside its 48dp minimum and leave the button surface at 44dp.
        Button(onClick = onExport, modifier = Modifier.fillMaxWidth().padding(top = 12.dp).heightIn(min = 48.dp)) {
            Text(stringResource(R.string.settings_export))
        }

        OutlinedButton(onClick = onRestore, modifier = Modifier.fillMaxWidth().padding(top = 8.dp).heightIn(min = 48.dp)) {
            Text(stringResource(R.string.settings_restore))
        }
    }
}

@Composable
internal fun AboutSection(context: Context) {
    val versionName =
        remember(context) {
            runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "?"
        }

    Column {
        Text(stringResource(R.string.settings_section_about), style = MaterialTheme.typography.titleMedium)
        Text(
            stringResource(R.string.settings_about_version, versionName),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(top = 8.dp),
        )
        Text(
            stringResource(R.string.settings_about_privacy),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(top = 4.dp),
        )

        // Map data: full credits; the maps also show them through MapLibre's "i" button (see TrackMap.kt).
        // Keep this list in step with the styles and modes that exist.
        Text(
            stringResource(R.string.settings_map_data_title),
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.padding(top = 12.dp),
        )
        Text(
            stringResource(R.string.settings_map_data_osm),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp),
        )
        Text(
            stringResource(R.string.settings_map_data_basemap),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            stringResource(R.string.settings_map_data_engine),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            stringResource(R.string.settings_map_data_terrain),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            stringResource(R.string.settings_map_data_satellite),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            stringResource(R.string.settings_map_data_ign),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

internal fun defaultBackupFileName(): String = "personaltrack-backup-${SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())}.zip"
