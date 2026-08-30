package com.personaltrack.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.personaltrack.core.HudMetric
import com.personaltrack.core.UnitSystem
import com.personaltrack.data.backup.BackupManager
import com.personaltrack.data.backup.RestoreError
import com.personaltrack.data.backup.RestoreResult
import com.personaltrack.data.settings.DirectionDisplay
import com.personaltrack.data.settings.SettingsRepository
import com.personaltrack.data.settings.ThemeMode
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** One-off outcomes of a backup export/restore, consumed once by [SettingsScreen] (snackbar / restart dialog). */
sealed interface SettingsEvent {
    data object ExportSuccess : SettingsEvent

    /** Null when the underlying [IOException] carried no message — the caller (no [android.content.Context]
     *  here) resolves that case to `R.string.settings_export_io_error`. */
    data class ExportFailure(val reason: String?) : SettingsEvent

    data class RestoreInvalid(val error: RestoreError) : SettingsEvent

    data object RestoreRestartRequired : SettingsEvent
}

/** Backs [SettingsScreen] (must-have #2 GPS interval/auto-pause, #11 backup, About). */
class SettingsViewModel(
    private val settingsRepository: SettingsRepository,
    private val backupManager: BackupManager,
) : ViewModel() {
    val intervalSeconds =
        settingsRepository.intervalSeconds.stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(5_000),
            SettingsRepository.DEFAULT_INTERVAL_SECONDS,
        )

    val autoPauseEnabled =
        settingsRepository.autoPauseEnabled.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), true)

    val tracesAboveRoads =
        settingsRepository.tracesAboveRoads.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), true)

    /** Backs the Settings > Map "Hillshade" toggle — mirrors [SettingsRepository.map3dEnabled]. */
    val map3dEnabled =
        settingsRepository.map3dEnabled.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    val feedbackHintsEnabled =
        settingsRepository.feedbackHintsEnabled.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), true)

    val ultraPrecisionEnabled =
        settingsRepository.ultraPrecisionEnabled.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    val directionDisplay =
        settingsRepository.directionDisplay.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DirectionDisplay.OFF)

    val themeMode =
        settingsRepository.themeMode.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ThemeMode.SYSTEM)

    val unitSystem =
        settingsRepository.unitSystem.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), UnitSystem.METRIC)

    /** Backs the Customize screen's metric checkboxes — mirrors [SettingsRepository.hudMetrics]. */
    val hudMetrics =
        settingsRepository.hudMetrics.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SettingsRepository.DEFAULT_HUD_METRICS)

    /** Backs the Customize screen's "show units" switch — mirrors [SettingsRepository.legendShowUnits]. */
    val legendShowUnits =
        settingsRepository.legendShowUnits.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), true)

    /** Backs the Customize screen's "Show button labels" switch — mirrors [SettingsRepository.mapMenuLabels]. */
    val mapMenuLabels =
        settingsRepository.mapMenuLabels.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), true)

    private val eventChannel = Channel<SettingsEvent>(Channel.BUFFERED)
    val events = eventChannel.receiveAsFlow()

    /** Applies immediately to the running recording service — it reads this repository directly. */
    fun setIntervalSeconds(seconds: Int) {
        viewModelScope.launch { settingsRepository.setIntervalSeconds(seconds) }
    }

    fun setAutoPauseEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setAutoPauseEnabled(enabled) }
    }

    fun setTracesAboveRoads(above: Boolean) {
        viewModelScope.launch { settingsRepository.setTracesAboveRoads(above) }
    }

    fun setMap3dEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setMap3dEnabled(enabled) }
    }

    fun setFeedbackHintsEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setFeedbackHintsEnabled(enabled) }
    }

    fun setUltraPrecisionEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setUltraPrecisionEnabled(enabled) }
    }

    fun setDirectionDisplay(mode: DirectionDisplay) {
        viewModelScope.launch { settingsRepository.setDirectionDisplay(mode) }
    }

    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch { settingsRepository.setThemeMode(mode) }
    }

    fun setUnitSystem(units: UnitSystem) {
        viewModelScope.launch { settingsRepository.setUnitSystem(units) }
    }

    fun setHudMetrics(metrics: List<HudMetric>) {
        viewModelScope.launch { settingsRepository.setHudMetrics(metrics) }
    }

    fun setLegendShowUnits(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setLegendShowUnits(enabled) }
    }

    fun setMapMenuLabels(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setMapMenuLabels(enabled) }
    }

    fun exportBackup(out: OutputStream) {
        viewModelScope.launch {
            try {
                out.use { backupManager.exportAll(it) }
                eventChannel.send(SettingsEvent.ExportSuccess)
            } catch (e: IOException) {
                eventChannel.send(SettingsEvent.ExportFailure(e.message))
            }
        }
    }

    fun restoreBackup(input: InputStream) {
        viewModelScope.launch {
            val result = input.use { backupManager.restore(it) }
            when (result) {
                RestoreResult.RestartRequired -> eventChannel.send(SettingsEvent.RestoreRestartRequired)
                is RestoreResult.Failure -> eventChannel.send(SettingsEvent.RestoreInvalid(result.error))
            }
        }
    }
}
