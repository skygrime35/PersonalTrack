package com.personaltrack.ui.record

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.personaltrack.data.AppContainer
import com.personaltrack.data.db.WaypointEntity
import com.personaltrack.data.settings.HeatmapMode
import com.personaltrack.data.settings.MapMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Exercises [RecordViewModel]'s map-surface controls added on top of the pre-existing recording
 * engine wiring: the settings-backed [RecordViewModel.mapMode]/[RecordViewModel.map3dEnabled]/
 * [RecordViewModel.heatmapMode] StateFlows and their cycle actions, the local (non-persisted)
 * [RecordViewModel.showWaypoints] toggle, and [RecordViewModel.waypoints] reacting to the DB.
 *
 * Uses a real [AppContainer] (unlike [com.personaltrack.ui.map.GlobalMapViewModelTest], which
 * hand-rolls an in-memory Room db + bare [com.personaltrack.data.settings.SettingsRepository]):
 * [AppContainer.recordingController] eagerly launches its orphan-trip recovery in its own init
 * block, which simply no-ops against the fresh, empty Robolectric-backed database — safe to
 * construct directly here, and closer to how [RecordScreen] actually wires the ViewModel.
 */
@RunWith(RobolectricTestRunner::class)
class RecordViewModelTest {
    private lateinit var container: AppContainer
    private lateinit var viewModel: RecordViewModel
    private lateinit var collectorScope: CoroutineScope

    // Same rationale as GlobalMapViewModelTest: a dedicated, manually-driven scheduler backs Main so
    // awaitCondition can advance virtual time explicitly. Kept separate from runBlocking's own clock
    // so nothing here risks an infinite-ticker hang at test end.
    private val mainScheduler = TestCoroutineScheduler()

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher(mainScheduler))
        val application = ApplicationProvider.getApplicationContext<Application>()
        container = AppContainer(application)
        viewModel = RecordViewModel(container, application)
        // mapMode/map3dEnabled/heatmapMode/waypoints are all stateIn(WhileSubscribed(...)): the
        // upstream flow only starts once something subscribes — exactly what RecordScreen's
        // collectAsStateWithLifecycle calls do in production. Without an active collector here,
        // reading `.value` alone would never see anything past the initial default.
        collectorScope = CoroutineScope(UnconfinedTestDispatcher(mainScheduler) + SupervisorJob())
        collectorScope.launch { viewModel.mapMode.collect {} }
        collectorScope.launch { viewModel.map3dEnabled.collect {} }
        collectorScope.launch { viewModel.heatmapMode.collect {} }
        collectorScope.launch { viewModel.waypoints.collect {} }
    }

    @After
    fun tearDown() {
        collectorScope.cancel()
        Dispatchers.resetMain()
    }

    @Test
    fun `heatmapMode defaults to TRACES and cycleHeatmapMode advances through the full loop back to TRACES`() =
        runBlocking {
            awaitCondition { viewModel.heatmapMode.value == HeatmapMode.TRACES }

            viewModel.cycleHeatmapMode()
            awaitCondition { viewModel.heatmapMode.value == HeatmapMode.HALO }

            viewModel.cycleHeatmapMode()
            awaitCondition { viewModel.heatmapMode.value == HeatmapMode.SPEED }

            viewModel.cycleHeatmapMode()
            awaitCondition { viewModel.heatmapMode.value == HeatmapMode.ALTITUDE }

            viewModel.cycleHeatmapMode()
            awaitCondition { viewModel.heatmapMode.value == HeatmapMode.TRACES }
            assertEquals(HeatmapMode.TRACES, viewModel.heatmapMode.value)
        }

    @Test
    fun `map3dEnabled defaults to false and toggleMap3d flips it back and forth`() =
        runBlocking {
            awaitCondition { !viewModel.map3dEnabled.value }

            viewModel.toggleMap3d()
            awaitCondition { viewModel.map3dEnabled.value }
            assertTrue(viewModel.map3dEnabled.value)

            viewModel.toggleMap3d()
            awaitCondition { !viewModel.map3dEnabled.value }
            assertTrue(!viewModel.map3dEnabled.value)
        }

    @Test
    fun `mapMode defaults to STANDARD and cycleMapMode advances through the full loop back to STANDARD`() =
        runBlocking {
            awaitCondition { viewModel.mapMode.value == MapMode.STANDARD }

            viewModel.cycleMapMode()
            awaitCondition { viewModel.mapMode.value == MapMode.TERRAIN }

            viewModel.cycleMapMode()
            awaitCondition { viewModel.mapMode.value == MapMode.SATELLITE }

            viewModel.cycleMapMode()
            awaitCondition { viewModel.mapMode.value == MapMode.IGN }

            viewModel.cycleMapMode()
            awaitCondition { viewModel.mapMode.value == MapMode.MINIMAL }

            viewModel.cycleMapMode()
            awaitCondition { viewModel.mapMode.value == MapMode.STANDARD }
            assertEquals(MapMode.STANDARD, viewModel.mapMode.value)
        }

    @Test
    fun `toggleWaypoints flips the local visibility flag, not backed by settings`() {
        assertEquals(false, viewModel.showWaypoints.value)

        viewModel.toggleWaypoints()
        assertTrue(viewModel.showWaypoints.value)

        viewModel.toggleWaypoints()
        assertTrue(!viewModel.showWaypoints.value)
    }

    @Test
    fun `waypoints emits the newly inserted waypoint`() =
        runBlocking {
            awaitCondition { viewModel.waypoints.value.isEmpty() }

            container.waypointDao.insert(
                WaypointEntity(tripId = null, ts = 1_000L, lat = 45.0, lon = 5.0, name = "Summit", note = "", photoPath = null),
            )

            awaitCondition { viewModel.waypoints.value.isNotEmpty() }
            assertEquals(1, viewModel.waypoints.value.size)
            assertEquals("Summit", viewModel.waypoints.value.single().name)
        }

    private suspend fun awaitCondition(
        // Wall-clock bound: Room's background executor runs in real time, and on the shared, heavily
        // loaded CI/dev host a full-suite run can starve it well past 5s (observed: ~6s in isolation).
        // Passing conditions return early, so a generous bound only costs time on a genuine failure.
        timeoutMs: Long = 30_000,
        check: () -> Boolean,
    ) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (check()) return
            mainScheduler.advanceTimeBy(1_000)
            mainScheduler.runCurrent()
            delay(10)
        }
        assertTrue("condition never became true within ${timeoutMs}ms", check())
    }
}
