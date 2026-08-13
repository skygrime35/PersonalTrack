package com.personaltrack.ui.settings

import android.content.Context
import android.content.Intent
import android.os.PowerManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.getSystemService
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.personaltrack.R
import com.personaltrack.data.AppContainer
import com.personaltrack.data.backup.BackupManager
import com.personaltrack.data.settings.ChunkSizeChoice
import com.personaltrack.data.settings.DirectionDisplay
import com.personaltrack.data.settings.DownloadConnection
import com.personaltrack.data.settings.SettingsRepository
import com.personaltrack.data.settings.Terrain3dDownloadMode
import com.personaltrack.data.settings.ThemeMode
import com.personaltrack.map.ContentProgress
import com.personaltrack.ui.common.FeedbackHintHost
import com.personaltrack.ui.common.FeedbackHintState
import com.personaltrack.ui.common.rememberFeedbackHintState
import com.personaltrack.ui.offline.formatBytes
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import android.provider.Settings as SystemSettings

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    container: AppContainer,
    onOpenOfflineMaps: () -> Unit,
) {
    val context = LocalContext.current
    val viewModel: SettingsViewModel =
        viewModel(
            factory =
                viewModelFactory {
                    initializer {
                        SettingsViewModel(
                            container.settings,
                            BackupManager(context.applicationContext, container.database),
                            container.corridorPrefetchManager,
                        )
                    }
                },
        )

    val snackbarHostState = remember { SnackbarHostState() }
    val feedbackHints = rememberFeedbackHintState(container.settings)
    var showRestoreConfirm by remember { mutableStateOf(false) }
    var showRestartRequired by remember { mutableStateOf(false) }

    val exportLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
            val stream = uri?.let { context.contentResolver.openOutputStream(it) }
            if (stream != null) viewModel.exportBackup(stream)
        }
    val restoreLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            val stream = uri?.let { context.contentResolver.openInputStream(it) }
            if (stream != null) viewModel.restoreBackup(stream)
        }

    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) {
                SettingsEvent.ExportSuccess -> snackbarHostState.showSnackbar(context.getString(R.string.settings_export_success))
                is SettingsEvent.ExportFailure ->
                    snackbarHostState.showSnackbar(context.getString(R.string.settings_export_failure, event.reason))
                is SettingsEvent.RestoreInvalid -> snackbarHostState.showSnackbar(event.reason)
                SettingsEvent.RestoreRestartRequired -> showRestartRequired = true
            }
        }
    }

    Box(Modifier.fillMaxSize()) {
        Scaffold(
            topBar = { TopAppBar(title = { Text(stringResource(R.string.settings_title)) }) },
            snackbarHost = { SnackbarHost(snackbarHostState) { Snackbar(it) } },
        ) { padding ->
            Column(
                Modifier
                    .padding(padding)
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(24.dp),
            ) {
                AppearanceSection(viewModel, feedbackHints)
                HorizontalDivider()
                RecordingSection(viewModel, feedbackHints)
                HorizontalDivider()
                MapSection(viewModel, feedbackHints, onOpenOfflineMaps)
                HorizontalDivider()
                Terrain3dDownloadsSection(viewModel, feedbackHints)
                HorizontalDivider()
                HintsSection(viewModel, feedbackHints)
                HorizontalDivider()
                BackupSection(
                    onExport = { exportLauncher.launch(defaultBackupFileName()) },
                    onRestore = { showRestoreConfirm = true },
                )
                HorizontalDivider()
                AboutSection(context = context)
            }
        }

        FeedbackHintHost(
            state = feedbackHints,
            modifier = Modifier.align(Alignment.BottomCenter).systemBarsPadding().padding(bottom = 24.dp),
        )
    }

    if (showRestoreConfirm) {
        AlertDialog(
            onDismissRequest = { showRestoreConfirm = false },
            title = { Text(stringResource(R.string.settings_restore_confirm_title)) },
            text = { Text(stringResource(R.string.settings_restore_confirm_body)) },
            confirmButton = {
                TextButton(onClick = {
                    showRestoreConfirm = false
                    restoreLauncher.launch(arrayOf("application/zip", "application/octet-stream", "*/*"))
                }) { Text(stringResource(R.string.settings_restore_confirm_action)) }
            },
            dismissButton = { TextButton(onClick = { showRestoreConfirm = false }) { Text(stringResource(R.string.settings_cancel)) } },
        )
    }

    if (showRestartRequired) {
        // No dismiss path is intentional, not an oversight: the restore already swapped the database
        // file on disk (see restartApp()'s doc comment), so the AppContainer's Room handle in this
        // process is stale. Letting the user defer would mean reading/writing through that stale
        // handle before the process relaunches, risking a crash or corrupting the just-restored data.
        AlertDialog(
            onDismissRequest = { },
            title = { Text(stringResource(R.string.settings_restart_required_title)) },
            text = {
                Column {
                    Text(stringResource(R.string.settings_restart_required_body))
                    Text(
                        "Continuing without restarting risks corrupting the restored data, " +
                            "so this can't be postponed.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { restartApp(context) }) { Text(stringResource(R.string.settings_restart_now)) }
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AppearanceSection(
    viewModel: SettingsViewModel,
    feedbackHints: FeedbackHintState,
) {
    val context = LocalContext.current
    val themeMode by viewModel.themeMode.collectAsStateWithLifecycle()

    Column {
        Text(stringResource(R.string.settings_section_appearance), style = MaterialTheme.typography.titleMedium)

        Text(
            stringResource(R.string.settings_theme_label),
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.padding(top = 12.dp),
        )
        Text(
            stringResource(R.string.settings_theme_desc),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
            THEME_MODE_CHOICES.forEachIndexed { index, choice ->
                SegmentedButton(
                    selected = choice == themeMode,
                    onClick = {
                        viewModel.setThemeMode(choice)
                        feedbackHints.show(context.getString(themeModeHintRes(choice)))
                    },
                    shape = SegmentedButtonDefaults.itemShape(index, THEME_MODE_CHOICES.size),
                ) {
                    Text(stringResource(themeModeLabelRes(choice)))
                }
            }
        }
    }
}

private val THEME_MODE_CHOICES = listOf(ThemeMode.SYSTEM, ThemeMode.LIGHT, ThemeMode.DARK)

private fun themeModeLabelRes(mode: ThemeMode): Int =
    when (mode) {
        ThemeMode.SYSTEM -> R.string.settings_theme_system
        ThemeMode.LIGHT -> R.string.settings_theme_light
        ThemeMode.DARK -> R.string.settings_theme_dark
    }

private fun themeModeHintRes(mode: ThemeMode): Int =
    when (mode) {
        ThemeMode.SYSTEM -> R.string.settings_hint_theme_system
        ThemeMode.LIGHT -> R.string.settings_hint_theme_light
        ThemeMode.DARK -> R.string.settings_hint_theme_dark
    }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RecordingSection(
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
            Column {
                Text(
                    stringResource(R.string.settings_gps_interval_label),
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.padding(top = 12.dp),
                )
                Text(
                    stringResource(R.string.settings_gps_interval_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Column(Modifier.selectableGroup().padding(top = 4.dp)) {
                    SettingsRepository.INTERVAL_CHOICES.forEach { seconds ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .selectable(
                                    selected = seconds == intervalSeconds,
                                    onClick = {
                                        viewModel.setIntervalSeconds(seconds)
                                        feedbackHints.show(context.getString(R.string.settings_hint_interval_set, seconds))
                                    },
                                ),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(
                                selected = seconds == intervalSeconds,
                                onClick = {
                                    viewModel.setIntervalSeconds(seconds)
                                    feedbackHints.show(context.getString(R.string.settings_hint_interval_set, seconds))
                                },
                            )
                            Text(stringResource(R.string.settings_gps_interval_seconds, seconds))
                        }
                    }
                }
            }
        }

        Row(
            Modifier.fillMaxWidth().padding(top = 16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.settings_auto_pause_label), style = MaterialTheme.typography.bodyLarge)
                Text(
                    stringResource(R.string.settings_auto_pause_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(
                checked = autoPauseEnabled,
                onCheckedChange = { checked ->
                    viewModel.setAutoPauseEnabled(checked)
                    feedbackHints.show(
                        context.getString(if (checked) R.string.settings_hint_auto_pause_on else R.string.settings_hint_auto_pause_off),
                    )
                },
            )
        }

        Row(
            Modifier.fillMaxWidth().padding(top = 16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.settings_ultra_precision_label), style = MaterialTheme.typography.bodyLarge)
                Text(
                    stringResource(R.string.settings_ultra_precision_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(
                checked = ultraPrecisionEnabled,
                onCheckedChange = { checked ->
                    viewModel.setUltraPrecisionEnabled(checked)
                    feedbackHints.show(
                        context.getString(
                            if (checked) R.string.settings_hint_ultra_precision_on else R.string.settings_hint_ultra_precision_off,
                        ),
                    )
                },
            )
        }

        BatteryOptimizationRow()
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
            OutlinedButton(onClick = {
                exemptLauncher.launch(
                    Intent(SystemSettings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, "package:${context.packageName}".toUri()),
                )
            }) {
                Text(stringResource(R.string.settings_battery_optimization_exempt_action))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MapSection(
    viewModel: SettingsViewModel,
    feedbackHints: FeedbackHintState,
    onOpenOfflineMaps: () -> Unit,
) {
    val context = LocalContext.current
    val tracesAboveRoads by viewModel.tracesAboveRoads.collectAsStateWithLifecycle()
    val directionDisplay by viewModel.directionDisplay.collectAsStateWithLifecycle()

    Column {
        Text(stringResource(R.string.settings_section_map), style = MaterialTheme.typography.titleMedium)

        Row(
            Modifier.fillMaxWidth().padding(top = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.settings_tracks_over_roads_label), style = MaterialTheme.typography.bodyLarge)
                Text(
                    stringResource(R.string.settings_tracks_over_roads_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(
                checked = tracesAboveRoads,
                onCheckedChange = { checked ->
                    viewModel.setTracesAboveRoads(checked)
                    feedbackHints.show(
                        context.getString(
                            if (checked) R.string.settings_hint_tracks_on_top_on else R.string.settings_hint_tracks_on_top_off,
                        ),
                    )
                },
            )
        }

        Text(
            stringResource(R.string.settings_direction_display_label),
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.padding(top = 16.dp),
        )
        Text(
            stringResource(R.string.settings_direction_display_desc),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
            DIRECTION_DISPLAY_CHOICES.forEachIndexed { index, choice ->
                SegmentedButton(
                    selected = choice == directionDisplay,
                    onClick = {
                        viewModel.setDirectionDisplay(choice)
                        feedbackHints.show(context.getString(directionDisplayHintRes(choice)))
                    },
                    shape = SegmentedButtonDefaults.itemShape(index, DIRECTION_DISPLAY_CHOICES.size),
                ) {
                    Text(stringResource(directionDisplayLabelRes(choice)))
                }
            }
        }

        Row(
            Modifier.fillMaxWidth().clickable(onClick = onOpenOfflineMaps).padding(top = 16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.offline_title), style = MaterialTheme.typography.bodyLarge)
                Text(
                    stringResource(R.string.settings_offline_maps_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null)
        }
    }
}

private val DIRECTION_DISPLAY_CHOICES =
    listOf(DirectionDisplay.OFF, DirectionDisplay.CHEVRONS, DirectionDisplay.ANIMATED, DirectionDisplay.BOTH)

private fun directionDisplayLabelRes(mode: DirectionDisplay): Int =
    when (mode) {
        DirectionDisplay.OFF -> R.string.settings_direction_display_off
        DirectionDisplay.CHEVRONS -> R.string.settings_direction_display_chevrons
        DirectionDisplay.ANIMATED -> R.string.settings_direction_display_animated
        DirectionDisplay.BOTH -> R.string.settings_direction_display_both
    }

private fun directionDisplayHintRes(mode: DirectionDisplay): Int =
    when (mode) {
        DirectionDisplay.OFF -> R.string.settings_hint_direction_display_off
        DirectionDisplay.CHEVRONS -> R.string.settings_hint_direction_display_chevrons
        DirectionDisplay.ANIMATED -> R.string.settings_hint_direction_display_animated
        DirectionDisplay.BOTH -> R.string.settings_hint_direction_display_both
    }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Terrain3dDownloadsSection(
    viewModel: SettingsViewModel,
    feedbackHints: FeedbackHintState,
) {
    val context = LocalContext.current
    val mode by viewModel.terrain3dDownloadMode.collectAsStateWithLifecycle()
    val connection by viewModel.downloadConnection.collectAsStateWithLifecycle()
    val corridorRadiusMeters by viewModel.corridorRadiusMeters.collectAsStateWithLifecycle()
    val chunkSizeChoice by viewModel.chunkSizeChoice.collectAsStateWithLifecycle()
    val corridorDemMaxZoom by viewModel.corridorDemMaxZoom.collectAsStateWithLifecycle()
    val storageCapBytes by viewModel.storageCapBytes.collectAsStateWithLifecycle()
    val progress by viewModel.corridorProgress.collectAsStateWithLifecycle()
    var advancedExpanded by remember { mutableStateOf(false) }
    var showDownloadAllConfirm by remember { mutableStateOf(false) }
    var showClearConfirm by remember { mutableStateOf(false) }

    Column {
        Text(stringResource(R.string.settings_section_3d_downloads), style = MaterialTheme.typography.titleMedium)

        // ASK (the pre-first-access default) intentionally matches neither segment here — it is only
        // ever resolved by the Terrain3dScreen first-access dialog, never re-selectable from Settings.
        Text(
            stringResource(R.string.settings_3d_downloads_mode_label),
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.padding(top = 12.dp),
        )
        Text(
            stringResource(R.string.settings_3d_downloads_mode_desc),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
            TERRAIN3D_MODE_CHOICES.forEachIndexed { index, choice ->
                SegmentedButton(
                    selected = choice == mode,
                    onClick = {
                        viewModel.setTerrain3dDownloadMode(choice)
                        feedbackHints.show(context.getString(terrain3dModeHintRes(choice)))
                    },
                    shape = SegmentedButtonDefaults.itemShape(index, TERRAIN3D_MODE_CHOICES.size),
                ) {
                    Text(stringResource(terrain3dModeLabelRes(choice)))
                }
            }
        }

        Row(
            Modifier.fillMaxWidth().padding(top = 16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.settings_3d_downloads_connection_label), style = MaterialTheme.typography.bodyLarge)
                Text(
                    stringResource(R.string.settings_3d_downloads_connection_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(
                checked = connection == DownloadConnection.WIFI_ONLY,
                onCheckedChange = { wifiOnly ->
                    val newConnection = if (wifiOnly) DownloadConnection.WIFI_ONLY else DownloadConnection.ANY
                    viewModel.setDownloadConnection(newConnection)
                    feedbackHints.show(
                        context.getString(
                            if (wifiOnly) R.string.settings_hint_3d_connection_wifi else R.string.settings_hint_3d_connection_any,
                        ),
                    )
                },
            )
        }

        Text(
            stringResource(
                R.string.settings_3d_downloads_storage_used,
                formatBytes(progress.totalReadyBytes),
                formatBytes(progress.capBytes),
            ),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(top = 16.dp),
        )

        progress.currentChunkKey?.let { key ->
            val fraction = corridorChunkFraction(progress.currentChunkProgress)
            Text(
                stringResource(R.string.settings_3d_downloads_current_chunk, key),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 8.dp),
            )
            if (fraction != null) {
                LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
            } else {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
            }
        }

        Button(onClick = { showDownloadAllConfirm = true }, modifier = Modifier.fillMaxWidth().padding(top = 16.dp)) {
            Text(stringResource(R.string.settings_3d_downloads_download_all))
        }

        OutlinedButton(onClick = { showClearConfirm = true }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
            Text(stringResource(R.string.settings_3d_downloads_clear))
        }

        Row(
            Modifier.fillMaxWidth().clickable { advancedExpanded = !advancedExpanded }.padding(top = 16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(R.string.settings_3d_downloads_advanced), style = MaterialTheme.typography.bodyLarge)
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null)
        }

        AnimatedVisibility(visible = advancedExpanded) {
            Column {
                Text(
                    stringResource(R.string.settings_3d_downloads_corridor_radius_label),
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.padding(top = 12.dp),
                )
                Text(
                    stringResource(R.string.settings_3d_downloads_corridor_radius_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Column(Modifier.selectableGroup().padding(top = 4.dp)) {
                    CORRIDOR_RADIUS_CHOICES.forEach { meters ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .selectable(
                                    selected = meters == corridorRadiusMeters,
                                    onClick = { viewModel.setCorridorRadiusMeters(meters) },
                                ),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(
                                selected = meters == corridorRadiusMeters,
                                onClick = { viewModel.setCorridorRadiusMeters(meters) },
                            )
                            Text(stringResource(R.string.settings_3d_downloads_corridor_radius_meters, meters))
                        }
                    }
                }

                Text(
                    stringResource(R.string.settings_3d_downloads_chunk_size_label),
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.padding(top = 16.dp),
                )
                Text(
                    stringResource(R.string.settings_3d_downloads_chunk_size_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
                    CHUNK_SIZE_CHOICES.forEachIndexed { index, choice ->
                        SegmentedButton(
                            selected = choice == chunkSizeChoice,
                            onClick = { viewModel.setChunkSizeChoice(choice) },
                            shape = SegmentedButtonDefaults.itemShape(index, CHUNK_SIZE_CHOICES.size),
                        ) {
                            Text(stringResource(chunkSizeLabelRes(choice)))
                        }
                    }
                }

                Text(
                    stringResource(R.string.settings_3d_downloads_relief_quality_label),
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.padding(top = 16.dp),
                )
                Text(
                    stringResource(R.string.settings_3d_downloads_relief_quality_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Column(Modifier.selectableGroup().padding(top = 4.dp)) {
                    (SettingsRepository.MIN_CORRIDOR_DEM_MAX_ZOOM..SettingsRepository.MAX_CORRIDOR_DEM_MAX_ZOOM).forEach { zoom ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .selectable(
                                    selected = zoom == corridorDemMaxZoom,
                                    onClick = { viewModel.setCorridorDemMaxZoom(zoom) },
                                ),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = zoom == corridorDemMaxZoom, onClick = { viewModel.setCorridorDemMaxZoom(zoom) })
                            Text(stringResource(R.string.settings_3d_downloads_relief_quality_zoom, zoom))
                        }
                    }
                }
                Text(
                    stringResource(R.string.settings_3d_downloads_relief_quality_warning),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
                )

                Text(
                    stringResource(R.string.settings_3d_downloads_storage_cap_label),
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.padding(top = 16.dp),
                )
                Text(
                    stringResource(R.string.settings_3d_downloads_storage_cap_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Column(Modifier.selectableGroup().padding(top = 4.dp)) {
                    STORAGE_CAP_CHOICES.forEach { bytes ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .selectable(
                                    selected = bytes == storageCapBytes,
                                    onClick = { viewModel.setStorageCapBytes(bytes) },
                                ),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = bytes == storageCapBytes, onClick = { viewModel.setStorageCapBytes(bytes) })
                            Text(formatBytes(bytes))
                        }
                    }
                }
            }
        }
    }

    if (showDownloadAllConfirm) {
        AlertDialog(
            onDismissRequest = { showDownloadAllConfirm = false },
            title = { Text(stringResource(R.string.settings_3d_downloads_download_all_confirm_title)) },
            text = {
                Text(
                    stringResource(
                        R.string.settings_3d_downloads_download_all_confirm_body,
                        stringResource(connectionLabelRes(connection)),
                    ),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showDownloadAllConfirm = false
                    viewModel.downloadAllCorridors()
                    feedbackHints.show(context.getString(R.string.settings_hint_3d_download_all_started))
                }) { Text(stringResource(R.string.settings_3d_downloads_download_all_confirm_action)) }
            },
            dismissButton = { TextButton(onClick = { showDownloadAllConfirm = false }) { Text(stringResource(R.string.settings_cancel)) } },
        )
    }

    if (showClearConfirm) {
        AlertDialog(
            onDismissRequest = { showClearConfirm = false },
            title = { Text(stringResource(R.string.settings_3d_downloads_clear_confirm_title)) },
            text = { Text(stringResource(R.string.settings_3d_downloads_clear_confirm_body, formatBytes(progress.totalReadyBytes))) },
            confirmButton = {
                TextButton(onClick = {
                    showClearConfirm = false
                    viewModel.clearCorridorData()
                    feedbackHints.show(context.getString(R.string.settings_hint_3d_clear_started))
                }) { Text(stringResource(R.string.settings_3d_downloads_clear_confirm_action)) }
            },
            dismissButton = { TextButton(onClick = { showClearConfirm = false }) { Text(stringResource(R.string.settings_cancel)) } },
        )
    }
}

private val TERRAIN3D_MODE_CHOICES = listOf(Terrain3dDownloadMode.AUTO, Terrain3dDownloadMode.MANUAL)

private fun terrain3dModeLabelRes(mode: Terrain3dDownloadMode): Int =
    when (mode) {
        Terrain3dDownloadMode.AUTO -> R.string.settings_3d_downloads_mode_auto
        Terrain3dDownloadMode.MANUAL -> R.string.settings_3d_downloads_mode_manual
        Terrain3dDownloadMode.ASK -> R.string.settings_3d_downloads_mode_auto
    }

private fun terrain3dModeHintRes(mode: Terrain3dDownloadMode): Int =
    when (mode) {
        Terrain3dDownloadMode.AUTO -> R.string.settings_hint_3d_mode_auto
        Terrain3dDownloadMode.MANUAL -> R.string.settings_hint_3d_mode_manual
        Terrain3dDownloadMode.ASK -> R.string.settings_hint_3d_mode_auto
    }

private fun connectionLabelRes(connection: DownloadConnection): Int =
    when (connection) {
        DownloadConnection.WIFI_ONLY -> R.string.settings_3d_downloads_connection_wifi
        DownloadConnection.ANY -> R.string.settings_3d_downloads_connection_any
    }

private val CORRIDOR_RADIUS_CHOICES = listOf(500, 1000, 2000)

private val CHUNK_SIZE_CHOICES = listOf(ChunkSizeChoice.SMALL, ChunkSizeChoice.MEDIUM, ChunkSizeChoice.LARGE)

private fun chunkSizeLabelRes(choice: ChunkSizeChoice): Int =
    when (choice) {
        ChunkSizeChoice.SMALL -> R.string.settings_3d_downloads_chunk_size_small
        ChunkSizeChoice.MEDIUM -> R.string.settings_3d_downloads_chunk_size_medium
        ChunkSizeChoice.LARGE -> R.string.settings_3d_downloads_chunk_size_large
    }

private const val GIGABYTE = 1024L * 1024 * 1024
private val STORAGE_CAP_CHOICES = listOf(2L * GIGABYTE, 5L * GIGABYTE, 10L * GIGABYTE, 20L * GIGABYTE)

/** Combined base+terrain fraction for the chunk currently downloading — same weighting as [com.personaltrack.ui.offline.OfflineAreaUi.aggregateFraction]. */
private fun corridorChunkFraction(progress: ContentProgress?): Float? {
    if (progress == null) return null
    val progresses = listOfNotNull(progress.base, progress.terrain).filter { it.total > 0 }
    if (progresses.isEmpty()) return null
    val completed = progresses.sumOf { it.completed }
    val total = progresses.sumOf { it.total }
    return (completed.toFloat() / total.toFloat()).coerceIn(0f, 1f)
}

@Composable
private fun HintsSection(
    viewModel: SettingsViewModel,
    feedbackHints: FeedbackHintState,
) {
    val context = LocalContext.current
    val feedbackHintsEnabled by viewModel.feedbackHintsEnabled.collectAsStateWithLifecycle()

    Column {
        Text(stringResource(R.string.settings_section_hints), style = MaterialTheme.typography.titleMedium)

        Row(
            Modifier.fillMaxWidth().padding(top = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.settings_confirmation_hints_label), style = MaterialTheme.typography.bodyLarge)
                Text(
                    stringResource(R.string.settings_confirmation_hints_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(
                checked = feedbackHintsEnabled,
                onCheckedChange = { checked ->
                    // force=true: the gate's `enabled` snapshot hasn't recomposed from this same click
                    // yet (DataStore write is async), so a plain show() would be dropped either way —
                    // this switch's own confirmation is the one deliberate exception to "hints off means
                    // silent," including the final "Hints disabled" wink on the way out.
                    if (checked) {
                        viewModel.setFeedbackHintsEnabled(true)
                        feedbackHints.show(context.getString(R.string.settings_hint_hints_on), force = true)
                    } else {
                        feedbackHints.show(context.getString(R.string.settings_hint_hints_off), force = true)
                        viewModel.setFeedbackHintsEnabled(false)
                    }
                },
            )
        }
    }
}

@Composable
private fun BackupSection(
    onExport: () -> Unit,
    onRestore: () -> Unit,
) {
    Column {
        Text(stringResource(R.string.settings_section_backup), style = MaterialTheme.typography.titleMedium)

        Text(
            stringResource(R.string.settings_export_desc),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 12.dp),
        )
        Button(onClick = onExport, modifier = Modifier.fillMaxWidth().padding(top = 4.dp)) {
            Text(stringResource(R.string.settings_export))
        }

        Text(
            stringResource(R.string.settings_restore_desc),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 16.dp),
        )
        OutlinedButton(onClick = onRestore, modifier = Modifier.fillMaxWidth().padding(top = 4.dp)) {
            Text(stringResource(R.string.settings_restore))
        }
    }
}

@Composable
private fun AboutSection(context: Context) {
    val versionName =
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "?"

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
        Text(
            stringResource(R.string.settings_about_attribution),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 8.dp),
        )

        // Map data: centralized on-map attribution (see TrackMap.kt / AGENTS.md) — this section is
        // the credit's only home, so it must stay accurate.
        Text(
            stringResource(R.string.settings_map_data_title),
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.padding(top = 16.dp),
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
    }
}

private fun defaultBackupFileName(): String = "personaltrack-backup-${SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())}.zip"
