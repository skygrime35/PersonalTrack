package com.personaltrack.ui.record

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.personaltrack.data.AppContainer
import com.personaltrack.data.db.TrackPointEntity
import com.personaltrack.data.db.TripEntity
import com.personaltrack.data.db.TripState
import com.personaltrack.data.db.WaypointEntity
import com.personaltrack.data.db.WaypointMediaType
import com.personaltrack.data.db.WaypointShape
import com.personaltrack.data.settings.HeatmapMode
import com.personaltrack.data.settings.MapMode
import com.personaltrack.data.trips.TripNaming
import com.personaltrack.recording.RecordingControllerImpl
import com.personaltrack.recording.RecordingSnapshot
import com.personaltrack.recording.RecordingState
import com.personaltrack.recording.RecordingStatus
import com.personaltrack.testing.MainDispatcherRule
import com.personaltrack.ui.common.PinStyle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Exercises [RecordViewModel]'s map-surface controls added on top of the pre-existing recording
 * engine wiring: the settings-backed [RecordViewModel.mapMode]/[RecordViewModel.map3dEnabled]/
 * [RecordViewModel.heatmapMode]/[RecordViewModel.showWaypoints] StateFlows and their toggle/cycle
 * actions, and [RecordViewModel.waypoints] reacting to the DB.
 *
 * Uses a real [AppContainer] (unlike [com.personaltrack.ui.map.GlobalMapViewModelTest], which
 * hand-rolls an in-memory Room db + bare [com.personaltrack.data.settings.SettingsRepository]):
 * [AppContainer.recordingController] eagerly launches its orphan-trip recovery in its own init
 * block, which simply no-ops against the fresh, empty Robolectric-backed database — safe to
 * construct directly here, and closer to how [RecordScreen] actually wires the ViewModel.
 *
 * [RecordingState.snapshot] is a process-wide singleton (see its own doc) — reset before/after each
 * test, same as [com.personaltrack.ui.stats.StatsViewModelTest], so no snapshot leaks across tests;
 * [RecordViewModel.waypoints] tests below drive it directly rather than going through the real
 * [AppContainer.recordingController] (which would start a foreground service).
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

    @get:Rule
    val main = MainDispatcherRule(UnconfinedTestDispatcher(mainScheduler))

    @Before
    fun setUp() {
        RecordingState.snapshot.value = RecordingSnapshot()
        val application = ApplicationProvider.getApplicationContext<Application>()
        // The shared live-track feed's sharing scope is the rule's, so it stops with the test.
        container = AppContainer(application, liveTrackScope = main.scope(Dispatchers.Main.immediate), orphanRecoveryGraceMillis = 0L)
        // The live track follows the trip that is RECORDING in Room (AppContainer.liveTrack): the
        // container's own orphan recovery must be done before a test inserts one, or it may finalize it.
        runBlocking { (container.recordingController as RecordingControllerImpl).orphanRecoveryJob.join() }
        viewModel = main.register(RecordViewModel(container, application))
        // mapMode/map3dEnabled/heatmapMode/waypoints are all stateIn(WhileSubscribed(...)): the
        // upstream flow only starts once something subscribes — exactly what RecordScreen's
        // collectAsStateWithLifecycle calls do in production. Without an active collector here,
        // reading `.value` alone would never see anything past the initial default.
        collectorScope = main.scope()
        collectorScope.launch { viewModel.mapMode.collect {} }
        collectorScope.launch { viewModel.map3dEnabled.collect {} }
        collectorScope.launch { viewModel.heatmapMode.collect {} }
        collectorScope.launch { viewModel.showWaypoints.collect {} }
        collectorScope.launch { viewModel.waypoints.collect {} }
        collectorScope.launch { viewModel.liveSummary.collect {} }
        collectorScope.launch { viewModel.currentTripName.collect {} }
        collectorScope.launch { viewModel.resumableTrips.collect {} }
    }

    @After
    fun tearDown() {
        RecordingState.snapshot.value = RecordingSnapshot()
    }

    @Test
    fun `heatmapMode defaults to TRACES and cycleHeatmapMode advances through the full loop back to TRACES`() =
        runBlocking {
            awaitCondition { viewModel.heatmapMode.value == HeatmapMode.TRACES }

            viewModel.cycleHeatmapMode()
            awaitCondition { viewModel.heatmapMode.value == HeatmapMode.CLASSIC }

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
    fun `showWaypoints defaults to true and toggleWaypoints flips it back and forth`() =
        runBlocking {
            awaitCondition { viewModel.showWaypoints.value }
            assertTrue(viewModel.showWaypoints.value)

            viewModel.toggleWaypoints()
            awaitCondition { !viewModel.showWaypoints.value }
            assertTrue(!viewModel.showWaypoints.value)

            viewModel.toggleWaypoints()
            awaitCondition { viewModel.showWaypoints.value }
            assertTrue(viewModel.showWaypoints.value)
        }

    @Test
    fun `waypoints reflects only the currently recording trip's own waypoints`() =
        runBlocking {
            awaitCondition { viewModel.waypoints.value.isEmpty() }

            // No active trip yet (IDLE): a waypoint saved without one must not appear.
            container.waypointDao.insert(
                WaypointEntity(tripId = null, ts = 1_000L, lat = 45.0, lon = 5.0, name = "Untracked", note = ""),
            )
            delay(50)
            assertTrue(viewModel.waypoints.value.isEmpty())

            // A waypoint belonging to a different (unrelated, completed) trip must not appear either.
            val otherTripId =
                container.tripDao.insertTrip(TripEntity(startTs = 0L, state = TripState.COMPLETED, endTs = 1L))
            container.waypointDao.insert(
                WaypointEntity(tripId = otherTripId, ts = 500L, lat = 44.0, lon = 4.0, name = "Elsewhere", note = ""),
            )
            delay(50)
            assertTrue(viewModel.waypoints.value.isEmpty())

            // A waypoint on the trip currently being recorded appears.
            val activeTripId = container.tripDao.insertTrip(TripEntity(startTs = 2_000L, state = TripState.RECORDING))
            RecordingState.snapshot.value = RecordingSnapshot(status = RecordingStatus.RECORDING, tripId = activeTripId)
            container.waypointDao.insert(
                WaypointEntity(tripId = activeTripId, ts = 2_500L, lat = 46.0, lon = 6.0, name = "Summit", note = ""),
            )

            awaitCondition { viewModel.waypoints.value.isNotEmpty() }
            assertEquals(1, viewModel.waypoints.value.size)
            assertEquals("Summit", viewModel.waypoints.value.single().name)

            // Ending the trip (back to IDLE) drops the waypoints again.
            RecordingState.snapshot.value = RecordingSnapshot()
            awaitCondition { viewModel.waypoints.value.isEmpty() }
        }

    @Test
    fun `liveSummary is null outside RECORDING and reflects the live snapshot and points while recording`() =
        runBlocking {
            awaitCondition { viewModel.liveSummary.value == null }

            val tripId = container.tripDao.insertTrip(TripEntity(startTs = 0L, state = TripState.RECORDING))
            container.tripDao.insertPoint(TrackPointEntity(tripId = tripId, ts = 0L, lat = 45.0, lon = 5.0))
            RecordingState.snapshot.value =
                RecordingSnapshot(
                    status = RecordingStatus.RECORDING,
                    tripId = tripId,
                    distanceMeters = 120.0,
                    elapsedMillis = 60_000L,
                    movingTimeMillis = 50_000L,
                )

            // The live trip is itself sample()d at a fixed 1s cadence independent of when the trip
            // started (see LiveTrackFeed's own doc): liveSummary can turn non-null
            // on an earlier tick still carrying the pre-recording (empty) point list, so wait for
            // pointCount to actually catch up rather than just for non-null.
            awaitCondition { viewModel.liveSummary.value?.pointCount == 1 }
            val summary = viewModel.liveSummary.value!!
            assertEquals(120.0, summary.distanceMeters, 0.001)
            assertEquals(60_000L, summary.elapsedMillis)
            assertEquals(50_000L, summary.movingMillis)
            assertEquals(1, summary.pointCount)

            // Ending the trip (back to IDLE) drops the summary again.
            RecordingState.snapshot.value = RecordingSnapshot()
            awaitCondition { viewModel.liveSummary.value == null }
        }

    @Test
    fun `currentTripName tracks the trip currently being recorded, falling back to the default name`() =
        runBlocking {
            awaitCondition { viewModel.currentTripName.value == null }

            val startTs = 1_700_000_000_000L
            val tripId = container.tripDao.insertTrip(TripEntity(startTs = startTs, state = TripState.RECORDING))
            RecordingState.snapshot.value = RecordingSnapshot(status = RecordingStatus.RECORDING, tripId = tripId)

            // No name set yet: falls back to the default, timestamp-derived display name.
            awaitCondition { viewModel.currentTripName.value == TripNaming.defaultName(startTs) }

            // A rename (however it reaches the DB) is reflected live.
            container.tripDao.renameTrip(tripId, "Coastal Hike")
            awaitCondition { viewModel.currentTripName.value == "Coastal Hike" }

            // Ending the trip (back to IDLE) drops the name again.
            RecordingState.snapshot.value = RecordingSnapshot()
            awaitCondition { viewModel.currentTripName.value == null }
        }

    @Test
    fun `renameTrip trims the name and persists it, but refuses to save a blank name`() =
        runBlocking {
            val startTs = 0L
            val tripId = container.tripDao.insertTrip(TripEntity(startTs = startTs, state = TripState.RECORDING))
            RecordingState.snapshot.value = RecordingSnapshot(status = RecordingStatus.RECORDING, tripId = tripId)
            awaitCondition { viewModel.currentTripName.value == TripNaming.defaultName(startTs) }

            // A blank (or all-whitespace) name is refused: the default display name is unchanged.
            viewModel.renameTrip(tripId, "   ")
            delay(50)
            assertEquals(TripNaming.defaultName(startTs), viewModel.currentTripName.value)

            // A real name is trimmed and persisted, reflected live via the same currentTripName flow.
            viewModel.renameTrip(tripId, "  Mountain Loop  ")
            awaitCondition { viewModel.currentTripName.value == "Mountain Loop" }

            // Ending the trip (back to IDLE) unregisters the live Room observer behind currentTripName
            // before tearDown() cancels collectorScope and resets Dispatchers.Main — same cleanup as
            // the currentTripName test above; skipping it here previously left that observer registered
            // into tearDown, racing a late Room callback against Dispatchers.resetMain().
            RecordingState.snapshot.value = RecordingSnapshot()
            awaitCondition { viewModel.currentTripName.value == null }
        }

    @Test
    fun `resumableTrips lists every completed trip, newest first`() =
        runBlocking {
            awaitCondition { viewModel.resumableTrips.value.isEmpty() }

            val olderId = container.tripDao.insertTrip(TripEntity(startTs = 0L, endTs = 1_000L, state = TripState.COMPLETED))
            val newerId = container.tripDao.insertTrip(TripEntity(startTs = 5_000L, endTs = 6_000L, state = TripState.COMPLETED))

            awaitCondition { viewModel.resumableTrips.value.size == 2 }
            assertEquals(listOf(newerId, olderId), viewModel.resumableTrips.value.map { it.id })
        }

    @Test
    fun `lastCompletedTrip mirrors the newest entry of resumableTrips`() =
        runBlocking {
            collectorScope.launch { viewModel.lastCompletedTrip.collect {} }
            awaitCondition { viewModel.resumableTrips.value.isEmpty() }
            assertEquals(null, viewModel.lastCompletedTrip.value)

            val olderId = container.tripDao.insertTrip(TripEntity(startTs = 0L, endTs = 1_000L, state = TripState.COMPLETED))
            awaitCondition { viewModel.resumableTrips.value.size == 1 }
            // lastCompletedTrip is a second stateIn hop off resumableTrips, updated on the Room thread
            // just after it: await it too, or a loaded host reads it one emission behind.
            awaitCondition { viewModel.lastCompletedTrip.value?.id == olderId }
            assertEquals(olderId, viewModel.lastCompletedTrip.value?.id)

            val newerId = container.tripDao.insertTrip(TripEntity(startTs = 5_000L, endTs = 6_000L, state = TripState.COMPLETED))
            awaitCondition { viewModel.resumableTrips.value.size == 2 }
            awaitCondition { viewModel.lastCompletedTrip.value?.id == newerId }
            assertEquals(newerId, viewModel.lastCompletedTrip.value?.id)
        }

    @Test
    fun `resume reopens an arbitrary (not just the most recently completed) trip, leaving the other one untouched`() =
        runBlocking {
            val olderId =
                container.tripDao.insertTrip(
                    TripEntity(startTs = 0L, endTs = 1_000L, distanceMeters = 50.0, state = TripState.COMPLETED),
                )
            val mostRecentId =
                container.tripDao.insertTrip(
                    TripEntity(startTs = 5_000L, endTs = 6_000L, distanceMeters = 900.0, state = TripState.COMPLETED),
                )
            awaitCondition { viewModel.resumableTrips.value.size == 2 }

            // Resumes the OLDER trip explicitly (as ResumeTripPicker's selection would), proving
            // RecordViewModel.resume isn't limited to lastCompletedTrip.
            viewModel.resume(olderId)

            // check is a plain (non-suspend) lambda, so poll the already-collected snapshot field
            // rather than a suspend DAO call — the DB assertions below run once this settles.
            awaitCondition { RecordingState.snapshot.value.tripId == olderId }

            val resumedTrip = container.tripDao.getTrip(olderId)!!
            assertEquals(TripState.RECORDING, resumedTrip.state)
            val untouchedTrip = container.tripDao.getTrip(mostRecentId)!!
            assertEquals(TripState.COMPLETED, untouchedTrip.state)
        }

    @Test
    fun `saveWaypoint inserts the waypoint and its media in order with trimmed titles and descriptions`() =
        runBlocking {
            viewModel.saveWaypoint(
                tripId = null,
                lat = 45.0,
                lon = 5.0,
                name = "Summit",
                note = "",
                style = PinStyle(colorHex = "#1E88E5", shape = WaypointShape.STAR, emoji = null),
                media =
                    listOf(
                        MediaDraft(WaypointMediaType.PHOTO, "photos/a.jpg", "  Peak  ", "  nice view  "),
                        MediaDraft(WaypointMediaType.VIDEO, "videos/b.mp4", "Pan", "360"),
                    ),
            )

            // Verified directly against the DAO (not viewModel.waypoints, which now scopes to the
            // active recording trip — this call saves with tripId = null, e.g. from IDLE).
            val waypoint = container.waypointDao.getAll().single()
            assertEquals("#1E88E5", waypoint.colorHex)
            assertEquals(WaypointShape.STAR, waypoint.shape)
            assertEquals(null, waypoint.emoji)
            val media = container.waypointDao.getMediaForWaypoint(waypoint.id)
            assertEquals(2, media.size)
            assertEquals(WaypointMediaType.PHOTO, media[0].type)
            assertEquals("photos/a.jpg", media[0].path)
            assertEquals("Peak", media[0].title)
            assertEquals("nice view", media[0].description)
            assertEquals(0, media[0].sortOrder)
            assertEquals(WaypointMediaType.VIDEO, media[1].type)
            assertEquals("videos/b.mp4", media[1].path)
            assertEquals(1, media[1].sortOrder)
        }

    @Test
    fun `saveWaypoint with an explicit ts stores it instead of the current time`() =
        runBlocking {
            val explicitTs = 1_700_000_000_000L

            viewModel.saveWaypoint(
                tripId = null,
                lat = 45.0,
                lon = 5.0,
                name = "Summit",
                note = "",
                style = PinStyle(colorHex = null, shape = WaypointShape.CIRCLE, emoji = null),
                media = emptyList(),
                ts = explicitTs,
            )

            val waypoint = container.waypointDao.getAll().single()
            assertEquals(explicitTs, waypoint.ts)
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
