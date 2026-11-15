package com.personaltrack.ui.settings

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.personaltrack.R
import com.personaltrack.data.settings.SetupChecklist
import com.personaltrack.data.settings.SetupStep
import com.personaltrack.data.settings.SetupStepId

/**
 * "Make recording reliable" card, first item of Settings. Detected steps are re-read on every ON_RESUME (the user
 * comes back from a system screen); manual ones are the viewmodel's persisted ticks. Fully done, it shows a one-line
 * "All set" row, still expandable.
 */
@Composable
internal fun SetupChecklistSection(viewModel: SettingsViewModel) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var detected by remember { mutableStateOf(readDetectedSetupState(context)) }
    val manualDone by viewModel.setupManualDone.collectAsStateWithLifecycle()

    DisposableEffect(lifecycleOwner) {
        val observer =
            LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) detected = readDetectedSetupState(context) }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val locationLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            detected = readDetectedSetupState(context)
            if (!detected.fineLocationGranted) SetupIntents.appDetails(context)
        }
    val notificationLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
            detected = readDetectedSetupState(context)
            if (!detected.notificationsGranted) SetupIntents.appNotifications(context)
        }

    val checklist = SetupChecklist.build(detected, Build.MANUFACTURER, Build.BRAND, Build.VERSION.SDK_INT, manualDone)
    var expanded by rememberSaveable(checklist.allDone) { mutableStateOf(!checklist.allDone) }

    fun openAction(id: SetupStepId) {
        when (id) {
            SetupStepId.LOCATION ->
                locationLauncher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
            SetupStepId.BACKGROUND_LOCATION -> SetupIntents.appDetails(context)
            SetupStepId.NOTIFICATIONS -> notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            SetupStepId.BATTERY -> SetupIntents.ignoreBatteryOptimizations(context)
            SetupStepId.AUTOSTART, SetupStepId.OEM_BATTERY -> SetupIntents.openOemScreen(context, checklist.family, id)
            SetupStepId.LOCK_IN_RECENTS -> Unit
        }
    }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            SetupHeader(checklist, expanded, onToggle = { expanded = !expanded })
            if (expanded) {
                checklist.steps.forEach { step ->
                    SetupStepRow(
                        step = step,
                        checklist = checklist,
                        onAction = { openAction(step.id) },
                        onToggleDone = { viewModel.setSetupStepDone(step.id, it) },
                    )
                }
                if (checklist.steps.any { it.id.manual }) {
                    Text(
                        stringResource(R.string.setup_version_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun SetupHeader(
    checklist: SetupChecklist,
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    val toggleLabel = stringResource(if (expanded) R.string.setup_collapse else R.string.setup_expand)
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(onClickLabel = toggleLabel, onClick = onToggle),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            if (checklist.allDone) Icons.Filled.CheckCircle else Icons.Filled.Security,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(end = 12.dp),
        )
        Column(Modifier.weight(1f)) {
            Text(
                stringResource(if (checklist.allDone) R.string.setup_all_set else R.string.setup_title),
                style = MaterialTheme.typography.titleMedium,
            )
            if (!checklist.allDone) {
                Text(
                    stringResource(R.string.setup_progress, checklist.doneCount, checklist.total),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Icon(if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, contentDescription = null)
    }
}

@Composable
private fun SetupStepRow(
    step: SetupStep,
    checklist: SetupChecklist,
    onAction: () -> Unit,
    onToggleDone: (Boolean) -> Unit,
) {
    val content = setupStepContent(step.id, checklist.family)
    val tutorial = setupTutorial(step.id, checklist.family)
    val statusLabel = stringResource(if (step.done) R.string.setup_status_done else R.string.setup_status_todo)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(content.icon, contentDescription = null, modifier = Modifier.padding(top = 2.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(content.title), style = MaterialTheme.typography.bodyLarge)
            Text(
                stringResource(content.why),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (tutorial != null && !step.done) {
                Text(stringResource(tutorial), style = MaterialTheme.typography.bodySmall)
            }
            if (content.action != null && (!step.done || step.id.manual)) {
                OutlinedButton(onClick = onAction, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(content.action)) }
            }
            if (step.id.manual) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .toggleable(value = step.done, role = Role.Checkbox, onValueChange = onToggleDone),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = step.done, onCheckedChange = null)
                    Text(stringResource(R.string.setup_mark_done), Modifier.padding(start = 8.dp))
                }
            }
        }
        Icon(
            if (step.done) Icons.Filled.CheckCircle else Icons.Outlined.RadioButtonUnchecked,
            contentDescription = statusLabel,
            tint = if (step.done) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
