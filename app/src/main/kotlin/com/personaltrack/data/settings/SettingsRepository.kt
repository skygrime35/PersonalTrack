package com.personaltrack.data.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.personaltrack.core.HudMetric
import com.personaltrack.core.UnitSystem
import com.personaltrack.recording.InterruptedRecordingNotice
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map

private val Context.dataStore by preferencesDataStore(name = "settings")

/**
 * Heatmap rendering mode on the global map (switchable, must-have #8). TRACES overlays every trip
 * as a line; CLASSIC draws every trip as a single plain line with no shading/blending (see
 * [TrackRenderer.CLASSIC_COLOR][com.personaltrack.map.TrackRenderer]); HALO renders a density
 * heatmap; SPEED and ALTITUDE color per-pair segments by their speed/elevation (see
 * [SpeedColorScale][com.personaltrack.map.SpeedColorScale] /
 * [AltitudeColorScale][com.personaltrack.map.AltitudeColorScale]).
 */
enum class HeatmapMode { TRACES, CLASSIC, HALO, SPEED, ALTITUDE }

/** Direction-of-travel rendering on track lines: chevron arrows, animated flow, or both. */
enum class DirectionDisplay { OFF, CHEVRONS, ANIMATED, BOTH }

/** App-wide colour scheme: follow the system setting, or force light/dark regardless of it. */
enum class ThemeMode { SYSTEM, LIGHT, DARK }

/**
 * Base-map mode, Google-Maps style. STANDARD = OpenFreeMap plan (liberty/dark per theme);
 * TERRAIN = plan + always-on hillshade; SATELLITE = Esri World Imagery raster (online-only,
 * no offline coverage, no dark variant); IGN = Géoplateforme Plan IGN v2 raster (online-only,
 * France coverage, no dark variant); MINIMAL = OpenFreeMap positron.
 */
enum class MapMode { STANDARD, TERRAIN, SATELLITE, IGN, MINIMAL }

// The preferencesDataStore delegate is a process-wide singleton; tests inject an isolated store.
class SettingsRepository(context: Context, private val dataStore: DataStore<Preferences> = context.dataStore) {
    private object Keys {
        val intervalSeconds = intPreferencesKey("interval_seconds")
        val autoPauseEnabled = booleanPreferencesKey("auto_pause_enabled")
        val heatmapMode = stringPreferencesKey("heatmap_mode")
        val tracesAboveRoads = booleanPreferencesKey("traces_above_roads")
        val map3dEnabled = booleanPreferencesKey("map_3d_enabled")
        val showWaypoints = booleanPreferencesKey("show_waypoints")
        val showWaypointsDefaultV2 = booleanPreferencesKey("show_waypoints_default_v2")
        val feedbackHintsEnabled = booleanPreferencesKey("feedback_hints_enabled")
        val ultraPrecisionEnabled = booleanPreferencesKey("ultra_precision_enabled")
        val directionDisplay = stringPreferencesKey("direction_display")
        val themeMode = stringPreferencesKey("theme_mode")
        val mapMode = stringPreferencesKey("map_mode")
        val metricsHealVersion = intPreferencesKey("metrics_heal_version")
        val unitSystem = stringPreferencesKey("unit_system")
        val hudMetrics = stringPreferencesKey("hud_metrics")
        val legendShowUnits = booleanPreferencesKey("legend_show_units")
        val mapMenuLabels = booleanPreferencesKey("map_menu_labels")
        val smoothedTracksEnabled = booleanPreferencesKey("smoothed_tracks_enabled")
        val setupManualDone = stringSetPreferencesKey("setup_manual_done")
        val interruptedRecording = stringPreferencesKey("interrupted_recording")
    }

    companion object {
        const val DEFAULT_INTERVAL_SECONDS = RecommendedTrackingSettings.INTERVAL_SECONDS
        val INTERVAL_CHOICES = listOf(3, 7, 12)
        val DEFAULT_HUD_METRICS = listOf(HudMetric.DURATION, HudMetric.DISTANCE)

        /** Legacy stored values (1/15/30/60) map to the nearest current choice: 1→3, 15→12, 30→12, 60→12. */
        fun coerceInterval(stored: Int): Int = INTERVAL_CHOICES.minBy { kotlin.math.abs(it - stored) }
    }

    val intervalSeconds: Flow<Int> =
        dataStore.data.map { coerceInterval(it[Keys.intervalSeconds] ?: DEFAULT_INTERVAL_SECONDS) }.distinctUntilChanged()

    val autoPauseEnabled: Flow<Boolean> =
        dataStore.data.map { it[Keys.autoPauseEnabled] ?: RecommendedTrackingSettings.AUTO_PAUSE }.distinctUntilChanged()

    val heatmapMode: Flow<HeatmapMode> = enumFlow(Keys.heatmapMode, HeatmapMode.TRACES)

    suspend fun setIntervalSeconds(seconds: Int) {
        dataStore.edit { it[Keys.intervalSeconds] = seconds }
    }

    suspend fun setAutoPauseEnabled(enabled: Boolean) {
        dataStore.edit { it[Keys.autoPauseEnabled] = enabled }
    }

    /** [intervalSeconds], [ultraPrecisionEnabled] and [autoPauseEnabled] off one snapshot (see [RecordingSettings]). */
    val recordingSettings: Flow<RecordingSettings> =
        dataStore.data.map {
            RecordingSettings(
                intervalSeconds = coerceInterval(it[Keys.intervalSeconds] ?: DEFAULT_INTERVAL_SECONDS),
                ultraPrecision = it[Keys.ultraPrecisionEnabled] ?: RecommendedTrackingSettings.ULTRA_PRECISION,
                autoPause = it[Keys.autoPauseEnabled] ?: RecommendedTrackingSettings.AUTO_PAUSE,
            )
        }.distinctUntilChanged()

    /** Writes the three recording settings in one edit; each flow above still emits its own change. */
    suspend fun setRecordingSettings(settings: RecordingSettings) {
        dataStore.edit {
            it[Keys.intervalSeconds] = settings.intervalSeconds
            it[Keys.ultraPrecisionEnabled] = settings.ultraPrecision
            it[Keys.autoPauseEnabled] = settings.autoPause
        }
    }

    suspend fun setHeatmapMode(mode: HeatmapMode) = setEnum(Keys.heatmapMode, mode)

    /** True (default): tracks render on top of roads (below labels). False: below the road network. */
    val tracesAboveRoads: Flow<Boolean> =
        dataStore.data.map { it[Keys.tracesAboveRoads] ?: true }.distinctUntilChanged()

    suspend fun setTracesAboveRoads(above: Boolean) {
        dataStore.edit { it[Keys.tracesAboveRoads] = above }
    }

    /** False (default). True: render the map in 3D mode. */
    val map3dEnabled: Flow<Boolean> =
        dataStore.data.map { it[Keys.map3dEnabled] ?: false }.distinctUntilChanged()

    suspend fun setMap3dEnabled(enabled: Boolean) {
        dataStore.edit { it[Keys.map3dEnabled] = enabled }
    }

    /**
     * True (default): show waypoint markers on the map. The first read after the default changed
     * from hidden to shown resets a stored `false` to `true` once (marked by
     * [Keys.showWaypointsDefaultV2]); a user toggle written by [setShowWaypoints] is kept after that.
     */
    val showWaypoints: Flow<Boolean> =
        flow {
            migrateShowWaypointsDefault()
            emitAll(dataStore.data.map { it[Keys.showWaypoints] ?: true }.distinctUntilChanged())
        }

    suspend fun setShowWaypoints(enabled: Boolean) {
        dataStore.edit {
            it[Keys.showWaypoints] = enabled
            it[Keys.showWaypointsDefaultV2] = true
        }
    }

    /** One-time reset of [showWaypoints] to shown; the marker check and the write are one atomic edit. */
    private suspend fun migrateShowWaypointsDefault() {
        if (dataStore.data.first()[Keys.showWaypointsDefaultV2] == true) return
        dataStore.edit {
            if (it[Keys.showWaypointsDefaultV2] != true) {
                it[Keys.showWaypoints] = true
                it[Keys.showWaypointsDefaultV2] = true
            }
        }
    }

    /** True (default): toggling things shows a transient confirmation hint at the bottom of the screen. */
    val feedbackHintsEnabled: Flow<Boolean> =
        dataStore.data.map { it[Keys.feedbackHintsEnabled] ?: true }.distinctUntilChanged()

    suspend fun setFeedbackHintsEnabled(enabled: Boolean) {
        dataStore.edit { it[Keys.feedbackHintsEnabled] = enabled }
    }

    /** False (default). True: record at maximum GPS fidelity regardless of battery cost. */
    val ultraPrecisionEnabled: Flow<Boolean> =
        dataStore.data.map { it[Keys.ultraPrecisionEnabled] ?: RecommendedTrackingSettings.ULTRA_PRECISION }.distinctUntilChanged()

    suspend fun setUltraPrecisionEnabled(enabled: Boolean) {
        dataStore.edit { it[Keys.ultraPrecisionEnabled] = enabled }
    }

    /** How the direction of travel is rendered on track lines. OFF by default. */
    val directionDisplay: Flow<DirectionDisplay> = enumFlow(Keys.directionDisplay, DirectionDisplay.OFF)

    suspend fun setDirectionDisplay(mode: DirectionDisplay) = setEnum(Keys.directionDisplay, mode)

    /** App colour scheme. SYSTEM (default) follows the device setting. */
    val themeMode: Flow<ThemeMode> = enumFlow(Keys.themeMode, ThemeMode.SYSTEM)

    /** Base-map mode (see [MapMode]). STANDARD by default; applies to every map surface. */
    val mapMode: Flow<MapMode> = enumFlow(Keys.mapMode, MapMode.STANDARD)

    suspend fun setMapMode(mode: MapMode) = setEnum(Keys.mapMode, mode)

    suspend fun setThemeMode(mode: ThemeMode) = setEnum(Keys.themeMode, mode)

    /** One-shot data-heal tracking (see [com.personaltrack.data.trips.MetricsHealer]): 0 (default)
     *  means no heal pass has ever run on this device. */
    val metricsHealVersion: Flow<Int> =
        dataStore.data.map { it[Keys.metricsHealVersion] ?: 0 }.distinctUntilChanged()

    suspend fun setMetricsHealVersion(version: Int) {
        dataStore.edit { it[Keys.metricsHealVersion] = version }
    }

    /** Display unit system (see [UnitSystem]). METRIC by default; GPX files always store meters. */
    val unitSystem: Flow<UnitSystem> = enumFlow(Keys.unitSystem, UnitSystem.METRIC)

    suspend fun setUnitSystem(units: UnitSystem) = setEnum(Keys.unitSystem, units)

    /**
     * HUD frame metrics, in [HudMetric] declaration order (stable regardless of stored/CSV order —
     * see [HudMetric]'s own doc). [DEFAULT_HUD_METRICS] only when the key was never written; an
     * explicitly stored empty string yields an empty list (no HUD metrics shown), and unknown names
     * in the CSV (a future build's removed metric) are silently dropped.
     */
    val hudMetrics: Flow<List<HudMetric>> =
        dataStore.data.map { prefs ->
            val raw = prefs[Keys.hudMetrics] ?: return@map DEFAULT_HUD_METRICS
            val selected =
                raw.split(",")
                    .filter { it.isNotBlank() }
                    .mapNotNull { name -> runCatching { HudMetric.valueOf(name) }.getOrNull() }
                    .toSet()
            HudMetric.entries.filter { it in selected }
        }.distinctUntilChanged()

    suspend fun setHudMetrics(metrics: List<HudMetric>) {
        dataStore.edit { it[Keys.hudMetrics] = metrics.joinToString(",") { metric -> metric.name } }
    }

    /** True (default): the legend/HUD show unit suffixes ("km", "km/h") alongside values. */
    val legendShowUnits: Flow<Boolean> =
        dataStore.data.map { it[Keys.legendShowUnits] ?: true }.distinctUntilChanged()

    suspend fun setLegendShowUnits(enabled: Boolean) {
        dataStore.edit { it[Keys.legendShowUnits] = enabled }
    }

    /** True (default): the map speed-dial menu (`MapActionsMenu`) shows a text label next to each
     *  item's icon. False: icons only. */
    val mapMenuLabels: Flow<Boolean> =
        dataStore.data.map { it[Keys.mapMenuLabels] ?: true }.distinctUntilChanged()

    suspend fun setMapMenuLabels(enabled: Boolean) {
        dataStore.edit { it[Keys.mapMenuLabels] = enabled }
    }

    /** True (default): recorded tracks are drawn smoothed
     *  ([com.personaltrack.stats.smoothing.RobustTrackSmoother]). False: the stored fixes as they are.
     *  Display only: the GPX export always writes the recorded geometry, and every distance and moving
     *  time is the smoothed-geometry total ([com.personaltrack.stats.smoothing.SmoothedTotals]) whatever
     *  this says. */
    val smoothedTracksEnabled: Flow<Boolean> =
        dataStore.data.map { it[Keys.smoothedTracksEnabled] ?: true }.distinctUntilChanged()

    suspend fun setSmoothedTracksEnabled(enabled: Boolean) {
        dataStore.edit { it[Keys.smoothedTracksEnabled] = enabled }
    }

    /** Manual setup-checklist steps the user ticked (see [SetupChecklist]); unknown stored names are ignored. */
    val setupManualDone: Flow<Set<SetupStepId>> =
        dataStore.data
            .map { prefs -> SetupStepId.entries.filter { it.name in (prefs[Keys.setupManualDone] ?: emptySet()) }.toSet() }
            .distinctUntilChanged()

    suspend fun setSetupStepDone(
        id: SetupStepId,
        done: Boolean,
    ) {
        dataStore.edit {
            val current = it[Keys.setupManualDone] ?: emptySet()
            it[Keys.setupManualDone] = if (done) current + id.name else current - id.name
        }
    }

    /** The pending "recording interrupted" notice, null when none; cleared once the user dismisses it. */
    val interruptedRecording: Flow<InterruptedRecordingNotice?> =
        dataStore.data.map { InterruptedRecordingNotice.decode(it[Keys.interruptedRecording]) }.distinctUntilChanged()

    suspend fun setInterruptedRecording(notice: InterruptedRecordingNotice?) {
        dataStore.edit {
            if (notice == null) it.remove(Keys.interruptedRecording) else it[Keys.interruptedRecording] = notice.encode()
        }
    }

    /**
     * Shared read side of every enum-backed setting above: [default] when the key was never
     * written, and also when it holds a name the current [T] doesn't recognize (a legacy build's
     * removed value, or a future one this build predates) — same `runCatching(valueOf)` degrade
     * every one of them relied on before this was factored out.
     */
    private inline fun <reified T : Enum<T>> enumFlow(
        key: Preferences.Key<String>,
        default: T,
    ): Flow<T> =
        dataStore.data
            .map { prefs -> prefs[key]?.let { raw -> runCatching { enumValueOf<T>(raw) }.getOrNull() } ?: default }
            .distinctUntilChanged()

    /** Shared write side of every enum-backed setting above: stores [value]'s name verbatim. */
    private suspend inline fun <reified T : Enum<T>> setEnum(
        key: Preferences.Key<String>,
        value: T,
    ) {
        dataStore.edit { it[key] = value.name }
    }
}
