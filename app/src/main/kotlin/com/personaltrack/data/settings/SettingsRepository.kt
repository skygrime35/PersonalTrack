package com.personaltrack.data.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.dataStore by preferencesDataStore(name = "settings")

/** Heatmap rendering mode on the global map (switchable, must-have #8). */
enum class HeatmapMode { TRACES, HALO, SPEED }

/** Direction-of-travel rendering on track lines: chevron arrows, animated flow, or both. */
enum class DirectionDisplay { OFF, CHEVRONS, ANIMATED, BOTH }

/** App-wide colour scheme: follow the system setting, or force light/dark regardless of it. */
enum class ThemeMode { SYSTEM, LIGHT, DARK }

/** Whether corridor 3D-terrain prefetch asks each time, runs automatically, or is manual-only. */
enum class Terrain3dDownloadMode { ASK, AUTO, MANUAL }

/** Which network the corridor prefetch drain loop is allowed to run on. */
enum class DownloadConnection { WIFI_ONLY, ANY }

/** Corridor prefetch chunk grid size: smaller chunks waste less but multiply overhead. */
enum class ChunkSizeChoice { SMALL, MEDIUM, LARGE }

// The preferencesDataStore delegate is a process-wide singleton; tests inject an isolated store.
class SettingsRepository(context: Context, private val dataStore: DataStore<Preferences> = context.dataStore) {
    private object Keys {
        val intervalSeconds = intPreferencesKey("interval_seconds")
        val autoPauseEnabled = booleanPreferencesKey("auto_pause_enabled")
        val heatmapMode = stringPreferencesKey("heatmap_mode")
        val tracesAboveRoads = booleanPreferencesKey("traces_above_roads")
        val map3dEnabled = booleanPreferencesKey("map_3d_enabled")
        val feedbackHintsEnabled = booleanPreferencesKey("feedback_hints_enabled")
        val ultraPrecisionEnabled = booleanPreferencesKey("ultra_precision_enabled")
        val directionDisplay = stringPreferencesKey("direction_display")
        val themeMode = stringPreferencesKey("theme_mode")
        val terrain3dDownloadMode = stringPreferencesKey("terrain3d_download_mode")
        val downloadConnection = stringPreferencesKey("download_connection")
        val corridorRadiusMeters = intPreferencesKey("corridor_radius_meters")
        val chunkSizeChoice = stringPreferencesKey("chunk_size_choice")
        val corridorDemMaxZoom = intPreferencesKey("corridor_dem_max_zoom")
        val storageCapBytes = longPreferencesKey("storage_cap_bytes")
    }

    companion object {
        const val DEFAULT_INTERVAL_SECONDS = 7
        val INTERVAL_CHOICES = listOf(3, 7, 12)

        const val DEFAULT_CORRIDOR_RADIUS_METERS = 1000
        const val DEFAULT_CORRIDOR_DEM_MAX_ZOOM = 12
        const val MIN_CORRIDOR_DEM_MAX_ZOOM = 10
        const val MAX_CORRIDOR_DEM_MAX_ZOOM = 14
        const val DEFAULT_STORAGE_CAP_BYTES = 10L * 1024 * 1024 * 1024

        /** Legacy stored values (1/15/30/60) map to the nearest current choice: 1→3, 15→12, 30→12, 60→12. */
        fun coerceInterval(stored: Int): Int = INTERVAL_CHOICES.minBy { kotlin.math.abs(it - stored) }

        /** Relief quality (DEM max zoom) is user-adjustable but always clamped to 10..14 on read. */
        fun coerceCorridorDemMaxZoom(stored: Int): Int = stored.coerceIn(MIN_CORRIDOR_DEM_MAX_ZOOM, MAX_CORRIDOR_DEM_MAX_ZOOM)
    }

    val intervalSeconds: Flow<Int> =
        dataStore.data.map { coerceInterval(it[Keys.intervalSeconds] ?: DEFAULT_INTERVAL_SECONDS) }

    val autoPauseEnabled: Flow<Boolean> =
        dataStore.data.map { it[Keys.autoPauseEnabled] ?: true }

    val heatmapMode: Flow<HeatmapMode> =
        dataStore.data.map {
            it[Keys.heatmapMode]?.let { raw -> runCatching { HeatmapMode.valueOf(raw) }.getOrNull() }
                ?: HeatmapMode.TRACES
        }

    suspend fun setIntervalSeconds(seconds: Int) {
        dataStore.edit { it[Keys.intervalSeconds] = seconds }
    }

    suspend fun setAutoPauseEnabled(enabled: Boolean) {
        dataStore.edit { it[Keys.autoPauseEnabled] = enabled }
    }

    suspend fun setHeatmapMode(mode: HeatmapMode) {
        dataStore.edit { it[Keys.heatmapMode] = mode.name }
    }

    /** True (default): tracks render on top of roads (below labels). False: below the road network. */
    val tracesAboveRoads: Flow<Boolean> =
        dataStore.data.map { it[Keys.tracesAboveRoads] ?: true }

    suspend fun setTracesAboveRoads(above: Boolean) {
        dataStore.edit { it[Keys.tracesAboveRoads] = above }
    }

    /** False (default). True: render the map in 3D mode. */
    val map3dEnabled: Flow<Boolean> =
        dataStore.data.map { it[Keys.map3dEnabled] ?: false }

    suspend fun setMap3dEnabled(enabled: Boolean) {
        dataStore.edit { it[Keys.map3dEnabled] = enabled }
    }

    /** True (default): toggling things shows a transient confirmation hint at the bottom of the screen. */
    val feedbackHintsEnabled: Flow<Boolean> =
        dataStore.data.map { it[Keys.feedbackHintsEnabled] ?: true }

    suspend fun setFeedbackHintsEnabled(enabled: Boolean) {
        dataStore.edit { it[Keys.feedbackHintsEnabled] = enabled }
    }

    /** False (default). True: record at maximum GPS fidelity regardless of battery cost. */
    val ultraPrecisionEnabled: Flow<Boolean> =
        dataStore.data.map { it[Keys.ultraPrecisionEnabled] ?: false }

    suspend fun setUltraPrecisionEnabled(enabled: Boolean) {
        dataStore.edit { it[Keys.ultraPrecisionEnabled] = enabled }
    }

    /** How the direction of travel is rendered on track lines. OFF by default. */
    val directionDisplay: Flow<DirectionDisplay> =
        dataStore.data.map {
            it[Keys.directionDisplay]?.let { raw -> runCatching { DirectionDisplay.valueOf(raw) }.getOrNull() }
                ?: DirectionDisplay.OFF
        }

    suspend fun setDirectionDisplay(mode: DirectionDisplay) {
        dataStore.edit { it[Keys.directionDisplay] = mode.name }
    }

    /** App colour scheme. SYSTEM (default) follows the device setting. */
    val themeMode: Flow<ThemeMode> =
        dataStore.data.map {
            it[Keys.themeMode]?.let { raw -> runCatching { ThemeMode.valueOf(raw) }.getOrNull() }
                ?: ThemeMode.SYSTEM
        }

    suspend fun setThemeMode(mode: ThemeMode) {
        dataStore.edit { it[Keys.themeMode] = mode.name }
    }

    /** Corridor 3D-terrain prefetch mode. ASK (default): prompt each time. */
    val terrain3dDownloadMode: Flow<Terrain3dDownloadMode> =
        dataStore.data.map {
            it[Keys.terrain3dDownloadMode]?.let { raw -> runCatching { Terrain3dDownloadMode.valueOf(raw) }.getOrNull() }
                ?: Terrain3dDownloadMode.ASK
        }

    suspend fun setTerrain3dDownloadMode(mode: Terrain3dDownloadMode) {
        dataStore.edit { it[Keys.terrain3dDownloadMode] = mode.name }
    }

    /** Network the corridor prefetch drain loop may use. WIFI_ONLY by default. */
    val downloadConnection: Flow<DownloadConnection> =
        dataStore.data.map {
            it[Keys.downloadConnection]?.let { raw -> runCatching { DownloadConnection.valueOf(raw) }.getOrNull() }
                ?: DownloadConnection.WIFI_ONLY
        }

    suspend fun setDownloadConnection(connection: DownloadConnection) {
        dataStore.edit { it[Keys.downloadConnection] = connection.name }
    }

    /** Corridor prefetch radius around the live position, in meters. 1000 by default. */
    val corridorRadiusMeters: Flow<Int> =
        dataStore.data.map { it[Keys.corridorRadiusMeters] ?: DEFAULT_CORRIDOR_RADIUS_METERS }

    suspend fun setCorridorRadiusMeters(meters: Int) {
        dataStore.edit { it[Keys.corridorRadiusMeters] = meters }
    }

    /** Corridor prefetch chunk grid size. MEDIUM by default. */
    val chunkSizeChoice: Flow<ChunkSizeChoice> =
        dataStore.data.map {
            it[Keys.chunkSizeChoice]?.let { raw -> runCatching { ChunkSizeChoice.valueOf(raw) }.getOrNull() }
                ?: ChunkSizeChoice.MEDIUM
        }

    suspend fun setChunkSizeChoice(choice: ChunkSizeChoice) {
        dataStore.edit { it[Keys.chunkSizeChoice] = choice.name }
    }

    /** Relief (DEM) quality as a max zoom level, 12 by default. Coerced to 10..14 on every read. */
    val corridorDemMaxZoom: Flow<Int> =
        dataStore.data.map { coerceCorridorDemMaxZoom(it[Keys.corridorDemMaxZoom] ?: DEFAULT_CORRIDOR_DEM_MAX_ZOOM) }

    suspend fun setCorridorDemMaxZoom(zoom: Int) {
        dataStore.edit { it[Keys.corridorDemMaxZoom] = zoom }
    }

    /** Corridor prefetch storage cap in bytes. 10 GB by default. */
    val storageCapBytes: Flow<Long> =
        dataStore.data.map { it[Keys.storageCapBytes] ?: DEFAULT_STORAGE_CAP_BYTES }

    suspend fun setStorageCapBytes(bytes: Long) {
        dataStore.edit { it[Keys.storageCapBytes] = bytes }
    }
}
