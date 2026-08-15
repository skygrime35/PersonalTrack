package com.personaltrack.ui.stats

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.personaltrack.data.db.PersonalTrackDatabase
import com.personaltrack.data.db.TripEntity
import com.personaltrack.data.db.TripState
import com.personaltrack.recording.RecordingSnapshot
import com.personaltrack.recording.RecordingState
import com.personaltrack.recording.RecordingStatus
import com.personaltrack.stats.Granularity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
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
 * Exercises [StatsViewModel]'s live overlay: completed trips (heavy recompute, triggered once per
 * change) plus the trip currently RECORDING mirrored from [RecordingState.snapshot] (light
 * recompute, [com.personaltrack.stats.StatsEngine.periodSeries]/[com.personaltrack.stats.StatsEngine.records]
 * only). Same Robolectric + in-memory Room pattern as
 * [com.personaltrack.ui.history.HistoryViewModelTest]. [RecordingState.snapshot] is a process-wide
 * singleton (see its own doc) — reset before/after each test so no snapshot leaks across tests.
 */
@RunWith(RobolectricTestRunner::class)
class StatsViewModelTest {
    private lateinit var db: PersonalTrackDatabase
    private lateinit var viewModel: StatsViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        RecordingState.snapshot.value = RecordingSnapshot()
        val application = ApplicationProvider.getApplicationContext<Application>()
        db =
            Room.inMemoryDatabaseBuilder(application, PersonalTrackDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        viewModel = StatsViewModel(db.tripDao(), RecordingState.snapshot)
    }

    @After
    fun tearDown() {
        db.close()
        RecordingState.snapshot.value = RecordingSnapshot()
        Dispatchers.resetMain()
    }

    private suspend fun seedCompletedTrip(distanceMeters: Double): Long =
        db.tripDao().insertTrip(
            TripEntity(
                startTs = 0L,
                endTs = 10_000L,
                distanceMeters = distanceMeters,
                movingTimeMillis = 10_000L,
                state = TripState.COMPLETED,
            ),
        )

    private suspend fun seedRecordingTrip(): Long = db.tripDao().insertTrip(TripEntity(startTs = 0L, state = TripState.RECORDING))

    @Test
    fun `loaded totals include the live recording`() =
        runBlocking {
            seedCompletedTrip(1000.0)
            val recordingTripId = seedRecordingTrip()
            RecordingState.snapshot.value =
                RecordingSnapshot(
                    status = RecordingStatus.RECORDING,
                    tripId = recordingTripId,
                    startedAtTs = 0L,
                    distanceMeters = 500.0,
                    movingTimeMillis = 5_000L,
                )

            awaitCondition { (viewModel.state.value as? StatsUiState.Loaded)?.records?.totalTrips == 2 }

            val loaded = viewModel.state.value as StatsUiState.Loaded
            assertEquals(1500.0, loaded.records.totalDistanceMeters, 0.0)
            assertEquals(2, loaded.records.totalTrips)
        }

    @Test
    fun `totals drop the live overlay when recording stops`() =
        runBlocking {
            seedCompletedTrip(1000.0)
            val recordingTripId = seedRecordingTrip()
            RecordingState.snapshot.value =
                RecordingSnapshot(
                    status = RecordingStatus.RECORDING,
                    tripId = recordingTripId,
                    startedAtTs = 0L,
                    distanceMeters = 500.0,
                    movingTimeMillis = 5_000L,
                )
            awaitCondition { (viewModel.state.value as? StatsUiState.Loaded)?.records?.totalTrips == 2 }

            RecordingState.snapshot.value = RecordingSnapshot()

            awaitCondition { (viewModel.state.value as? StatsUiState.Loaded)?.records?.totalTrips == 1 }

            val loaded = viewModel.state.value as StatsUiState.Loaded
            assertEquals(1000.0, loaded.records.totalDistanceMeters, 0.0)
            assertEquals(1, loaded.records.totalTrips)
        }

    @Test
    fun `speed records include the live recording`() =
        runBlocking {
            // Completed trip: 1000 m / 500 s = 2 m/s average.
            db.tripDao().insertTrip(
                TripEntity(
                    startTs = 0L,
                    endTs = 500_000L,
                    distanceMeters = 1_000.0,
                    movingTimeMillis = 500_000L,
                    state = TripState.COMPLETED,
                ),
            )
            val recordingTripId = seedRecordingTrip()
            // Live: 2000 m / 200 s = 10 m/s average — faster than the completed trip, and above the
            // 200 m fastest-trip floor. Top speed (15.0) also beats the stored one (0.0, no points).
            RecordingState.snapshot.value =
                RecordingSnapshot(
                    status = RecordingStatus.RECORDING,
                    tripId = recordingTripId,
                    startedAtTs = 0L,
                    distanceMeters = 2_000.0,
                    movingTimeMillis = 200_000L,
                    topSpeedMps = 15.0,
                )

            awaitCondition { (viewModel.state.value as? StatsUiState.Loaded)?.speedRecords?.fastestTrip?.id == recordingTripId }

            val loaded = viewModel.state.value as StatsUiState.Loaded
            assertEquals(recordingTripId, loaded.speedRecords.fastestTrip?.id)
            assertEquals(10.0, loaded.speedRecords.fastestTripAvgSpeedMps, 0.0001)
            // globalAvg = (1000 + 2000) / (500 + 200) s = 3000 / 700 ≈ 4.2857 m/s.
            assertEquals(3_000.0 / 700.0, loaded.speedRecords.globalAvgMovingSpeedMps, 0.0001)
            // topSpeed: max(stored 0.0, live 15.0) -> live wins, dated today.
            assertEquals(15.0, loaded.speedRecords.topSpeedMps, 0.0001)
            assertEquals(java.time.LocalDate.now(), loaded.speedRecords.topSpeedDate)
        }

    @Test
    fun `granularity reselect keeps the live overlay`() =
        runBlocking {
            seedCompletedTrip(1000.0)
            val recordingTripId = seedRecordingTrip()
            RecordingState.snapshot.value =
                RecordingSnapshot(
                    status = RecordingStatus.RECORDING,
                    tripId = recordingTripId,
                    startedAtTs = 0L,
                    distanceMeters = 500.0,
                    movingTimeMillis = 5_000L,
                )
            awaitCondition { (viewModel.state.value as? StatsUiState.Loaded)?.records?.totalTrips == 2 }

            viewModel.selectGranularity(Granularity.MONTH)
            awaitCondition { (viewModel.state.value as? StatsUiState.Loaded)?.granularity == Granularity.MONTH }

            val loaded = viewModel.state.value as StatsUiState.Loaded
            assertEquals(Granularity.MONTH, loaded.granularity)
            assertEquals(1500.0, loaded.records.totalDistanceMeters, 0.0)
            assertEquals(2, loaded.records.totalTrips)
        }

    private suspend fun awaitCondition(
        timeoutMs: Long = 5_000,
        check: suspend () -> Boolean,
    ) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (check()) return
            delay(10)
        }
        assertTrue("condition never became true within ${timeoutMs}ms", check())
    }
}
