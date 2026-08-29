package com.personaltrack.ui.settings

import android.app.Activity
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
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
import androidx.compose.material3.TextField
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
import androidx.compose.ui.semantics.Role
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
import com.personaltrack.core.UnitSystem
import com.personaltrack.data.AppContainer
import com.personaltrack.data.backup.BackupManager
import com.personaltrack.data.backup.RestoreError
import com.personaltrack.data.settings.AppLanguage
import com.personaltrack.data.settings.AppLocale
import com.personaltrack.data.settings.DirectionDisplay
import com.personaltrack.data.settings.SettingsRepository
import com.personaltrack.data.settings.ThemeMode
import com.personaltrack.ui.common.FeedbackHintHost
import com.personaltrack.ui.common.FeedbackHintState
import com.personaltrack.ui.common.rememberFeedbackHintState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import android.provider.Settings as SystemSettings

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    container: AppContainer,
    onOpenOfflineMaps: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenStats: () -> Unit,
    onOpenCustomize: () -> Unit,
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
                is SettingsEvent.ExportFailure -> {
                    val reason = event.reason ?: context.getString(R.string.settings_export_io_error)
                    snackbarHostState.showSnackbar(context.getString(R.string.settings_export_failure, reason))
                }
                is SettingsEvent.RestoreInvalid -> {
                    val errorMessage =
                        context.getString(
                            when (event.error) {
                                RestoreError.READ -> R.string.settings_restore_error_read
                                RestoreError.INVALID -> R.string.settings_restore_error_invalid
                            },
                        )
                    snackbarHostState.showSnackbar(context.getString(R.string.settings_restore_invalid, errorMessage))
                }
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
                CustomizeRow(onOpenCustomize)
                HorizontalDivider()
                RecordingSection(viewModel, feedbackHints)
                HorizontalDivider()
                MapSection(viewModel, feedbackHints, onOpenOfflineMaps, onOpenHistory, onOpenStats)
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

        LanguageSelector(feedbackHints)
        UnitsSelector(viewModel, feedbackHints)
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

/**
 * Five options don't fit a segmented row (see [ThemeMode]'s three-way one above), so language uses
 * a dropdown instead. Current value is read once via [AppLocale.current] — below API 33 this
 * Activity gets recreated on a change (see [AppLocale.apply]'s contract), so a fresh `remember`
 * on the new composition is enough to pick it back up; on API 33+ [AppLocale.apply] recreates
 * nothing itself, so this local state is what keeps the dropdown in sync with the just-applied
 * choice until the process eventually restarts.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LanguageSelector(feedbackHints: FeedbackHintState) {
    val context = LocalContext.current
    var currentLanguage by remember { mutableStateOf(AppLocale.current(context)) }
    var expanded by remember { mutableStateOf(false) }

    Text(
        stringResource(R.string.settings_language_label),
        style = MaterialTheme.typography.bodyLarge,
        modifier = Modifier.padding(top = 16.dp),
    )
    Text(
        stringResource(R.string.settings_language_desc),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    ExposedDropdownMenuBox(
        expanded = expanded,
        onExpandedChange = { expanded = it },
        modifier = Modifier.padding(top = 8.dp),
    ) {
        TextField(
            modifier = Modifier.menuAnchor(MenuAnchorType.PrimaryNotEditable, enabled = true).fillMaxWidth(),
            readOnly = true,
            value = stringResource(languageLabelRes(currentLanguage)),
            onValueChange = {},
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
        )
        ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            LANGUAGE_CHOICES.forEach { language ->
                DropdownMenuItem(
                    text = { Text(stringResource(languageLabelRes(language))) },
                    onClick = {
                        expanded = false
                        if (language != currentLanguage) {
                            currentLanguage = language
                            val recreateNeeded = AppLocale.apply(context, language)
                            feedbackHints.show(context.getString(languageHintRes(language)))
                            if (recreateNeeded) (context as? Activity)?.recreate()
                        }
                    },
                )
            }
        }
    }
}

private val LANGUAGE_CHOICES = listOf(AppLanguage.SYSTEM, AppLanguage.EN, AppLanguage.FR, AppLanguage.ES, AppLanguage.DE)

private fun languageLabelRes(language: AppLanguage): Int =
    when (language) {
        AppLanguage.SYSTEM -> R.string.settings_language_system
        AppLanguage.EN -> R.string.settings_language_en
        AppLanguage.FR -> R.string.settings_language_fr
        AppLanguage.ES -> R.string.settings_language_es
        AppLanguage.DE -> R.string.settings_language_de
    }

private fun languageHintRes(language: AppLanguage): Int =
    when (language) {
        AppLanguage.SYSTEM -> R.string.settings_hint_language_system
        AppLanguage.EN -> R.string.settings_hint_language_en
        AppLanguage.FR -> R.string.settings_hint_language_fr
        AppLanguage.ES -> R.string.settings_hint_language_es
        AppLanguage.DE -> R.string.settings_hint_language_de
    }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun UnitsSelector(
    viewModel: SettingsViewModel,
    feedbackHints: FeedbackHintState,
) {
    val context = LocalContext.current
    val unitSystem by viewModel.unitSystem.collectAsStateWithLifecycle()

    Text(
        stringResource(R.string.settings_units_label),
        style = MaterialTheme.typography.bodyLarge,
        modifier = Modifier.padding(top = 16.dp),
    )
    Text(
        stringResource(R.string.settings_units_desc),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
        UNIT_SYSTEM_CHOICES.forEachIndexed { index, choice ->
            SegmentedButton(
                selected = choice == unitSystem,
                onClick = {
                    viewModel.setUnitSystem(choice)
                    feedbackHints.show(context.getString(unitSystemHintRes(choice)))
                },
                shape = SegmentedButtonDefaults.itemShape(index, UNIT_SYSTEM_CHOICES.size),
            ) {
                Text(stringResource(unitSystemLabelRes(choice)))
            }
        }
    }
}

private val UNIT_SYSTEM_CHOICES = listOf(UnitSystem.METRIC, UnitSystem.IMPERIAL)

private fun unitSystemLabelRes(units: UnitSystem): Int =
    when (units) {
        UnitSystem.METRIC -> R.string.settings_units_metric
        UnitSystem.IMPERIAL -> R.string.settings_units_imperial
    }

private fun unitSystemHintRes(units: UnitSystem): Int =
    when (units) {
        UnitSystem.METRIC -> R.string.settings_hint_units_metric
        UnitSystem.IMPERIAL -> R.string.settings_hint_units_imperial
    }

/** Opens [CustomizeScreen] (HUD-metric selection, legend units) — same clickable-row pattern as the
 *  History/Stats/OfflineMaps rows in [MapSection], but standalone right after [AppearanceSection]
 *  since it isn't specific to the Map section. */
@Composable
private fun CustomizeRow(onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(top = 16.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Filled.Tune, contentDescription = null, modifier = Modifier.padding(end = 12.dp))
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.settings_customize_title), style = MaterialTheme.typography.bodyLarge)
            Text(
                stringResource(R.string.settings_customize_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null)
    }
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

        Row(
            Modifier
                .fillMaxWidth()
                .padding(top = 16.dp)
                .toggleable(
                    value = autoPauseEnabled,
                    role = Role.Switch,
                    onValueChange = { checked ->
                        viewModel.setAutoPauseEnabled(checked)
                        feedbackHints.show(
                            context.getString(if (checked) R.string.settings_hint_auto_pause_on else R.string.settings_hint_auto_pause_off),
                        )
                    },
                ),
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
            Switch(checked = autoPauseEnabled, onCheckedChange = null)
        }

        Row(
            Modifier
                .fillMaxWidth()
                .padding(top = 16.dp)
                .toggleable(
                    value = ultraPrecisionEnabled,
                    role = Role.Switch,
                    onValueChange = { checked ->
                        viewModel.setUltraPrecisionEnabled(checked)
                        feedbackHints.show(
                            context.getString(
                                if (checked) R.string.settings_hint_ultra_precision_on else R.string.settings_hint_ultra_precision_off,
                            ),
                        )
                    },
                ),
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
            Switch(checked = ultraPrecisionEnabled, onCheckedChange = null)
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MapSection(
    viewModel: SettingsViewModel,
    feedbackHints: FeedbackHintState,
    onOpenOfflineMaps: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenStats: () -> Unit,
) {
    val context = LocalContext.current
    val tracesAboveRoads by viewModel.tracesAboveRoads.collectAsStateWithLifecycle()
    val map3dEnabled by viewModel.map3dEnabled.collectAsStateWithLifecycle()
    val directionDisplay by viewModel.directionDisplay.collectAsStateWithLifecycle()

    Column {
        Text(stringResource(R.string.settings_section_map), style = MaterialTheme.typography.titleMedium)

        Row(
            Modifier
                .fillMaxWidth()
                .padding(top = 12.dp)
                .toggleable(
                    value = tracesAboveRoads,
                    role = Role.Switch,
                    onValueChange = { checked ->
                        viewModel.setTracesAboveRoads(checked)
                        feedbackHints.show(
                            context.getString(
                                if (checked) R.string.settings_hint_tracks_on_top_on else R.string.settings_hint_tracks_on_top_off,
                            ),
                        )
                    },
                ),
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
            Switch(checked = tracesAboveRoads, onCheckedChange = null)
        }

        Row(
            Modifier
                .fillMaxWidth()
                .padding(top = 16.dp)
                .toggleable(
                    value = map3dEnabled,
                    role = Role.Switch,
                    onValueChange = { checked ->
                        viewModel.setMap3dEnabled(checked)
                        feedbackHints.show(
                            context.getString(
                                if (checked) R.string.settings_hint_hillshade_on else R.string.settings_hint_hillshade_off,
                            ),
                        )
                    },
                ),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.settings_hillshade_label), style = MaterialTheme.typography.bodyLarge)
                Text(
                    stringResource(R.string.settings_hillshade_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(checked = map3dEnabled, onCheckedChange = null)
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

        Row(
            Modifier.fillMaxWidth().clickable(onClick = onOpenHistory).padding(top = 16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Filled.History, contentDescription = null, modifier = Modifier.padding(end = 12.dp))
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.settings_open_history), style = MaterialTheme.typography.bodyLarge)
                Text(
                    stringResource(R.string.settings_open_history_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null)
        }

        Row(
            Modifier.fillMaxWidth().clickable(onClick = onOpenStats).padding(top = 16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Filled.BarChart, contentDescription = null, modifier = Modifier.padding(end = 12.dp))
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.settings_open_stats), style = MaterialTheme.typography.bodyLarge)
                Text(
                    stringResource(R.string.settings_open_stats_desc),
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
            Modifier
                .fillMaxWidth()
                .padding(top = 12.dp)
                .toggleable(
                    value = feedbackHintsEnabled,
                    role = Role.Switch,
                    onValueChange = { checked ->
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
                ),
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
            Switch(checked = feedbackHintsEnabled, onCheckedChange = null)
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
        // heightIn AFTER padding: the chain reads outer-to-inner, so a heightIn placed before the
        // padding would count the 4dp inside its 48dp minimum and leave the button surface at 44dp.
        Button(onClick = onExport, modifier = Modifier.fillMaxWidth().padding(top = 4.dp).heightIn(min = 48.dp)) {
            Text(stringResource(R.string.settings_export))
        }

        Text(
            stringResource(R.string.settings_restore_desc),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 16.dp),
        )
        OutlinedButton(onClick = onRestore, modifier = Modifier.fillMaxWidth().padding(top = 4.dp).heightIn(min = 48.dp)) {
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

private fun defaultBackupFileName(): String = "personaltrack-backup-${SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())}.zip"
