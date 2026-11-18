package com.personaltrack.ui.record

import android.content.Intent
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.personaltrack.R
import com.personaltrack.data.db.TripEntity
import com.personaltrack.recording.PermissionsState
import com.personaltrack.ui.common.rememberMeasureFormatter
import kotlinx.coroutines.launch

@Composable
internal fun IdleContent(
    lastTrip: TripEntity?,
    permissions: PermissionsState,
    onStart: () -> Unit,
    onResumeOther: () -> Unit,
) {
    val context = LocalContext.current
    Column(
        modifier = Modifier.fillMaxSize().systemBarsPadding().verticalScroll(rememberScrollState()).padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Button(
            onClick = onStart,
            shape = RoundedCornerShape(percent = 50),
            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
            modifier = Modifier.height(120.dp).fillMaxWidth(0.6f),
        ) {
            Text(stringResource(R.string.record_start), style = MaterialTheme.typography.headlineSmall)
        }
        if (!permissions.fineLocationGranted && !permissions.coarseLocationGranted) {
            Text(
                stringResource(R.string.record_permission_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 16.dp),
            )
        } else if (permissions.approximateLocationOnly) {
            // Not a blocker — the usual Start flow only requires a coarse+fine attempt, approximate
            // location doesn't stop it — purely informational so the user knows why the track may be
            // coarse before they tap Start.
            ApproximateLocationWarning(
                onOpenSettings = {
                    val uri = "package:${context.packageName}".toUri()
                    context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, uri))
                },
                modifier = Modifier.padding(top = 16.dp),
            )
        }
        IdleLastTrip(lastTrip, onResumeOther)
        IdleBatteryReminder()
    }
}

@Composable
private fun IdleLastTrip(
    lastTrip: TripEntity?,
    onResumeOther: () -> Unit,
) {
    val fmt = rememberMeasureFormatter()
    if (lastTrip != null) {
        Spacer(Modifier.height(32.dp))
        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
            Column(Modifier.padding(16.dp)) {
                Text(stringResource(R.string.record_last_trip_title), style = MaterialTheme.typography.labelLarge)
                Text(
                    stringResource(
                        R.string.record_last_trip_summary,
                        fmt.distance(lastTrip.distanceMeters),
                        fmt.duration(lastTrip.movingTimeMillis),
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    } else {
        // No last trip to prime ResumeTripDialog with (SPECS resume-another-trip): the picker is
        // still reachable directly from here so an older completed trip can be resumed even when
        // there's no "last" one to offer through the usual Start-tap dialog.
        Spacer(Modifier.height(24.dp))
        TextButton(onClick = onResumeOther) {
            Text(stringResource(R.string.record_resume_other))
        }
    }
}

@Composable
private fun IdleBatteryReminder() {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val powerManager = remember { context.getSystemService(PowerManager::class.java) }

    fun currentlyExemptedFromBatteryOptimization() = powerManager?.isIgnoringBatteryOptimizations(context.packageName) == true

    var batteryExempted by remember { mutableStateOf(currentlyExemptedFromBatteryOptimization()) }
    val batteryExemptLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            batteryExempted = currentlyExemptedFromBatteryOptimization()
        }
    DisposableEffect(lifecycleOwner) {
        val observer =
            LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) batteryExempted = currentlyExemptedFromBatteryOptimization()
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    if (!batteryExempted) {
        Spacer(Modifier.height(24.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.record_battery_optimization_reminder),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TextButton(onClick = {
                // Requests the exemption directly rather than routing to the in-app Settings tab:
                // RecordScreen has no NavController (AppShell owns navigation), and this is the same
                // system dialog the Settings screen's own "Exempt" button opens.
                batteryExemptLauncher.launch(
                    Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, "package:${context.packageName}".toUri()),
                )
            }) {
                Text(stringResource(R.string.settings_battery_optimization_exempt_action))
            }
        }
    }
}

@Composable
private fun ApproximateLocationWarning(
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(
        modifier = modifier,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
    ) {
        Column(Modifier.padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                stringResource(R.string.record_approximate_location_warning),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
            TextButton(onClick = onOpenSettings) {
                Text(stringResource(R.string.record_open_settings))
            }
        }
    }
}
