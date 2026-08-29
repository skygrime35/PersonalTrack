package com.personaltrack.ui.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.personaltrack.R
import com.personaltrack.data.AppContainer

/**
 * "Personalization" screen (Settings > Customize): lets the owner choose which
 * [com.personaltrack.core.HudMetric]s appear in the HUD frame (`ui/common/StatsHud.kt`, on
 * RecordScreen/GlobalMapScreen while recording) and whether legend/HUD values show their units —
 * see [SettingsRepository.hudMetrics]/[SettingsRepository.legendShowUnits]
 * [com.personaltrack.data.settings.SettingsRepository]. Minimal stub from the socle wave: [container]
 * is unused until the metric checkboxes and units switch are filled in.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CustomizeScreen(
    container: AppContainer,
    onBack: () -> Unit,
) {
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
        Box(modifier = Modifier.fillMaxSize().padding(padding))
    }
}
