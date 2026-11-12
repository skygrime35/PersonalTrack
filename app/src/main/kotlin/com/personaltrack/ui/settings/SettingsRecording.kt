package com.personaltrack.ui.settings

import android.content.Intent
import android.os.PowerManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.core.content.getSystemService
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.personaltrack.R
import com.personaltrack.data.settings.RecommendedTrackingSettings
import com.personaltrack.data.settings.SettingsRepository
import com.personaltrack.ui.common.FeedbackHintState
import android.provider.Settings as SystemSettings

/** Opens [CustomizeScreen] (HUD-metric selection, legend units) — same clickable-row pattern as the
 *  History/Stats/OfflineMaps rows in [MapSection], but standalone right after [AppearanceSection]
 *  since it isn't specific to the Map section. */
@Composable
internal fun CustomizeRow(onClick: () -> Unit) {
    NavigationRow(label = stringResource(R.string.settings_customize_title), onClick = onClick, icon = Icons.Filled.Tune)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RecordingSection(
    viewModel: SettingsViewModel,
    feedbackHints: FeedbackHintState,
) {
    val context = LocalContext.current
    val intervalSeconds by viewModel.intervalSeconds.collectAsStateWithLifecycle()
    val autoPauseEnabled by viewModel.autoPauseEnabled.collectAsStateWithLifecycle()
    val ultraPrecisionEnabled by viewModel.ultraPrecisionEnabled.collectAsStateWithLifecycle()

    Column {
        Text(stringResource(R.string.settings_section_recording), style = MaterialTheme.typography.titleMedium)

        AnimatedVisibility(visible = !ultraPrecisionEnabled) {
            IntervalChoices(intervalSeconds, viewModel, feedbackHints)
        }

        SwitchSettingRow(
            label = stringResource(R.string.settings_auto_pause_label),
            checked = autoPauseEnabled,
            onCheckedChange = { checked ->
                viewModel.setAutoPauseEnabled(checked)
                feedbackHints.show(
                    context.getString(if (checked) R.string.settings_hint_auto_pause_on else R.string.settings_hint_auto_pause_off),
                )
            },
            modifier = Modifier.padding(top = 16.dp),
        )

        SwitchSettingRow(
            label = stringResource(R.string.settings_ultra_precision_label),
            checked = ultraPrecisionEnabled,
            onCheckedChange = { checked ->
                viewModel.setUltraPrecisionEnabled(checked)
                feedbackHints.show(
                    context.getString(
                        if (checked) R.string.settings_hint_ultra_precision_on else R.string.settings_hint_ultra_precision_off,
                    ),
                )
            },
            description = stringResource(R.string.settings_ultra_precision_desc),
            modifier = Modifier.padding(top = 16.dp),
        )

        RestoreRecommendedRow(viewModel, feedbackHints)

        BatteryOptimizationRow()
    }
}

/** The GPS interval radio group; hidden while ultra precision forces its own 1 s cadence. */
@Composable
private fun IntervalChoices(
    intervalSeconds: Int,
    viewModel: SettingsViewModel,
    feedbackHints: FeedbackHintState,
) {
    val context = LocalContext.current
    Column {
        Text(
            stringResource(R.string.settings_gps_interval_label),
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.padding(top = 12.dp),
        )
        Column(Modifier.selectableGroup().padding(top = 4.dp)) {
            SettingsRepository.INTERVAL_CHOICES.forEach { seconds ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .selectable(
                            selected = seconds == intervalSeconds,
                            role = Role.RadioButton,
                            onClick = {
                                viewModel.setIntervalSeconds(seconds)
                                feedbackHints.show(context.getString(R.string.settings_hint_interval_set, seconds))
                            },
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(
                        selected = seconds == intervalSeconds,
                        onClick = null,
                    )
                    Text(stringResource(R.string.settings_gps_interval_seconds, seconds))
                }
            }
        }
    }

}

/** The "Restore recommended settings" button and its confirmation, writing [RecommendedTrackingSettings]. */
@Composable
private fun RestoreRecommendedRow(
    viewModel: SettingsViewModel,
    feedbackHints: FeedbackHintState,
) {
    val context = LocalContext.current
    var confirming by remember { mutableStateOf(false) }
    OutlinedButton(
        onClick = { confirming = true },
        modifier = Modifier.padding(top = 16.dp).heightIn(min = 48.dp),
    ) {
        Text(stringResource(R.string.settings_restore_recommended_label))
    }
    if (confirming) {
        AlertDialog(
            onDismissRequest = { confirming = false },
            title = { Text(stringResource(R.string.settings_restore_recommended_title)) },
            text = {
                Text(stringResource(R.string.settings_restore_recommended_body, RecommendedTrackingSettings.INTERVAL_SECONDS))
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirming = false
                        viewModel.restoreRecommendedTrackingSettings()
                        feedbackHints.show(context.getString(R.string.settings_hint_recommended_restored))
                    },
                ) { Text(stringResource(R.string.settings_restore_confirm_action)) }
            },
            dismissButton = { TextButton(onClick = { confirming = false }) { Text(stringResource(R.string.settings_cancel)) } },
        )
    }
}

/** Reflects [PowerManager.isIgnoringBatteryOptimizations]; re-checked on ON_RESUME since the exemption
 *  is granted (or refused) from a system dialog this row navigates away to. */
@Composable
private fun BatteryOptimizationRow() {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val powerManager = remember { context.getSystemService<PowerManager>() }

    fun currentlyExempted() = powerManager?.isIgnoringBatteryOptimizations(context.packageName) == true

    var isExempted by remember { mutableStateOf(currentlyExempted()) }

    val exemptLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            isExempted = currentlyExempted()
        }

    DisposableEffect(lifecycleOwner) {
        val observer =
            LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) isExempted = currentlyExempted()
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Row(
        Modifier.fillMaxWidth().padding(top = 16.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.settings_battery_optimization_label), style = MaterialTheme.typography.bodyLarge)
            Text(
                stringResource(
                    if (isExempted) {
                        R.string.settings_battery_optimization_exempted
                    } else {
                        R.string.settings_battery_optimization_not_exempted
                    },
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (!isExempted) {
            OutlinedButton(
                onClick = {
                    exemptLauncher.launch(
                        Intent(SystemSettings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, "package:${context.packageName}".toUri()),
                    )
                },
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.settings_battery_optimization_exempt_action))
            }
        }
    }
}
