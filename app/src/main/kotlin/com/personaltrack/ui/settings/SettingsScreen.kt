package com.personaltrack.ui.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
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
import androidx.lifecycle.viewmodel.compose.viewModel
import com.personaltrack.BuildConfig
import com.personaltrack.PersonalTrackApp
import com.personaltrack.R
import com.personaltrack.data.AppContainer
import com.personaltrack.data.backup.RestoreError
import com.personaltrack.ui.common.FeedbackHintHost
import com.personaltrack.ui.common.FeedbackHintState
import com.personaltrack.ui.common.rememberFeedbackHintState
import com.personaltrack.ui.fieldlab.FieldLabSection

@Composable
private fun CollectSettingsEvents(
    viewModel: SettingsViewModel,
    snackbarHostState: SnackbarHostState,
    onRestartRequired: () -> Unit,
) {
    val context = LocalContext.current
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
                SettingsEvent.RestoreRestartRequired -> onRestartRequired()
            }
        }
    }
}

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
    val viewModel: SettingsViewModel = viewModel(factory = SettingsViewModel.factory(container, context))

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

    CollectSettingsEvents(viewModel, snackbarHostState, onRestartRequired = { showRestartRequired = true })

    Box(Modifier.fillMaxSize()) {
        Scaffold(
            topBar = { TopAppBar(title = { Text(stringResource(R.string.settings_title)) }) },
            snackbarHost = { SnackbarHost(snackbarHostState) { Snackbar(it) } },
        ) { padding ->
            SettingsContent(
                padding = padding,
                viewModel = viewModel,
                feedbackHints = feedbackHints,
                onOpenOfflineMaps = onOpenOfflineMaps,
                onOpenHistory = onOpenHistory,
                onOpenStats = onOpenStats,
                onOpenCustomize = onOpenCustomize,
                onExport = { exportLauncher.launch(defaultBackupFileName()) },
                onRestore = { showRestoreConfirm = true },
            )
        }

        FeedbackHintHost(
            state = feedbackHints,
            modifier = Modifier.align(Alignment.BottomCenter).systemBarsPadding().padding(bottom = 24.dp),
        )
    }

    if (showRestoreConfirm) {
        RestoreConfirmDialog(
            onDismiss = { showRestoreConfirm = false },
            onConfirm = {
                showRestoreConfirm = false
                restoreLauncher.launch(arrayOf("application/zip", "application/octet-stream", "*/*"))
            },
        )
    }

    if (showRestartRequired) {
        RestartRequiredDialog(onRestart = { restartApp(context) })
    }
}

@Composable
private fun SettingsContent(
    padding: PaddingValues,
    viewModel: SettingsViewModel,
    feedbackHints: FeedbackHintState,
    onOpenOfflineMaps: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenStats: () -> Unit,
    onOpenCustomize: () -> Unit,
    onExport: () -> Unit,
    onRestore: () -> Unit,
) {
    Column(
        Modifier
            .padding(padding)
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(24.dp),
    ) {
        SetupChecklistSection(viewModel)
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
            onExport = onExport,
            onRestore = onRestore,
        )
        HorizontalDivider()
        AboutSection(context = LocalContext.current)
        if (BuildConfig.FIELD_LAB) {
            HorizontalDivider()
            FieldLabSection((LocalContext.current.applicationContext as PersonalTrackApp).container)
        }
    }
}

@Composable
private fun RestoreConfirmDialog(
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings_restore_confirm_title)) },
        text = { Text(stringResource(R.string.settings_restore_confirm_body)) },
        confirmButton = {
            TextButton(onClick = onConfirm) { Text(stringResource(R.string.settings_restore_confirm_action)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.settings_cancel)) } },
    )
}

@Composable
private fun RestartRequiredDialog(onRestart: () -> Unit) {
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
            TextButton(onClick = onRestart) { Text(stringResource(R.string.settings_restart_now)) }
        },
    )
}
