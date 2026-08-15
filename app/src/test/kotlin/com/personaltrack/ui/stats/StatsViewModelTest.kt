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
