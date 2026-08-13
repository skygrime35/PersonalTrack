package com.personaltrack.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.personaltrack.data.backup.BackupManager
import com.personaltrack.data.backup.RestoreResult
import com.personaltrack.data.settings.ChunkSizeChoice
import com.personaltrack.data.settings.DirectionDisplay
import com.personaltrack.data.settings.DownloadConnection
import com.personaltrack.data.settings.SettingsRepository
import com.personaltrack.data.settings.Terrain3dDownloadMode
import com.personaltrack.data.settings.ThemeMode
import com.personaltrack.map.corridor.CorridorPrefetchManager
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

    data class ExportFailure(val reason: String) : SettingsEvent

    data class RestoreInvalid(val reason: String) : SettingsEvent

    data object RestoreRestartRequired : SettingsEvent
}

/** Backs [SettingsScreen] (must-have #2 GPS interval/auto-pause, #11 backup, About, 3D map downloads). */
class SettingsViewModel(
    private val settingsRepository: SettingsRepository,
    private val backupManager: BackupManager,
    private val corridorPrefetchManager: CorridorPrefetchManager,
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

    val feedbackHintsEnabled =
        settingsRepository.feedbackHintsEnabled.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), true)

    val ultraPrecisionEnabled =
        settingsRepository.ultraPrecisionEnabled.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    val directionDisplay =
        settingsRepository.directionDisplay.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DirectionDisplay.OFF)

    val themeMode =
        settingsRepository.themeMode.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ThemeMode.SYSTEM)

    val terrain3dDownloadMode =
        settingsRepository.terrain3dDownloadMode.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), Terrain3dDownloadMode.ASK)

    val downloadConnection =
        settingsRepository.downloadConnection.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DownloadConnection.WIFI_ONLY)

    val corridorRadiusMeters =
        settingsRepository.corridorRadiusMeters.stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(5_000),
            SettingsRepository.DEFAULT_CORRIDOR_RADIUS_METERS,
        )

    val chunkSizeChoice =
        settingsRepository.chunkSizeChoice.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ChunkSizeChoice.MEDIUM)

    val corridorDemMaxZoom =
        settingsRepository.corridorDemMaxZoom.stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(5_000),
            SettingsRepository.DEFAULT_CORRIDOR_DEM_MAX_ZOOM,
        )

    val storageCapBytes =
        settingsRepository.storageCapBytes.stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(5_000),
            SettingsRepository.DEFAULT_STORAGE_CAP_BYTES,
        )

    /** Already a hot [kotlinx.coroutines.flow.StateFlow] owned by the app-scoped manager — no [stateIn] needed. */
    val corridorProgress = corridorPrefetchManager.progress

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

    fun setTerrain3dDownloadMode(mode: Terrain3dDownloadMode) {
        viewModelScope.launch { settingsRepository.setTerrain3dDownloadMode(mode) }
    }

    fun setDownloadConnection(connection: DownloadConnection) {
        viewModelScope.launch { settingsRepository.setDownloadConnection(connection) }
    }

    fun setCorridorRadiusMeters(meters: Int) {
        viewModelScope.launch { settingsRepository.setCorridorRadiusMeters(meters) }
    }

    fun setChunkSizeChoice(choice: ChunkSizeChoice) {
        viewModelScope.launch { settingsRepository.setChunkSizeChoice(choice) }
    }

    fun setCorridorDemMaxZoom(zoom: Int) {
        viewModelScope.launch { settingsRepository.setCorridorDemMaxZoom(zoom) }
    }

    fun setStorageCapBytes(bytes: Long) {
        viewModelScope.launch { settingsRepository.setStorageCapBytes(bytes) }
    }

    /** Settings "download everything" button — feeds the same idempotent enqueue path as live/backfill tracking. */
    fun downloadAllCorridors() {
        viewModelScope.launch { corridorPrefetchManager.enqueueAllExistingTrips() }
    }

    /** Settings "Clear downloaded 3D data" button, behind [SettingsScreen]'s confirmation dialog. Trips/offline areas are untouched. */
    fun clearCorridorData() {
        viewModelScope.launch { corridorPrefetchManager.clearAllCorridorData() }
    }

    fun exportBackup(out: OutputStream) {
        viewModelScope.launch {
            try {
                out.use { backupManager.exportAll(it) }
                eventChannel.send(SettingsEvent.ExportSuccess)
            } catch (e: IOException) {
                eventChannel.send(SettingsEvent.ExportFailure(e.message ?: "I/O error"))
            }
        }
    }

    fun restoreBackup(input: InputStream) {
        viewModelScope.launch {
            val result = input.use { backupManager.restore(it) }
            when (result) {
                RestoreResult.RestartRequired -> eventChannel.send(SettingsEvent.RestoreRestartRequired)
                is RestoreResult.Failure -> eventChannel.send(SettingsEvent.RestoreInvalid(result.reason))
            }
        }
    }
}
