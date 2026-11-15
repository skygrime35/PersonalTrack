package com.personaltrack.ui.settings

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.personaltrack.core.HudMetric
import com.personaltrack.core.UnitSystem
import com.personaltrack.data.AppContainer
import com.personaltrack.data.backup.BackupManager
import com.personaltrack.data.backup.RestoreError
import com.personaltrack.data.backup.RestoreResult
import com.personaltrack.data.settings.DirectionDisplay
import com.personaltrack.data.settings.RecommendedTrackingSettings
import com.personaltrack.data.settings.SettingsRepository
import com.personaltrack.data.settings.SetupStepId
import com.personaltrack.data.settings.ThemeMode
import com.personaltrack.fieldlab.RandomSettingsMode
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** Floor between two subscribers before a [SharingStarted.WhileSubscribed] flow tears down — shared by every state in this class. */
private const val STOP_TIMEOUT_MS = 5_000L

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
    /** The preprod random settings mode, null in every other build. */
    private val randomSettings: RandomSettingsMode? = null,
) : ViewModel() {
    val intervalSeconds =
        settingsRepository.intervalSeconds.stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
            SettingsRepository.DEFAULT_INTERVAL_SECONDS,
        )

    val autoPauseEnabled =
        settingsRepository.autoPauseEnabled.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), true)

    val tracesAboveRoads =
        settingsRepository.tracesAboveRoads.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), true)

    /** Backs the Settings > Map "Hillshade" toggle — mirrors [SettingsRepository.map3dEnabled]. */
    val map3dEnabled =
        settingsRepository.map3dEnabled.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), false)

    val feedbackHintsEnabled =
        settingsRepository.feedbackHintsEnabled.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), true)

    val ultraPrecisionEnabled =
        settingsRepository.ultraPrecisionEnabled.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), false)

    /** Backs the Settings > Map "Smoothed tracks" switch — mirrors [SettingsRepository.smoothedTracksEnabled]. */
    val smoothedTracksEnabled =
        settingsRepository.smoothedTracksEnabled.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), true)

    val directionDisplay =
        settingsRepository.directionDisplay.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), DirectionDisplay.OFF)

    val themeMode =
        settingsRepository.themeMode.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), ThemeMode.SYSTEM)

    val unitSystem =
        settingsRepository.unitSystem.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), UnitSystem.METRIC)

    /** Backs the Customize screen's metric checkboxes — mirrors [SettingsRepository.hudMetrics]. */
    val hudMetrics =
        settingsRepository.hudMetrics.stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
            SettingsRepository.DEFAULT_HUD_METRICS,
        )

    /** Backs the Customize screen's "show units" switch — mirrors [SettingsRepository.legendShowUnits]. */
    val legendShowUnits =
        settingsRepository.legendShowUnits.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), true)

    /** Backs the Customize screen's "Show button labels" switch — mirrors [SettingsRepository.mapMenuLabels]. */
    val mapMenuLabels =
        settingsRepository.mapMenuLabels.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), true)

    /** Backs the setup checklist's manual "Mark as done" toggles — mirrors [SettingsRepository.setupManualDone]. */
    val setupManualDone =
        settingsRepository.setupManualDone.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), emptySet())

    private val eventChannel = Channel<SettingsEvent>(Channel.BUFFERED)
    val events = eventChannel.receiveAsFlow()

    /** Applies immediately to the running recording service — it reads this repository directly. */
    fun setIntervalSeconds(seconds: Int) {
        viewModelScope.launch { settingsRepository.setIntervalSeconds(seconds) }
    }

    fun setAutoPauseEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setAutoPauseEnabled(enabled) }
    }

    /**
     * Writes [RecommendedTrackingSettings] in one edit, exactly as changing the three settings by hand (a recording in
     * progress follows). Preprod: the random mode is switched off first, or it would overwrite them at its next change.
     */
    fun restoreRecommendedTrackingSettings() {
        viewModelScope.launch {
            randomSettings?.setEnabled(false)
            settingsRepository.setRecordingSettings(RecommendedTrackingSettings.settings)
        }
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

    fun setSmoothedTracksEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setSmoothedTracksEnabled(enabled) }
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

    fun setSetupStepDone(
        id: SetupStepId,
        done: Boolean,
    ) {
        viewModelScope.launch { settingsRepository.setSetupStepDone(id, done) }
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

    companion object {
        /** [context] backs [BackupManager], which [AppContainer] itself doesn't expose one for. */
        fun factory(
            container: AppContainer,
            context: Context,
        ): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T =
                    SettingsViewModel(
                        container.settings,
                        BackupManager(context.applicationContext, container.database),
                        container.fieldLab?.random,
                    ) as T
            }
    }
}
