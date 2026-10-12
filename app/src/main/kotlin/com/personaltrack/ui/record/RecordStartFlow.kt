package com.personaltrack.ui.record

import android.Manifest
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.net.toUri
import androidx.lifecycle.viewmodel.compose.viewModel
import com.personaltrack.R
import com.personaltrack.data.db.TripEntity
import com.personaltrack.data.settings.MapMode
import com.personaltrack.data.trips.TripNaming
import com.personaltrack.recording.PermissionsState
import com.personaltrack.recording.RecordingSnapshot
import com.personaltrack.ui.common.rememberMeasureFormatter
import kotlinx.coroutines.launch

/**
 * Dialog and pending-choice flags of the Record screen. The saveable ones survive configuration
 * change and process death exactly like the individual `rememberSaveable` calls they replace.
 */
@Stable
internal class RecordFlags(
    backgroundRationaleShownState: MutableState<Boolean>,
    showMarkSheetState: MutableState<Boolean>,
    showTripNameDialogState: MutableState<Boolean>,
    showResumeDialogState: MutableState<Boolean>,
    showResumeOtherPickerState: MutableState<Boolean>,
    // Set by the resume dialog's "Resume" choice or the resume-another-trip picker's selection,
    // consumed (and reset) the moment the permission flow actually reaches Step.START — carries the
    // choice across the fine/background permission requests, which the dialog itself may have to
    // wait behind.
    pendingResumeTripIdState: MutableState<Long?>,
) {
    var backgroundRationaleShown by backgroundRationaleShownState
    var showMarkSheet by showMarkSheetState
    var showTripNameDialog by showTripNameDialogState
    var showResumeDialog by showResumeDialogState
    var showResumeOtherPicker by showResumeOtherPickerState
    var pendingResumeTripId by pendingResumeTripIdState
}

@Composable
internal fun rememberRecordFlags(): RecordFlags {
    val backgroundRationaleShown = rememberSaveable { mutableStateOf(false) }
    val showMarkSheet = rememberSaveable { mutableStateOf(false) }
    val showTripNameDialog = rememberSaveable { mutableStateOf(false) }
    val showResumeDialog = rememberSaveable { mutableStateOf(false) }
    val showResumeOtherPicker = rememberSaveable { mutableStateOf(false) }
    val pendingResumeTripId = rememberSaveable { mutableStateOf<Long?>(null) }
    return RecordFlags(
        backgroundRationaleShown,
        showMarkSheet,
        showTripNameDialog,
        showResumeDialog,
        showResumeOtherPicker,
        pendingResumeTripId,
    )
}

private const val BACKGROUND_PERMISSION = Manifest.permission.ACCESS_BACKGROUND_LOCATION

/** Entry points of the Start permission flow, plus the live permission state the idle screen displays. */
internal class RecordStartFlow(
    val permissions: PermissionsState,
    val onStart: () -> Unit,
    val beginPermissionFlow: () -> Unit,
)

/**
 * Drives the fine-then-background permission requests that gate Start, and renders the two dialogs
 * that belong to that flow (background rationale, location denied).
 */
@Composable
internal fun rememberRecordStartFlow(
    viewModel: RecordViewModel,
    flags: RecordFlags,
    lastTrip: State<TripEntity?>,
): RecordStartFlow {
    val context = LocalContext.current
    var permissions by remember { mutableStateOf(PermissionsState.from(context)) }
    var showBackgroundRationale by remember { mutableStateOf(false) }
    var showSettingsPrompt by remember { mutableStateOf(false) }

    // Re-reads the live permission state from the system and mirrors it into `permissions` — every
    // call site below (a proceed()/beginPermissionFlow() re-check, or a launcher callback reporting
    // the user's just-made choice) needs both the fresh value and the recomposition it triggers.
    fun refreshPermissions(): PermissionsState = PermissionsState.from(context).also { permissions = it }

    fun proceed() {
        val current = refreshPermissions()
        when (RecordPermissionFlow.nextStep(current, flags.backgroundRationaleShown)) {
            RecordPermissionFlow.Step.REQUEST_FINE -> Unit // handled by the launcher below
            RecordPermissionFlow.Step.EXPLAIN_BACKGROUND -> showBackgroundRationale = true
            RecordPermissionFlow.Step.START -> {
                val resumeTripId = flags.pendingResumeTripId
                flags.pendingResumeTripId = null
                if (resumeTripId != null) viewModel.resume(resumeTripId) else viewModel.start()
            }
        }
    }

    val fineLocationLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            refreshPermissions()
            if (granted) proceed() else showSettingsPrompt = true
        }
    val backgroundLocationLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
            refreshPermissions()
            proceed()
        }

    fun beginPermissionFlow() {
        val current = refreshPermissions()
        if (RecordPermissionFlow.nextStep(current, flags.backgroundRationaleShown) == RecordPermissionFlow.Step.REQUEST_FINE) {
            fineLocationLauncher.launch(Manifest.permission.ACCESS_FINE_LOCATION)
        } else {
            proceed()
        }
    }

    fun onStartClicked() {
        if (lastTrip.value != null) {
            flags.showResumeDialog = true
        } else {
            flags.pendingResumeTripId = null
            beginPermissionFlow()
        }
    }

    RecordPermissionDialogs(
        showBackgroundRationale = showBackgroundRationale,
        showSettingsPrompt = showSettingsPrompt,
        onRationaleContinue = {
            showBackgroundRationale = false
            flags.backgroundRationaleShown = true
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) backgroundLocationLauncher.launch(BACKGROUND_PERMISSION) else proceed()
        },
        onRationaleSkip = {
            showBackgroundRationale = false
            flags.backgroundRationaleShown = true
            proceed()
        },
        onDismissSettings = { showSettingsPrompt = false },
    )
    return RecordStartFlow(permissions, { onStartClicked() }, { beginPermissionFlow() })
}

@Composable
private fun RecordPermissionDialogs(
    showBackgroundRationale: Boolean,
    showSettingsPrompt: Boolean,
    onRationaleContinue: () -> Unit,
    onRationaleSkip: () -> Unit,
    onDismissSettings: () -> Unit,
) {
    val context = LocalContext.current
    if (showBackgroundRationale) {
        BackgroundLocationRationaleDialog(onContinue = onRationaleContinue, onSkip = onRationaleSkip)
    }
    if (showSettingsPrompt) {
        LocationDeniedDialog(
            onOpenSettings = {
                onDismissSettings()
                val uri = "package:${context.packageName}".toUri()
                context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, uri))
            },
            onDismiss = onDismissSettings,
        )
    }
}

/** Resume, resume-another-trip, mark-point and trip-name dialogs, driven by [flags]. */
@Composable
internal fun RecordDialogs(
    flags: RecordFlags,
    viewModel: RecordViewModel,
    snapshot: RecordingSnapshot,
    mapMode: MapMode,
    lastTrip: TripEntity?,
    resumableTrips: List<TripEntity>,
    currentTripName: String?,
    beginPermissionFlow: () -> Unit,
) {
    val fmt = rememberMeasureFormatter()
    if (flags.showResumeDialog && lastTrip != null) {
        ResumeTripDialog(
            tripName = lastTrip.name ?: TripNaming.defaultName(lastTrip.startTs),
            tripDistance = fmt.distance(lastTrip.distanceMeters),
            onResume = {
                flags.showResumeDialog = false
                flags.pendingResumeTripId = lastTrip.id
                beginPermissionFlow()
            },
            onResumeOther = {
                flags.showResumeDialog = false
                flags.showResumeOtherPicker = true
            },
            onNewTrip = {
                flags.showResumeDialog = false
                flags.pendingResumeTripId = null
                beginPermissionFlow()
            },
            onDismiss = { flags.showResumeDialog = false },
        )
    }

    if (flags.showResumeOtherPicker) {
        ResumeTripPicker(
            trips = resumableTrips,
            onSelect = { tripId ->
                flags.showResumeOtherPicker = false
                flags.pendingResumeTripId = tripId
                beginPermissionFlow()
            },
            onDismiss = { flags.showResumeOtherPicker = false },
        )
    }

    if (flags.showMarkSheet) RecordMarkSheet(flags, viewModel, snapshot, mapMode)

    if (flags.showTripNameDialog) {
        TripNameDialog(
            tripName = currentTripName ?: "",
            onDismiss = { flags.showTripNameDialog = false },
            onSaveName = { newName ->
                snapshot.tripId?.let { viewModel.renameTrip(it, newName) }
            },
            onStopRecording = {
                flags.showTripNameDialog = false
                viewModel.stop()
            },
        )
    }
}

@Composable
private fun RecordMarkSheet(
    flags: RecordFlags,
    viewModel: RecordViewModel,
    snapshot: RecordingSnapshot,
    mapMode: MapMode,
) {
    val scope = rememberCoroutineScope()
    val lat = snapshot.lastLat
    val lon = snapshot.lastLon
    MarkPointSheet(
        hasFix = lat != null && lon != null,
        initialLat = lat ?: 0.0,
        initialLon = lon ?: 0.0,
        mapMode = mapMode,
        onDismiss = { flags.showMarkSheet = false },
        onPreparePhotoCapture = { viewModel.preparePhotoCapture() },
        onPrepareVideoCapture = { viewModel.prepareVideoCapture() },
        onDiscardCapture = { relativePath -> viewModel.discardCapture(relativePath) },
        onSave = { name, note, style, media, ts, saveLat, saveLon ->
            scope.launch {
                viewModel.saveWaypoint(snapshot.tripId, saveLat, saveLon, name, note, style, media, ts)
                flags.showMarkSheet = false
            }
        },
    )
}

@Composable
private fun BackgroundLocationRationaleDialog(
    onContinue: () -> Unit,
    onSkip: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onSkip,
        title = { Text(stringResource(R.string.record_background_rationale_title)) },
        text = { Text(stringResource(R.string.record_background_rationale_body)) },
        confirmButton = { TextButton(onClick = onContinue) { Text(stringResource(R.string.record_background_rationale_continue)) } },
        dismissButton = { TextButton(onClick = onSkip) { Text(stringResource(R.string.record_background_rationale_skip)) } },
    )
}

@Composable
private fun LocationDeniedDialog(
    onOpenSettings: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.record_permission_denied_title)) },
        text = { Text(stringResource(R.string.record_permission_denied_body)) },
        confirmButton = { TextButton(onClick = onOpenSettings) { Text(stringResource(R.string.record_open_settings)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.record_mark_cancel)) } },
    )
}

/** Offered on every Start tap while a finished trip exists (SPECS resume): reopen it and keep
 *  appending to it, leave it alone and start a brand-new trip, or pick a different completed trip
 *  entirely via [onResumeOther] (opens [ResumeTripPicker]). Dismissing cancels every choice. */
@Composable
private fun ResumeTripDialog(
    tripName: String,
    tripDistance: String,
    onResume: () -> Unit,
    onResumeOther: () -> Unit,
    onNewTrip: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.record_resume_dialog_title)) },
        text = {
            Column {
                Text(stringResource(R.string.record_resume_dialog_text, tripName, tripDistance))
                TextButton(onClick = onResumeOther) {
                    Text(stringResource(R.string.record_resume_other))
                }
            }
        },
        confirmButton = { TextButton(onClick = onResume) { Text(stringResource(R.string.record_resume_confirm)) } },
        dismissButton = { TextButton(onClick = onNewTrip) { Text(stringResource(R.string.record_resume_new_trip)) } },
    )
}
