package com.personaltrack.data.settings

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.test.core.app.ApplicationProvider
import com.personaltrack.core.HudMetric
import com.personaltrack.core.UnitSystem
import com.personaltrack.recording.InterruptedRecordingNotice
import com.personaltrack.recording.InterruptionCause
import com.personaltrack.testing.MainDispatcherRule
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class SettingsRepositoryTest {
    private val testDispatcher = StandardTestDispatcher()

    @get:Rule
    val main = MainDispatcherRule(testDispatcher)

    @get:Rule
    val tmpFolder = TemporaryFolder()

    // The preferencesDataStore delegate is a process-wide singleton; each test gets its own store.
    // Scoped to testDispatcher (not Dispatchers.IO) so advanceUntilIdle() deterministically flushes writes.
    private val dataStoreScope = main.scope()

    @Test
    fun `coerceInterval maps legacy and current values to the nearest current choice`() {
        assertEquals(3, SettingsRepository.coerceInterval(1))
        assertEquals(12, SettingsRepository.coerceInterval(15))
        assertEquals(12, SettingsRepository.coerceInterval(30))
        assertEquals(12, SettingsRepository.coerceInterval(60))
        assertEquals(3, SettingsRepository.coerceInterval(3))
        assertEquals(7, SettingsRepository.coerceInterval(7))
        assertEquals(12, SettingsRepository.coerceInterval(12))
    }

    @Test
    fun `intervalSeconds defaults to the recommended 3 and coerces a legacy stored value on read`() =
        runTest(testDispatcher) {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val store =
                PreferenceDataStoreFactory.create(scope = dataStoreScope) {
                    File(tmpFolder.root, "settings.preferences_pb")
                }
            val settings = SettingsRepository(context, store)

            assertEquals(3, settings.intervalSeconds.first())
            assertEquals(RecommendedTrackingSettings.settings, settings.recordingSettings.first())

            settings.setIntervalSeconds(30)
            testDispatcher.scheduler.advanceUntilIdle()
            assertEquals(12, settings.intervalSeconds.first { it == 12 })
        }

    @Test
    fun `writing an unrelated key does not re-emit intervalSeconds`() =
        runTest(testDispatcher) {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val unrelatedKey = booleanPreferencesKey("show_waypoints")
            val store =
                PreferenceDataStoreFactory.create(scope = dataStoreScope) {
                    File(tmpFolder.root, "settings.preferences_pb")
                }
            val settings = SettingsRepository(context, store)

            val emissions = mutableListOf<Int>()
            val job = launch { settings.intervalSeconds.collect { emissions.add(it) } }
            testDispatcher.scheduler.advanceUntilIdle()
            assertEquals(listOf(3), emissions)

            // Every dataStore.data emission re-runs every flow's map{} regardless of which key
            // changed; distinctUntilChanged() must swallow the ones that produce the same value.
            store.edit { it[unrelatedKey] = true }
            testDispatcher.scheduler.advanceUntilIdle()
            assertEquals(listOf(3), emissions)

            job.cancel()
        }

    @Test
    fun `heatmapMode round-trips ALTITUDE and falls back to TRACES for an unknown stored value`() =
        runTest(testDispatcher) {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val heatmapModeKey = stringPreferencesKey("heatmap_mode")
            val store =
                PreferenceDataStoreFactory.create(scope = dataStoreScope) {
                    File(tmpFolder.root, "settings.preferences_pb")
                }
            val settings = SettingsRepository(context, store)

            assertEquals(HeatmapMode.TRACES, settings.heatmapMode.first())

            settings.setHeatmapMode(HeatmapMode.ALTITUDE)
            testDispatcher.scheduler.advanceUntilIdle()
            assertEquals(HeatmapMode.ALTITUDE, settings.heatmapMode.first())

            // A value the current enum doesn't recognize (a legacy build's removed mode, or a future
            // one this build predates) must degrade to the default rather than crash — the same
            // runCatching(valueOf) guard every enum-backed setting here relies on.
            store.edit { it[heatmapModeKey] = "NOT_A_REAL_MODE" }
            testDispatcher.scheduler.advanceUntilIdle()
            assertEquals(HeatmapMode.TRACES, settings.heatmapMode.first())
        }

    @Test
    fun `showWaypoints defaults to true when unset and round-trips false`() =
        runTest(testDispatcher) {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val store =
                PreferenceDataStoreFactory.create(scope = dataStoreScope) {
                    File(tmpFolder.root, "settings.preferences_pb")
                }
            val settings = SettingsRepository(context, store)

            assertEquals(true, settings.showWaypoints.first())

            settings.setShowWaypoints(false)
            testDispatcher.scheduler.advanceUntilIdle()
            assertEquals(false, settings.showWaypoints.first())
        }

    @Test
    fun `showWaypoints resets a stored false to true once and keeps a later user choice`() =
        runTest(testDispatcher) {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val showWaypointsKey = booleanPreferencesKey("show_waypoints")
            val markerKey = booleanPreferencesKey("show_waypoints_default_v2")
            val store =
                PreferenceDataStoreFactory.create(scope = dataStoreScope) {
                    File(tmpFolder.root, "settings.preferences_pb")
                }
            // An install that stored "hidden" before the default changed.
            store.edit { it[showWaypointsKey] = false }
            testDispatcher.scheduler.advanceUntilIdle()

            assertEquals(true, SettingsRepository(context, store).showWaypoints.first())
            assertEquals(true, store.data.first()[markerKey])

            // The user hides them again: the marker is set, so the reset does not run again.
            SettingsRepository(context, store).setShowWaypoints(false)
            testDispatcher.scheduler.advanceUntilIdle()
            assertEquals(false, SettingsRepository(context, store).showWaypoints.first())
        }

    @Test
    fun `unitSystem defaults to METRIC and round-trips IMPERIAL`() =
        runTest(testDispatcher) {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val store =
                PreferenceDataStoreFactory.create(scope = dataStoreScope) {
                    File(tmpFolder.root, "settings.preferences_pb")
                }
            val settings = SettingsRepository(context, store)

            assertEquals(UnitSystem.METRIC, settings.unitSystem.first())

            settings.setUnitSystem(UnitSystem.IMPERIAL)
            testDispatcher.scheduler.advanceUntilIdle()
            assertEquals(UnitSystem.IMPERIAL, settings.unitSystem.first())
        }

    @Test
    fun `hudMetrics defaults to DURATION and DISTANCE, round-trips a selection in enum order, and ignores unknown CSV entries`() =
        runTest(testDispatcher) {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val hudMetricsKey = stringPreferencesKey("hud_metrics")
            val store =
                PreferenceDataStoreFactory.create(scope = dataStoreScope) {
                    File(tmpFolder.root, "settings.preferences_pb")
                }
            val settings = SettingsRepository(context, store)

            assertEquals(listOf(HudMetric.DURATION, HudMetric.DISTANCE), settings.hudMetrics.first())

            settings.setHudMetrics(listOf(HudMetric.TOP_SPEED, HudMetric.ASCENT))
            testDispatcher.scheduler.advanceUntilIdle()
            assertEquals(
                listOf(HudMetric.TOP_SPEED, HudMetric.ASCENT),
                settings.hudMetrics.first { it == listOf(HudMetric.TOP_SPEED, HudMetric.ASCENT) },
            )

            // Stored out of enum order and with an unknown name mixed in: the unknown entry is
            // dropped and the result comes back in HudMetric declaration order, not CSV order.
            store.edit { it[hudMetricsKey] = "DISTANCE,NOT_A_REAL_METRIC,DURATION" }
            testDispatcher.scheduler.advanceUntilIdle()
            assertEquals(
                listOf(HudMetric.DURATION, HudMetric.DISTANCE),
                settings.hudMetrics.first { it == listOf(HudMetric.DURATION, HudMetric.DISTANCE) },
            )
        }

    @Test
    fun `setHudMetrics with an empty list is stored and read back as an empty list, not the default`() =
        runTest(testDispatcher) {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val store =
                PreferenceDataStoreFactory.create(scope = dataStoreScope) {
                    File(tmpFolder.root, "settings.preferences_pb")
                }
            val settings = SettingsRepository(context, store)

            settings.setHudMetrics(emptyList())
            testDispatcher.scheduler.advanceUntilIdle()
            assertEquals(emptyList<HudMetric>(), settings.hudMetrics.first { it.isEmpty() })
        }

    @Test
    fun `legendShowUnits defaults to true and round-trips false`() =
        runTest(testDispatcher) {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val store =
                PreferenceDataStoreFactory.create(scope = dataStoreScope) {
                    File(tmpFolder.root, "settings.preferences_pb")
                }
            val settings = SettingsRepository(context, store)

            assertEquals(true, settings.legendShowUnits.first())

            settings.setLegendShowUnits(false)
            testDispatcher.scheduler.advanceUntilIdle()
            assertEquals(false, settings.legendShowUnits.first { !it })
        }

    @Test
    fun `mapMenuLabels defaults to true and round-trips false`() =
        runTest(testDispatcher) {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val store =
                PreferenceDataStoreFactory.create(scope = dataStoreScope) {
                    File(tmpFolder.root, "settings.preferences_pb")
                }
            val settings = SettingsRepository(context, store)

            assertEquals(true, settings.mapMenuLabels.first())

            settings.setMapMenuLabels(false)
            testDispatcher.scheduler.advanceUntilIdle()
            assertEquals(false, settings.mapMenuLabels.first { !it })
        }

    @Test
    fun `smoothedTracksEnabled defaults to true and round-trips false`() =
        runTest(testDispatcher) {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val store =
                PreferenceDataStoreFactory.create(scope = dataStoreScope) {
                    File(tmpFolder.root, "settings.preferences_pb")
                }
            val settings = SettingsRepository(context, store)

            assertEquals(true, settings.smoothedTracksEnabled.first())

            settings.setSmoothedTracksEnabled(false)
            testDispatcher.scheduler.advanceUntilIdle()
            assertEquals(false, settings.smoothedTracksEnabled.first { !it })
        }

    @Test
    fun `setup manual steps persist, can be unticked and ignore unknown stored names`() =
        runTest(testDispatcher) {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val store =
                PreferenceDataStoreFactory.create(scope = dataStoreScope) {
                    File(tmpFolder.root, "settings.preferences_pb")
                }
            val settings = SettingsRepository(context, store)
            assertEquals(emptySet<SetupStepId>(), settings.setupManualDone.first())

            settings.setSetupStepDone(SetupStepId.LOCK_IN_RECENTS, true)
            settings.setSetupStepDone(SetupStepId.AUTOSTART, true)
            val key = stringSetPreferencesKey("setup_manual_done")
            store.edit { it[key] = (it[key] ?: emptySet()) + "GONE" }
            testDispatcher.scheduler.advanceUntilIdle()
            assertEquals(setOf(SetupStepId.LOCK_IN_RECENTS, SetupStepId.AUTOSTART), settings.setupManualDone.first())

            settings.setSetupStepDone(SetupStepId.LOCK_IN_RECENTS, false)
            testDispatcher.scheduler.advanceUntilIdle()
            assertEquals(setOf(SetupStepId.AUTOSTART), settings.setupManualDone.first())
        }

    @Test
    fun `interrupted recording notice is stored, read back and cleared`() =
        runTest(testDispatcher) {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val store =
                PreferenceDataStoreFactory.create(scope = dataStoreScope) {
                    File(tmpFolder.root, "settings.preferences_pb")
                }
            val settings = SettingsRepository(context, store)
            assertEquals(null, settings.interruptedRecording.first())

            val notice = InterruptedRecordingNotice(3L, 1_700_000_000_000L, InterruptionCause.SYSTEM)
            settings.setInterruptedRecording(notice)
            testDispatcher.scheduler.advanceUntilIdle()
            assertEquals(notice, settings.interruptedRecording.first())

            settings.setInterruptedRecording(null)
            testDispatcher.scheduler.advanceUntilIdle()
            assertEquals(null, settings.interruptedRecording.first())
        }
}
