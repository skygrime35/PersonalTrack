package com.personaltrack.ui.map

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.personaltrack.data.db.PersonalTrackDatabase
import com.personaltrack.data.db.TrackPointEntity
import com.personaltrack.data.db.TripEntity
import com.personaltrack.data.db.TripState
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
 * Exercises [GlobalMapViewModel.mapHudSummary]: split out of [GlobalMapViewModelTest] (anti-monolith
 * threshold, see `scripts/check_file_size.py`) rather than folded into it, same Robolectric/Room
 * setup duplicated since there is no shared base class for these ViewModel tests in this codebase.
 */
@RunWith(RobolectricTestRunner::class)
class GlobalMapHudSummaryTest {
    private lateinit var db: PersonalTrackDatabase
    private lateinit var viewModel: GlobalMapViewModel
    private lateinit var collectorScope: CoroutineScope

    // See GlobalMapViewModelTest's own identical field for why this is separate from runBlocking's
    // scheduler.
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
    fun `mapHudSummary is null when nothing was ever recorded`() =
        runBlocking {
            awaitCondition { !viewModel.uiState.value.isLoading }
            assertNull(viewModel.mapHudSummary.value)
        }

    @Test
    fun `mapHudSummary aggregates every completed trip currently shown, summing distance points and per-trip elevation`() =
        runBlocking {
            completeTrip(
                startTs = 0L,
                points =
                    listOf(
                        TrackPointEntity(tripId = 0, ts = 0L, lat = 45.000, lon = 5.000, altitude = 100.0),
                        TrackPointEntity(tripId = 0, ts = 120_000L, lat = 45.002, lon = 5.000, altitude = 110.0),
                    ),
            )
            completeTrip(
                startTs = 300_000L,
                points =
                    listOf(
                        TrackPointEntity(tripId = 0, ts = 300_000L, lat = 46.000, lon = 6.000, altitude = 200.0),
                        TrackPointEntity(tripId = 0, ts = 420_000L, lat = 46.002, lon = 6.000, altitude = 190.0),
                    ),
            )

            // Both trips' reload, not an intermediate one that only saw the first trip completed.
            awaitCondition { viewModel.mapHudSummary.value?.pointCount == 4 }
            val summary = viewModel.mapHudSummary.value!!
            assertTrue(summary.distanceMeters > 0.0)
            // Fixes are two minutes apart: altitudes are averaged over +-45 s before the hysteresis.
            // Trip 1 climbs 100 -> 110 (+10 ascent); trip 2 descends 200 -> 190 (+10 descent) — grouped
            // per trip, so no fake jump is invented between the two trips' altitudes.
            assertEquals(10.0, summary.ascentMeters, 0.0001)
            assertEquals(10.0, summary.descentMeters, 0.0001)
        }

    @Test
    fun `mapHudSummary merges the live active trip on top of the completed-trip aggregate`() =
        runBlocking {
            completeTrip(
                startTs = 0L,
                points =
                    listOf(
                        TrackPointEntity(tripId = 0, ts = 0L, lat = 45.0, lon = 5.0),
                        TrackPointEntity(tripId = 0, ts = 10_000L, lat = 45.002, lon = 5.0),
                    ),
            )
            awaitCondition { viewModel.mapHudSummary.value != null }
            val beforeDistance = viewModel.mapHudSummary.value!!.distanceMeters

            val activeTripId = db.tripDao().insertTrip(TripEntity(startTs = 20_000L, state = TripState.RECORDING))
            db.tripDao().insertPoint(TrackPointEntity(tripId = activeTripId, ts = 20_000L, lat = 46.0, lon = 6.0))
            RecordingState.snapshot.value =
                RecordingSnapshot(
                    status = RecordingStatus.RECORDING,
                    tripId = activeTripId,
                    distanceMeters = 500.0,
                    elapsedMillis = 15_000L,
                    movingTimeMillis = 12_000L,
                )

            awaitCondition { viewModel.mapHudSummary.value?.distanceMeters == beforeDistance + 500.0 }
            assertEquals(beforeDistance + 500.0, viewModel.mapHudSummary.value!!.distanceMeters, 0.001)
        }

    @Test
    fun `mapHudSummary drops a completed trip once the period filter excludes it`() =
        runBlocking {
            completeTrip(
                startTs = 1L,
                points =
                    listOf(
                        TrackPointEntity(tripId = 0, ts = 1L, lat = 45.0, lon = 5.0),
                        TrackPointEntity(tripId = 0, ts = 2L, lat = 45.002, lon = 5.0),
                    ),
            )
            awaitCondition { viewModel.mapHudSummary.value != null }

            viewModel.setDisplayFilter(
                TripDisplayFilter.Period(PeriodFilter.Custom(fromTs = 9_000_000_000_000L, toTs = 9_999_999_999_999L)),
            )

            awaitCondition { viewModel.mapHudSummary.value == null }
        }

    /**
     * This ViewModel outlives its screen (bottom-nav back stack, display off): once nothing observes
     * [GlobalMapViewModel.uiState] for the grace period, the live trip must stop being pulled, and
     * come back as soon as the screen observes it again.
     */
    @Test
    fun `the live trip is only pulled while the screen observes uiState`() =
        runBlocking {
            awaitCondition { !viewModel.uiState.value.isLoading }
            collectorScope.cancel()
            mainScheduler.advanceTimeBy(6_000)
            mainScheduler.runCurrent()

            val activeTripId = db.tripDao().insertTrip(TripEntity(startTs = 0L, state = TripState.RECORDING))
            db.tripDao().insertPoint(TrackPointEntity(tripId = activeTripId, ts = 0L, lat = 46.0, lon = 6.0))
            RecordingState.snapshot.value = RecordingSnapshot(status = RecordingStatus.RECORDING, tripId = activeTripId)
            repeat(20) {
                mainScheduler.advanceTimeBy(1_000)
                mainScheduler.runCurrent()
                delay(10)
            }
            assertTrue(activeTripId !in viewModel.uiState.value.tracksByTrip.keys)
            assertNull(viewModel.liveSummary.value)

            collectorScope = CoroutineScope(UnconfinedTestDispatcher(mainScheduler) + SupervisorJob())
            collectorScope.launch { viewModel.uiState.collect {} }
            awaitCondition { activeTripId in viewModel.uiState.value.tracksByTrip.keys }
            awaitCondition { viewModel.liveSummary.value != null }
        }

    private suspend fun awaitCondition(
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
