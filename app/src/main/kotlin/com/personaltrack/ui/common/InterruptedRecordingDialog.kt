package com.personaltrack.ui.common

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.res.stringResource
import com.personaltrack.R
import com.personaltrack.recording.InterruptedRecordingNotice
import com.personaltrack.recording.InterruptionCause
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** Tells the user a recording ended without their stop; [onOpenSetup] only matters when the cause is preventable. */
@Composable
fun InterruptedRecordingDialog(
    notice: InterruptedRecordingNotice,
    onOpenSetup: () -> Unit,
    onDismiss: () -> Unit,
) {
    val locale = rememberAppLocale()
    val moment = remember(notice.atTs) { Instant.ofEpochMilli(notice.atTs).atZone(ZoneId.systemDefault()) }
    val time = remember(moment, locale) { DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale).format(moment) }
    val date = remember(moment, locale) { DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale).format(moment) }
    val cause = stringResource(causeRes(notice.cause))
    val body = stringResource(R.string.interrupted_body, time, date, cause)
    val hint = if (notice.cause.suggestsSetup) "\n\n" + stringResource(R.string.interrupted_setup_hint) else ""
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.interrupted_title)) },
        text = { Text(body + hint) },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.interrupted_ok)) } },
        dismissButton =
            if (notice.cause.suggestsSetup) {
                { TextButton(onClick = onOpenSetup) { Text(stringResource(R.string.interrupted_open_setup)) } }
            } else {
                null
            },
    )
}

private fun causeRes(cause: InterruptionCause): Int =
    when (cause) {
        InterruptionCause.CRASH -> R.string.interrupted_cause_crash
        InterruptionCause.USER_CLOSED -> R.string.interrupted_cause_closed
        InterruptionCause.SYSTEM -> R.string.interrupted_cause_system
        InterruptionCause.UPDATED -> R.string.interrupted_cause_updated
        InterruptionCause.UNKNOWN -> R.string.interrupted_cause_unknown
    }
