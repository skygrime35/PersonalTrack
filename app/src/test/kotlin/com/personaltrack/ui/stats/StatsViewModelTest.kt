package com.personaltrack.ui.stats

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.personaltrack.data.db.PersonalTrackDatabase
import com.personaltrack.data.db.TrackPointEntity
import com.personaltrack.data.db.TripEntity
import com.personaltrack.data.db.TripState
import com.personaltrack.recording.RecordingSnapshot
import com.personaltrack.recording.RecordingState
import com.personaltrack.recording.RecordingStatus
import com.personaltrack.stats.Granularity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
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
import java.time.LocalDate
import java.time.ZoneId

/**
 * Exercises [StatsViewModel]'s unified live recompute: completed trips (cached points, rebuilt only
 * when the completed list changes) plus the trip currently RECORDING — both its trip-only fields
 * (mirrored from [RecordingState.snapshot]) and its actual stored points (via
 * [com.personaltrack.data.db.TripDao.observePoints], inserted directly through the DAO here since no
 * recording service exists in this test) — feeding every section, including the points-based ones
 * ([com.personaltrack.stats.StatsEngine.hourlyProfile]/[com.personaltrack.stats.ExplorationEngine]/
 * [com.personaltrack.stats.SpeedEngine]'s points-needing fields). Same Robolectric + in-memory Room
 * pattern as [com.personaltrack.ui.history.HistoryViewModelTest]. `liveSampleMillis = 0` disables the
 * real-time throttling cooldown (see [StatsViewModel]'s class doc) so every test tick lands
 * immediately instead of waiting out a real 2 s cooldown. [RecordingState.snapshot] is a
 * process-wide singleton (see its own doc) — reset before/after each test so no snapshot leaks
 * across tests.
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
        viewModel = StatsViewModel(db.tripDao(), RecordingState.snapshot, liveSampleMillis = 0L)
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

    private suspend fun seedRecordingTrip(startTs: Long = 0L): Long =
        db.tripDao().insertTrip(TripEntity(startTs = startTs, state = TripState.RECORDING))

    private suspend fun seedCompletedTripAtHour(
        hour: Int,
        distanceMeters: Double,
    ): Long {
        val start = tsAt(hour)
        return db.tripDao().insertTrip(
            TripEntity(
                startTs = start,
                endTs = start + 10_000L,
                distanceMeters = distanceMeters,
                movingTimeMillis = 10_000L,
                state = TripState.COMPLETED,
            ),
        )
    }

    private suspend fun seedPoint(
        tripId: Long,
        ts: Long,
        lat: Double,
        lon: Double,
        segment: Int = 0,
        speedMps: Float? = null,
    ) {
        db.tripDao().insertPoint(TrackPointEntity(tripId = tripId, ts = ts, lat = lat, lon = lon, segment = segment, speedMps = speedMps))
    }

    /** A timestamp at [hour]:[minute]:[second] on [dayOffset] days from today (0 = today, -1 =
     *  yesterday), in the JVM's default zone — matching
     *  [com.personaltrack.stats.StatsEngine.hourlyProfile]/[com.personaltrack.stats.SpeedEngine.speedRecords]'s
     *  own default `zone = ZoneId.systemDefault()`, so hour/date assertions don't depend on which
     *  timezone the test happens to run in. */
    private fun tsAt(
        hour: Int,
        minute: Int = 0,
        second: Int = 0,
        dayOffset: Long = 0,
    ): Long {
        val zone = ZoneId.systemDefault()
        return LocalDate.now(zone).plusDays(dayOffset).atTime(hour, minute, second).atZone(zone).toInstant().toEpochMilli()
    }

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
    fun `biggestDayByDistance splits a live recording resumed across a day boundary`() =
        runBlocking {
            // Recording started yesterday evening and is still going today - mirrors the real bug
            // report (a multi-day trip whose whole distance used to land on the day it started).
            val recordingTripId = seedRecordingTrip(startTs = tsAt(hour = 20, dayOffset = -1))
            RecordingState.snapshot.value =
                RecordingSnapshot(
                    status = RecordingStatus.RECORDING,
                    tripId = recordingTripId,
                    startedAtTs = tsAt(hour = 20, dayOffset = -1),
                    distanceMeters = 2_000.0,
                    movingTimeMillis = 5_000L,
                )
            awaitCondition { viewModel.state.value is StatsUiState.Loaded }

            // Yesterday 20:00 and today 08:00, ~2 km apart, same segment: the pair's distance is
            // attributed to TODAY (the second point's day) - not yesterday, the trip's startTs day.
            seedPoint(recordingTripId, ts = tsAt(hour = 20, dayOffset = -1), lat = 45.0, lon = 5.0)
            seedPoint(recordingTripId, ts = tsAt(hour = 8, dayOffset = 0), lat = 45.018, lon = 5.0)

            awaitCondition {
                (viewModel.state.value as? StatsUiState.Loaded)?.records?.biggestDayByDistance?.date == LocalDate.now()
            }

            val loaded = viewModel.state.value as StatsUiState.Loaded
            assertEquals(LocalDate.now(), loaded.records.biggestDayByDistance?.date)
            assertTrue(
                "today's biggest-day distance must be the live pair's, not zero",
                loaded.records.biggestDayByDistance!!.distanceMeters > 0.0,
            )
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

    @Test
    fun `hourly profile includes the live recording's points`() =
        runBlocking {
            seedCompletedTripAtHour(hour = 8, distanceMeters = 1_000.0)
            val recordingTripId = seedRecordingTrip()
            RecordingState.snapshot.value =
                RecordingSnapshot(
                    status = RecordingStatus.RECORDING,
                    tripId = recordingTripId,
                    startedAtTs = tsAt(14),
                    distanceMeters = 50.0,
                    movingTimeMillis = 5_000L,
                )
            awaitCondition { (viewModel.state.value as? StatsUiState.Loaded)?.records?.totalTrips == 2 }

            // Two same-segment fixes 5 s apart, ~44 m apart (~9 m/s, plausible) at hour 14 — a lone
            // point would contribute nothing (hourlyProfile needs a same-segment pair to derive a
            // distance), so this is the minimal live signal that should move the bucket.
            seedPoint(recordingTripId, ts = tsAt(14, second = 0), lat = 45.0, lon = 5.0)
            seedPoint(recordingTripId, ts = tsAt(14, second = 5), lat = 45.0004, lon = 5.0)

            awaitCondition { ((viewModel.state.value as? StatsUiState.Loaded)?.hourlyProfile?.get(14) ?: 0.0) > 0.0 }

            val loaded = viewModel.state.value as StatsUiState.Loaded
            assertTrue("hour 8 (completed trip, no points) keeps its start-hour fallback", loaded.hourlyProfile[8] > 0.0)
            assertTrue("hour 14 (live recording's own points) is non-zero while RECORDING", loaded.hourlyProfile[14] > 0.0)
        }

    @Test
    fun `exploration counts live points`() =
        runBlocking {
            val recordingTripId = seedRecordingTrip()
            RecordingState.snapshot.value =
                RecordingSnapshot(status = RecordingStatus.RECORDING, tripId = recordingTripId, startedAtTs = 0L)
            awaitCondition { viewModel.state.value is StatsUiState.Loaded }
            assertEquals(0, (viewModel.state.value as StatsUiState.Loaded).exploration.uniqueCellCount)

            seedPoint(recordingTripId, ts = 1_000L, lat = 45.0, lon = 5.0)
            awaitCondition { ((viewModel.state.value as? StatsUiState.Loaded)?.exploration?.uniqueCellCount ?: 0) >= 1 }

            // ~1.4 km away: several ~500 m grid cells over, so it lands in a distinct cell.
            seedPoint(recordingTripId, ts = 2_000L, lat = 45.01, lon = 5.01)
            awaitCondition { ((viewModel.state.value as? StatsUiState.Loaded)?.exploration?.uniqueCellCount ?: 0) >= 2 }

            val loaded = viewModel.state.value as StatsUiState.Loaded
            assertEquals(2, loaded.exploration.uniqueCellCount)
        }

    @Test
    fun `top speed reflects live points`() =
        runBlocking {
            val recordingTripId = seedRecordingTrip(startTs = tsAt(12))
            RecordingState.snapshot.value =
                RecordingSnapshot(
                    status = RecordingStatus.RECORDING,
                    tripId = recordingTripId,
                    startedAtTs = tsAt(12),
                    distanceMeters = 50.0,
                    movingTimeMillis = 5_000L,
                    // Deliberately lower than the live point's own speed below, so the assertion can
                    // only pass if the points-based recompute itself picked up the live point — not
                    // via the liveBoostedSpeedRecords snapshot fallback.
                    topSpeedMps = 5.0,
                )
            awaitCondition { viewModel.state.value is StatsUiState.Loaded }

            seedPoint(recordingTripId, ts = tsAt(12), lat = 45.0, lon = 5.0, speedMps = 15.0f)

            awaitCondition { ((viewModel.state.value as? StatsUiState.Loaded)?.speedRecords?.topSpeedMps ?: 0.0) >= 15.0 }

            val loaded = viewModel.state.value as StatsUiState.Loaded
            assertEquals(15.0, loaded.speedRecords.topSpeedMps, 0.0001)
            assertEquals(LocalDate.now(), loaded.speedRecords.topSpeedDate)
        }

    @Test
    fun `sessionSummary stays null when the ViewModel was built with no tripId`() =
        runBlocking {
            awaitCondition { viewModel.state.value is StatsUiState.Loaded }
            assertEquals(null, viewModel.sessionSummary.value)
        }

    @Test
    fun `sessionSummary reflects a completed trip's own stored fields`() =
        runBlocking {
            val tripId =
                db.tripDao().insertTrip(
                    TripEntity(
                        name = "Morning ride",
                        startTs = 0L,
                        endTs = 10_000L,
                        distanceMeters = 1_200.0,
                        movingTimeMillis = 8_000L,
                        state = TripState.COMPLETED,
                    ),
                )
            seedPoint(tripId, ts = 0L, lat = 45.0, lon = 5.0)
            seedPoint(tripId, ts = 5_000L, lat = 45.01, lon = 5.0)

            val sessionViewModel = StatsViewModel(db.tripDao(), RecordingState.snapshot, tripId = tripId, liveSampleMillis = 0L)
            awaitCondition { sessionViewModel.sessionSummary.value != null }

            val summary = sessionViewModel.sessionSummary.value!!
            assertEquals("Morning ride", summary.tripName)
            assertEquals(false, summary.live)
            assertEquals(1_200.0, summary.summary.distanceMeters, 0.0)
            assertEquals(10_000L, summary.summary.elapsedMillis)
            assertEquals(8_000L, summary.summary.movingMillis)
            assertEquals(2, summary.summary.pointCount)
        }

    @Test
    fun `sessionSummary is null for a tripId that doesn't exist`() =
        runBlocking {
            val sessionViewModel = StatsViewModel(db.tripDao(), RecordingState.snapshot, tripId = 999L, liveSampleMillis = 0L)
            awaitCondition { sessionViewModel.state.value is StatsUiState.Loaded }
            delay(50)
            assertEquals(null, sessionViewModel.sessionSummary.value)
        }

    @Test
    fun `sessionSummary is live for the trip currently RECORDING`() =
        runBlocking {
            val recordingTripId = seedRecordingTrip()
            RecordingState.snapshot.value =
                RecordingSnapshot(
                    status = RecordingStatus.RECORDING,
                    tripId = recordingTripId,
                    startedAtTs = 0L,
                    distanceMeters = 500.0,
                    elapsedMillis = 6_000L,
                    movingTimeMillis = 5_000L,
                )

            val sessionViewModel =
                StatsViewModel(db.tripDao(), RecordingState.snapshot, tripId = recordingTripId, liveSampleMillis = 0L)
            val observer = observe(sessionViewModel)
            try {
                awaitCondition { sessionViewModel.sessionSummary.value?.live == true }

                val summary = sessionViewModel.sessionSummary.value!!
                assertEquals(true, summary.live)
                assertEquals(500.0, summary.summary.distanceMeters, 0.0)
                assertEquals(6_000L, summary.summary.elapsedMillis)
                assertEquals(5_000L, summary.summary.movingMillis)
            } finally {
                observer.cancel()
            }
        }

    @Test
    fun `sessionSummary switches from live to stored once recording stops`() =
        runBlocking {
            val recordingTripId = seedRecordingTrip()
            RecordingState.snapshot.value =
                RecordingSnapshot(
                    status = RecordingStatus.RECORDING,
                    tripId = recordingTripId,
                    startedAtTs = 0L,
                    distanceMeters = 500.0,
                    elapsedMillis = 6_000L,
                    movingTimeMillis = 5_000L,
                )
            val sessionViewModel =
                StatsViewModel(db.tripDao(), RecordingState.snapshot, tripId = recordingTripId, liveSampleMillis = 0L)
            val observer = observe(sessionViewModel)
            awaitCondition { sessionViewModel.sessionSummary.value?.live == true }

            // Stop finalizes the trip in the DB (COMPLETED, final distance) and clears the snapshot —
            // mirroring what RecordingController.stop() does in production.
            db.tripDao().updateTrip(
                db.tripDao().getTrip(recordingTripId)!!.copy(
                    endTs = 9_000L,
                    distanceMeters = 900.0,
                    movingTimeMillis = 8_000L,
                    state = TripState.COMPLETED,
                ),
            )
            RecordingState.snapshot.value = RecordingSnapshot()

            awaitCondition { sessionViewModel.sessionSummary.value?.live == false }
            observer.cancel()

            val summary = sessionViewModel.sessionSummary.value!!
            assertEquals(false, summary.live)
            assertEquals(900.0, summary.summary.distanceMeters, 0.0)
        }

    /** The live session card only pulls the shared live trip while observed — StatsScreen always
     *  observes it; a bare `.value` read does not count. */
    private fun observe(viewModel: StatsViewModel): Job =
        CoroutineScope(Dispatchers.Unconfined).launch { viewModel.sessionSummary.collect {} }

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
