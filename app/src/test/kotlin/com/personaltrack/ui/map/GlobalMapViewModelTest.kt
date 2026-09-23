package com.personaltrack.ui.map

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.personaltrack.data.db.PersonalTrackDatabase
import com.personaltrack.data.db.TrackPointEntity
import com.personaltrack.data.db.TripEntity
import com.personaltrack.data.db.TripState
import com.personaltrack.data.db.WaypointEntity
import com.personaltrack.data.settings.HeatmapMode
import com.personaltrack.data.settings.MapMode
import com.personaltrack.data.settings.SettingsRepository
import com.personaltrack.recording.RecordingControllerImpl
import com.personaltrack.recording.RecordingSnapshot
import com.personaltrack.recording.RecordingState
import com.personaltrack.recording.RecordingStatus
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Exercises [GlobalMapViewModel]'s reactivity: the map must reflect the database continuously,
 * not just at first load, since a trip can complete while the screen is already open. Also covers
 * [GlobalMapViewModel.lastKnownTrackPoint], the fallback used by the "center on me" action when no
 * fresh GPS fix is available.
 */
@RunWith(RobolectricTestRunner::class)
class GlobalMapViewModelTest {
    private lateinit var db: PersonalTrackDatabase
    private lateinit var viewModel: GlobalMapViewModel
    private lateinit var collectorScope: CoroutineScope

    // GlobalMapViewModel throttles its live-trip merge via Flow.sample(1_000) on Dispatchers.Main
    // (see its own private SAMPLE_INTERVAL_MS): a dedicated, manually-driven scheduler backs Main
    // here so awaitCondition can advance that virtual clock explicitly. Deliberately NOT wrapped in
    // runTest: runTest's own scheduler auto-drains at test end, and sample()'s ticker is an infinite
    // delay loop (fixedPeriodTicker) that would hang such a drain forever if the two shared a
    // scheduler. Kept separate, it's simply discarded with the test instance — nothing to hang.
    private val mainScheduler = TestCoroutineScheduler()

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher(mainScheduler))
        RecordingState.snapshot.value = RecordingSnapshot()
        val application = ApplicationProvider.getApplicationContext<Application>()
        db =
            Room.inMemoryDatabaseBuilder(application, PersonalTrackDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        // RecordingControllerImpl.state is RecordingState.snapshot itself (see its own doc) — safe to
        // construct directly against this fresh, empty db, same rationale as RecordViewModelTest's own
        // real AppContainer.recordingController.
        val recordingController = RecordingControllerImpl(application, db.tripDao())
        viewModel = GlobalMapViewModel(db.tripDao(), db.waypointDao(), SettingsRepository(application), recordingController)
        // The live trip is only pulled while uiState is observed (see GlobalMapViewModel.liveState),
        // exactly as GlobalMapScreen always observes it.
        collectorScope = CoroutineScope(UnconfinedTestDispatcher(mainScheduler) + SupervisorJob())
        collectorScope.launch { viewModel.uiState.collect {} }
    }

    @After
    fun tearDown() {
        collectorScope.cancel()
        db.close()
        RecordingState.snapshot.value = RecordingSnapshot()
        Dispatchers.resetMain()
    }

    private suspend fun completeTrip(
        startTs: Long,
        points: List<TrackPointEntity>,
    ): Long {
        val tripId = db.tripDao().insertTrip(TripEntity(startTs = startTs, state = TripState.RECORDING))
        db.tripDao().insertPoints(points.map { it.copy(tripId = tripId) })
        db.tripDao().updateTrip(db.tripDao().getTrip(tripId)!!.copy(state = TripState.COMPLETED, endTs = startTs + 1))
        return tripId
    }

    @Test
    fun `reloads automatically when a trip completes after the screen is already open, without touching the filter`() =
        runBlocking {
            // Nothing recorded yet: the screen is empty.
            awaitCondition { !viewModel.uiState.value.isLoading }
            assertTrue(viewModel.uiState.value.allPoints.isEmpty())
            assertEquals(false, viewModel.uiState.value.hasAnyTripEver)

            // A trip completes while the ViewModel (and, in production, the screen) is alive.
            completeTrip(
                startTs = 0L,
                points =
                    listOf(
                        TrackPointEntity(tripId = 0, ts = 0L, lat = 45.0, lon = 5.0),
                        TrackPointEntity(tripId = 0, ts = 1_000L, lat = 45.01, lon = 5.01),
                    ),
            )

            awaitCondition { viewModel.uiState.value.allPoints.isNotEmpty() }
            assertEquals(2, viewModel.uiState.value.allPoints.size)
            assertTrue(viewModel.uiState.value.hasAnyTripEver)

            // A second trip completes: the map must pick it up too, still without any filter change.
            completeTrip(
                startTs = 2_000L,
                points =
                    listOf(
                        TrackPointEntity(tripId = 0, ts = 2_000L, lat = 46.0, lon = 6.0),
                        TrackPointEntity(tripId = 0, ts = 3_000L, lat = 46.01, lon = 6.01),
                    ),
            )

            awaitCondition { viewModel.uiState.value.allPoints.size == 4 }
            assertEquals(4, viewModel.uiState.value.allPoints.size)
            assertEquals(2, viewModel.uiState.value.tracksByTrip.size)
        }

    @Test
    fun `lastKnownTrackPoint returns null when nothing was ever recorded`() =
        runBlocking {
            assertNull(viewModel.lastKnownTrackPoint())
        }

    @Test
    fun `lastKnownTrackPoint returns the most recent fix across all trips`() =
        runBlocking {
            completeTrip(
                startTs = 0L,
                points =
                    listOf(
                        TrackPointEntity(tripId = 0, ts = 0L, lat = 45.0, lon = 5.0),
                        TrackPointEntity(tripId = 0, ts = 1_000L, lat = 45.01, lon = 5.01),
                    ),
            )
            completeTrip(
                startTs = 2_000L,
                points =
                    listOf(
                        TrackPointEntity(tripId = 0, ts = 2_000L, lat = 46.0, lon = 6.0),
                        TrackPointEntity(tripId = 0, ts = 5_000L, lat = 47.0, lon = 7.0),
                    ),
            )

            val last = viewModel.lastKnownTrackPoint()
            assertEquals(47.0, last?.lat)
            assertEquals(7.0, last?.lon)
        }

    @Test
    fun `an active recording trip appears live on the map, growing as points are inserted`() =
        runBlocking {
            awaitCondition { !viewModel.uiState.value.isLoading }
            assertTrue(viewModel.uiState.value.allPoints.isEmpty())

            val tripId = db.tripDao().insertTrip(TripEntity(startTs = 0L, state = TripState.RECORDING))
            // Recording is "now": it must show up even though it never completes in this test, and
            // it must count towards hasAnyTripEver so the "no trips" empty state doesn't flash.
            db.tripDao().insertPoint(TrackPointEntity(tripId = tripId, ts = 0L, lat = 48.0, lon = 2.0))

            awaitCondition { viewModel.uiState.value.allPoints.isNotEmpty() }
            assertEquals(1, viewModel.uiState.value.allPoints.size)
            assertTrue(viewModel.uiState.value.hasAnyTripEver)
            assertEquals(setOf(tripId), viewModel.uiState.value.tracksByTrip.keys)

            db.tripDao().insertPoint(TrackPointEntity(tripId = tripId, ts = 1_000L, lat = 48.001, lon = 2.001))

            awaitCondition { viewModel.uiState.value.allPoints.size == 2 }
            assertEquals(2, viewModel.uiState.value.allPoints.size)
        }

    @Test
    fun `the active trip is merged alongside completed trips, both shown together`() =
        runBlocking {
            completeTrip(
                startTs = 0L,
                points =
                    listOf(
                        TrackPointEntity(tripId = 0, ts = 0L, lat = 45.0, lon = 5.0),
                        TrackPointEntity(tripId = 0, ts = 1_000L, lat = 45.01, lon = 5.01),
                    ),
            )
            awaitCondition { viewModel.uiState.value.allPoints.size == 2 }

            val activeTripId = db.tripDao().insertTrip(TripEntity(startTs = 5_000L, state = TripState.RECORDING))
            db.tripDao().insertPoint(TrackPointEntity(tripId = activeTripId, ts = 5_000L, lat = 46.0, lon = 6.0))

            awaitCondition { viewModel.uiState.value.tracksByTrip.size == 2 }
            assertEquals(3, viewModel.uiState.value.allPoints.size)
        }

    @Test
    fun `the active trip is never excluded by the period filter, unlike completed trips`() =
        runBlocking {
            // A completed trip far in the past: excluded once the filter narrows to "this week".
            completeTrip(
                startTs = 1L,
                points =
                    listOf(
                        TrackPointEntity(tripId = 0, ts = 1L, lat = 45.0, lon = 5.0),
                        TrackPointEntity(tripId = 0, ts = 2L, lat = 45.01, lon = 5.01),
                    ),
            )
            val activeTripId = db.tripDao().insertTrip(TripEntity(startTs = 3L, state = TripState.RECORDING))
            db.tripDao().insertPoint(TrackPointEntity(tripId = activeTripId, ts = 3L, lat = 46.0, lon = 6.0))
            awaitCondition { viewModel.uiState.value.allPoints.size == 3 }

            viewModel.setDisplayFilter(
                TripDisplayFilter.Period(PeriodFilter.Custom(fromTs = 9_000_000_000_000L, toTs = 9_999_999_999_999L)),
            )

            // The old completed trip drops out of range, but the active trip's single fix remains.
            awaitCondition { viewModel.uiState.value.allPoints.size == 1 }
            assertEquals(activeTripId, viewModel.uiState.value.tracksByTrip.keys.single())
        }

    @Test
    fun `Selection loads only the chosen trips' points`() =
        runBlocking {
            val tripA =
                completeTrip(
                    startTs = 0L,
                    points =
                        listOf(
                            TrackPointEntity(tripId = 0, ts = 0L, lat = 45.0, lon = 5.0),
                            TrackPointEntity(tripId = 0, ts = 1_000L, lat = 45.01, lon = 5.01),
                        ),
                )
            val tripB =
                completeTrip(
                    startTs = 2_000L,
                    points =
                        listOf(
                            TrackPointEntity(tripId = 0, ts = 2_000L, lat = 46.0, lon = 6.0),
                            TrackPointEntity(tripId = 0, ts = 3_000L, lat = 46.01, lon = 6.01),
                        ),
                )
            completeTrip(
                startTs = 4_000L,
                points = listOf(TrackPointEntity(tripId = 0, ts = 4_000L, lat = 47.0, lon = 7.0)),
            )
            awaitCondition { viewModel.uiState.value.allPoints.size == 5 }

            viewModel.setDisplayFilter(TripDisplayFilter.Selection(setOf(tripA, tripB)))

            awaitCondition { viewModel.uiState.value.allPoints.size == 4 }
            assertEquals(setOf(tripA, tripB), viewModel.uiState.value.tracksByTrip.keys)
        }

    @Test
    fun `ActiveOnly keeps only the active pipeline, historical points disappear`() =
        runBlocking {
            completeTrip(
                startTs = 0L,
                points =
                    listOf(
                        TrackPointEntity(tripId = 0, ts = 0L, lat = 45.0, lon = 5.0),
                        TrackPointEntity(tripId = 0, ts = 1_000L, lat = 45.01, lon = 5.01),
                    ),
            )
            val activeTripId = db.tripDao().insertTrip(TripEntity(startTs = 5_000L, state = TripState.RECORDING))
            db.tripDao().insertPoint(TrackPointEntity(tripId = activeTripId, ts = 5_000L, lat = 46.0, lon = 6.0))
            awaitCondition { viewModel.uiState.value.allPoints.size == 3 }

            viewModel.setDisplayFilter(TripDisplayFilter.ActiveOnly)

            // The completed trip drops out entirely; the live recording keeps showing.
            awaitCondition { viewModel.uiState.value.allPoints.size == 1 }
            assertEquals(setOf(activeTripId), viewModel.uiState.value.tracksByTrip.keys)

            db.tripDao().insertPoint(TrackPointEntity(tripId = activeTripId, ts = 6_000L, lat = 46.001, lon = 6.001))
            awaitCondition { viewModel.uiState.value.allPoints.size == 2 }
        }

    @Test
    fun `waypoints follow the selection`() =
        runBlocking {
            val tripA =
                completeTrip(
                    startTs = 0L,
                    points = listOf(TrackPointEntity(tripId = 0, ts = 0L, lat = 45.0, lon = 5.0)),
                )
            val tripB =
                completeTrip(
                    startTs = 2_000L,
                    points = listOf(TrackPointEntity(tripId = 0, ts = 2_000L, lat = 46.0, lon = 6.0)),
                )
            db.waypointDao().insert(WaypointEntity(tripId = tripA, ts = 0L, lat = 45.0, lon = 5.0, name = "A"))
            db.waypointDao().insert(WaypointEntity(tripId = tripB, ts = 2_000L, lat = 46.0, lon = 6.0, name = "B"))
            awaitCondition { viewModel.uiState.value.waypoints.size == 2 }

            viewModel.setDisplayFilter(TripDisplayFilter.Selection(setOf(tripA)))

            awaitCondition { viewModel.uiState.value.waypoints.size == 1 }
            assertEquals("A", viewModel.uiState.value.waypoints.single().name)
        }

    @Test
    fun `map3dEnabled defaults to false and toggleMap3d flips it via the settings flow`() =
        runBlocking {
            awaitCondition { !viewModel.uiState.value.isLoading }
            assertEquals(false, viewModel.uiState.value.map3dEnabled)

            viewModel.toggleMap3d()
            awaitCondition { viewModel.uiState.value.map3dEnabled }
            assertTrue(viewModel.uiState.value.map3dEnabled)

            viewModel.toggleMap3d()
            awaitCondition { !viewModel.uiState.value.map3dEnabled }
            assertTrue(!viewModel.uiState.value.map3dEnabled)
        }

    @Test
    fun `mapMode defaults to STANDARD and cycleMapMode advances through the full loop back to STANDARD`() =
        runBlocking {
            awaitCondition { !viewModel.uiState.value.isLoading }
            assertEquals(MapMode.STANDARD, viewModel.uiState.value.mapMode)

            viewModel.cycleMapMode()
            awaitCondition { viewModel.uiState.value.mapMode == MapMode.TERRAIN }

            viewModel.cycleMapMode()
            awaitCondition { viewModel.uiState.value.mapMode == MapMode.SATELLITE }

            viewModel.cycleMapMode()
            awaitCondition { viewModel.uiState.value.mapMode == MapMode.IGN }

            viewModel.cycleMapMode()
            awaitCondition { viewModel.uiState.value.mapMode == MapMode.MINIMAL }

            viewModel.cycleMapMode()
            awaitCondition { viewModel.uiState.value.mapMode == MapMode.STANDARD }
            assertEquals(MapMode.STANDARD, viewModel.uiState.value.mapMode)
        }

    @Test
    fun `heatmapMode defaults to TRACES and toggleHeatmapMode advances through the full loop back to TRACES`() =
        runBlocking {
            awaitCondition { !viewModel.uiState.value.isLoading }
            assertEquals(HeatmapMode.TRACES, viewModel.uiState.value.heatmapMode)

            viewModel.toggleHeatmapMode()
            awaitCondition { viewModel.uiState.value.heatmapMode == HeatmapMode.CLASSIC }

            viewModel.toggleHeatmapMode()
            awaitCondition { viewModel.uiState.value.heatmapMode == HeatmapMode.HALO }

            viewModel.toggleHeatmapMode()
            awaitCondition { viewModel.uiState.value.heatmapMode == HeatmapMode.SPEED }

            viewModel.toggleHeatmapMode()
            awaitCondition { viewModel.uiState.value.heatmapMode == HeatmapMode.ALTITUDE }

            viewModel.toggleHeatmapMode()
            awaitCondition { viewModel.uiState.value.heatmapMode == HeatmapMode.TRACES }
            assertEquals(HeatmapMode.TRACES, viewModel.uiState.value.heatmapMode)
        }

    @Test
    fun `historicalDataVersion bumps when a trip starts or the filter changes, but not on further live ticks`() =
        runBlocking {
            awaitCondition { !viewModel.uiState.value.isLoading }
            val initialVersion = viewModel.uiState.value.historicalDataVersion

            // Starting a recording changes which trip id `historical` must exclude, so it reloads —
            // same trigger as today's tracksByTrip identity change, only now also surfaced here.
            val activeTripId = db.tripDao().insertTrip(TripEntity(startTs = 0L, state = TripState.RECORDING))
            db.tripDao().insertPoint(TrackPointEntity(tripId = activeTripId, ts = 0L, lat = 48.0, lon = 2.0))
            awaitCondition { viewModel.uiState.value.allPoints.isNotEmpty() }
            val versionAfterTripStart = viewModel.uiState.value.historicalDataVersion
            assertTrue(versionAfterTripStart > initialVersion)

            // Further points on the SAME active trip are live-only ticks: GlobalMapScreen's throttle
            // relies on this NOT bumping again, or it would recompute SPEED/ALTITUDE on every one.
            db.tripDao().insertPoint(TrackPointEntity(tripId = activeTripId, ts = 1_000L, lat = 48.001, lon = 2.001))
            awaitCondition { viewModel.uiState.value.allPoints.size == 2 }
            assertEquals(versionAfterTripStart, viewModel.uiState.value.historicalDataVersion)

            // A real historical change (the display filter) bumps it again, immediately.
            viewModel.setDisplayFilter(TripDisplayFilter.Period(PeriodFilter.ThisWeek))
            awaitCondition { viewModel.uiState.value.historicalDataVersion > versionAfterTripStart }
        }

    @Test
    fun `liveSummary is null outside RECORDING and reflects the live snapshot and points while recording`() =
        runBlocking {
            awaitCondition { viewModel.liveSummary.value == null }

            val tripId = db.tripDao().insertTrip(TripEntity(startTs = 0L, state = TripState.RECORDING))
            db.tripDao().insertPoint(TrackPointEntity(tripId = tripId, ts = 0L, lat = 45.0, lon = 5.0))
            RecordingState.snapshot.value =
                RecordingSnapshot(
                    status = RecordingStatus.RECORDING,
                    tripId = tripId,
                    distanceMeters = 250.0,
                    elapsedMillis = 30_000L,
                    movingTimeMillis = 25_000L,
                )

            // The live trip is itself sample()d at a fixed 1s cadence independent of when the trip
            // started (see LiveTrackFeed's own doc): liveSummary can turn non-null
            // on an earlier tick still carrying the pre-recording (empty) point list, so wait for
            // pointCount to actually catch up rather than just for non-null.
            awaitCondition { viewModel.liveSummary.value?.pointCount == 1 }
            val summary = viewModel.liveSummary.value!!
            assertEquals(250.0, summary.distanceMeters, 0.001)
            assertEquals(30_000L, summary.elapsedMillis)
            assertEquals(1, summary.pointCount)

            // Ending the trip (back to IDLE) drops the summary again.
            RecordingState.snapshot.value = RecordingSnapshot()
            awaitCondition { viewModel.liveSummary.value == null }
        }

    @Test
    fun `toggleWaypoints flips the visibility flag`() =
        runBlocking {
            awaitCondition { !viewModel.uiState.value.isLoading }
            assertEquals(false, viewModel.uiState.value.showWaypoints)

            viewModel.toggleWaypoints()
            awaitCondition { viewModel.uiState.value.showWaypoints }
            assertTrue(viewModel.uiState.value.showWaypoints)

            viewModel.toggleWaypoints()
            awaitCondition { !viewModel.uiState.value.showWaypoints }
            assertTrue(!viewModel.uiState.value.showWaypoints)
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
            // Bounded advance (never advanceUntilIdle — see mainScheduler's doc) lets a pending
            // sample() tick fire; the real delay alongside it gives Room's own background query
            // executor (untouched by Dispatchers.setMain) a genuine window to deliver its async Flow
            // emission before the next check.
            mainScheduler.advanceTimeBy(1_000)
            mainScheduler.runCurrent()
            delay(10)
        }
        assertTrue("condition never became true within ${timeoutMs}ms", check())
    }
}
