package com.personaltrack.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.personaltrack.R
import com.personaltrack.core.HudMetric
import com.personaltrack.data.AppContainer
import com.personaltrack.data.backup.BackupManager
import com.personaltrack.ui.stats.hudMetricLabelRes

/**
 * "Personalization" screen (Settings > Customize): lets the owner choose which
 * [com.personaltrack.core.HudMetric]s appear in the HUD frame (`ui/common/StatsHud.kt`, on
 * RecordScreen/GlobalMapScreen while recording), whether legend/HUD values show their units, and
 * whether the map speed-dial menu (`ui/common/MapActionsMenu.kt`) shows text labels next to its
 * icons — see [SettingsRepository.hudMetrics]/[SettingsRepository.legendShowUnits]/
 * [SettingsRepository.mapMenuLabels] [com.personaltrack.data.settings.SettingsRepository]. Same
 * [SettingsViewModel]/[BackupManager] factory pattern as [SettingsScreen] — only
 * [SettingsViewModel.hudMetrics]/[SettingsViewModel.legendShowUnits]/
 * [SettingsViewModel.mapMenuLabels] are read here, but the constructor still needs a
 * [BackupManager] since both screens share one [SettingsViewModel].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CustomizeScreen(
    container: AppContainer,
    onBack: () -> Unit,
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
    val hudMetrics by viewModel.hudMetrics.collectAsStateWithLifecycle()
    val legendShowUnits by viewModel.legendShowUnits.collectAsStateWithLifecycle()
    val mapMenuLabels by viewModel.mapMenuLabels.collectAsStateWithLifecycle()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.settings_customize_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.stats_back))
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier =
                Modifier
                    .padding(padding)
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(24.dp),
        ) {
            HudMetricsSection(selected = hudMetrics, onChange = viewModel::setHudMetrics)
            HorizontalDivider()
            LegendsSection(showUnits = legendShowUnits, onChange = viewModel::setLegendShowUnits)
            HorizontalDivider()
            MapMenuSection(showLabels = mapMenuLabels, onChange = viewModel::setMapMenuLabels)
        }
    }
}

/**
 * One checkbox row per [HudMetric], in declaration order, backing
 * [com.personaltrack.data.settings.SettingsRepository.hudMetrics]. Unchecking the last remaining
 * selected metric is refused (its row disabled) — the HUD frame always shows at least one metric.
 */
@Composable
private fun HudMetricsSection(
    selected: List<HudMetric>,
    onChange: (List<HudMetric>) -> Unit,
) {
    Column {
        Text(stringResource(R.string.customize_section_hud), style = MaterialTheme.typography.titleMedium)
        Text(
            stringResource(R.string.customize_hud_desc),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp),
        )
        Column(modifier = Modifier.padding(top = 8.dp)) {
            HudMetric.entries.forEach { metric ->
                val checked = metric in selected
                val isLastChecked = checked && selected.size == 1
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .toggleable(
                                value = checked,
                                enabled = !isLastChecked,
                                role = Role.Checkbox,
                                onValueChange = { newChecked ->
                                    val newSelection = if (newChecked) selected.toSet() + metric else selected.toSet() - metric
                                    onChange(HudMetric.entries.filter { it in newSelection })
                                },
                            )
                            .padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = checked, onCheckedChange = null, enabled = !isLastChecked)
                    Text(
                        text = stringResource(hudMetricLabelRes(metric)),
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.padding(start = 8.dp),
                    )
                }
            }
        }
    }
}

/** The legend/HUD "show units" switch, backing [com.personaltrack.data.settings.SettingsRepository.legendShowUnits]. */
@Composable
private fun LegendsSection(
    showUnits: Boolean,
    onChange: (Boolean) -> Unit,
) {
    Column {
        Text(stringResource(R.string.customize_section_legends), style = MaterialTheme.typography.titleMedium)
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(top = 12.dp)
                    .toggleable(value = showUnits, role = Role.Switch, onValueChange = onChange),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.customize_legend_units_label), style = MaterialTheme.typography.bodyLarge)
                Text(
                    stringResource(R.string.customize_legend_units_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(checked = showUnits, onCheckedChange = null)
        }
    }
}

/** The map speed-dial menu's "Show button labels" switch, backing
 *  [com.personaltrack.data.settings.SettingsRepository.mapMenuLabels] (see [com.personaltrack.ui.common.MapActionsMenu]). */
@Composable
private fun MapMenuSection(
    showLabels: Boolean,
    onChange: (Boolean) -> Unit,
) {
    Column {
        Text(stringResource(R.string.customize_section_map_menu), style = MaterialTheme.typography.titleMedium)
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(top = 12.dp)
                    .toggleable(value = showLabels, role = Role.Switch, onValueChange = onChange),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.customize_menu_labels_label), style = MaterialTheme.typography.bodyLarge)
                Text(
                    stringResource(R.string.customize_menu_labels_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(checked = showLabels, onCheckedChange = null)
        }
    }
}
