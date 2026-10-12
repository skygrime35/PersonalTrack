package com.personaltrack.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.History
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.personaltrack.R
import com.personaltrack.data.settings.DirectionDisplay
import com.personaltrack.ui.common.FeedbackHintState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MapSection(
    viewModel: SettingsViewModel,
    feedbackHints: FeedbackHintState,
    onOpenOfflineMaps: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenStats: () -> Unit,
) {
    val context = LocalContext.current
    val tracesAboveRoads by viewModel.tracesAboveRoads.collectAsStateWithLifecycle()
    val map3dEnabled by viewModel.map3dEnabled.collectAsStateWithLifecycle()
    val smoothedTracksEnabled by viewModel.smoothedTracksEnabled.collectAsStateWithLifecycle()

    Column {
        Text(stringResource(R.string.settings_section_map), style = MaterialTheme.typography.titleMedium)

        SwitchSettingRow(
            label = stringResource(R.string.settings_tracks_over_roads_label),
            checked = tracesAboveRoads,
            onCheckedChange = { checked ->
                viewModel.setTracesAboveRoads(checked)
                feedbackHints.show(
                    context.getString(
                        if (checked) R.string.settings_hint_tracks_on_top_on else R.string.settings_hint_tracks_on_top_off,
                    ),
                )
            },
            modifier = Modifier.padding(top = 12.dp),
        )

        SwitchSettingRow(
            label = stringResource(R.string.settings_hillshade_label),
            checked = map3dEnabled,
            onCheckedChange = { checked ->
                viewModel.setMap3dEnabled(checked)
                feedbackHints.show(
                    context.getString(if (checked) R.string.settings_hint_hillshade_on else R.string.settings_hint_hillshade_off),
                )
            },
            modifier = Modifier.padding(top = 16.dp),
        )

        SwitchSettingRow(
            label = stringResource(R.string.settings_smoothed_tracks_label),
            checked = smoothedTracksEnabled,
            onCheckedChange = { checked ->
                viewModel.setSmoothedTracksEnabled(checked)
                feedbackHints.show(
                    context.getString(
                        if (checked) R.string.settings_hint_smoothed_tracks_on else R.string.settings_hint_smoothed_tracks_off,
                    ),
                )
            },
            description = stringResource(R.string.settings_smoothed_tracks_desc),
            modifier = Modifier.padding(top = 16.dp),
        )

        DirectionDisplaySelector(viewModel, feedbackHints)

        NavigationRow(label = stringResource(R.string.offline_title), onClick = onOpenOfflineMaps)
        NavigationRow(label = stringResource(R.string.settings_open_history), onClick = onOpenHistory, icon = Icons.Filled.History)
        NavigationRow(label = stringResource(R.string.settings_open_stats), onClick = onOpenStats, icon = Icons.Filled.BarChart)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DirectionDisplaySelector(
    viewModel: SettingsViewModel,
    feedbackHints: FeedbackHintState,
) {
    val context = LocalContext.current
    val directionDisplay by viewModel.directionDisplay.collectAsStateWithLifecycle()

    Text(
        stringResource(R.string.settings_direction_display_label),
        style = MaterialTheme.typography.bodyLarge,
        modifier = Modifier.padding(top = 16.dp),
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
internal fun HintsSection(
    viewModel: SettingsViewModel,
    feedbackHints: FeedbackHintState,
) {
    val context = LocalContext.current
    val feedbackHintsEnabled by viewModel.feedbackHintsEnabled.collectAsStateWithLifecycle()

    Column {
        Text(stringResource(R.string.settings_section_hints), style = MaterialTheme.typography.titleMedium)

        SwitchSettingRow(
            label = stringResource(R.string.settings_confirmation_hints_label),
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
            modifier = Modifier.padding(top = 12.dp),
        )
    }
}
