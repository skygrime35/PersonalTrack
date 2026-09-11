package com.personaltrack.data.settings

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.test.core.app.ApplicationProvider
import com.personaltrack.core.HudMetric
import com.personaltrack.core.UnitSystem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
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
    val tmpFolder = TemporaryFolder()

    // The preferencesDataStore delegate is a process-wide singleton; each test gets its own store.
    // Scoped to testDispatcher (not Dispatchers.IO) so advanceUntilIdle() deterministically flushes writes.
    private val dataStoreScope = CoroutineScope(testDispatcher + SupervisorJob())

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        dataStoreScope.cancel()
    }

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
    fun `intervalSeconds defaults to 7 and coerces a legacy stored value on read`() =
        runTest(testDispatcher) {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val store =
                PreferenceDataStoreFactory.create(scope = dataStoreScope) {
                    File(tmpFolder.root, "settings.preferences_pb")
                }
            val settings = SettingsRepository(context, store)

            assertEquals(7, settings.intervalSeconds.first { it == 7 })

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
            assertEquals(listOf(7), emissions)

            // Every dataStore.data emission re-runs every flow's map{} regardless of which key
            // changed; distinctUntilChanged() must swallow the ones that produce the same value.
            store.edit { it[unrelatedKey] = true }
            testDispatcher.scheduler.advanceUntilIdle()
            assertEquals(listOf(7), emissions)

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
    fun `showWaypoints defaults to false and round-trips true`() =
        runTest(testDispatcher) {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val store =
                PreferenceDataStoreFactory.create(scope = dataStoreScope) {
                    File(tmpFolder.root, "settings.preferences_pb")
                }
            val settings = SettingsRepository(context, store)

            assertEquals(false, settings.showWaypoints.first())

            settings.setShowWaypoints(true)
            testDispatcher.scheduler.advanceUntilIdle()
            assertEquals(true, settings.showWaypoints.first())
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
    fun `locationSource defaults to FUSED, round-trips RAW_GPS and falls back to FUSED for an unknown stored value`() =
        runTest(testDispatcher) {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val locationSourceKey = stringPreferencesKey("location_source")
            val store =
                PreferenceDataStoreFactory.create(scope = dataStoreScope) {
                    File(tmpFolder.root, "settings.preferences_pb")
                }
            val settings = SettingsRepository(context, store)

            assertEquals(LocationSource.FUSED, settings.locationSource.first())

            settings.setLocationSource(LocationSource.RAW_GPS)
            testDispatcher.scheduler.advanceUntilIdle()
            assertEquals(LocationSource.RAW_GPS, settings.locationSource.first())

            // A value the current enum doesn't recognize degrades to the default rather than crash.
            store.edit { it[locationSourceKey] = "NOT_A_REAL_SOURCE" }
            testDispatcher.scheduler.advanceUntilIdle()
            assertEquals(LocationSource.FUSED, settings.locationSource.first())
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
}
