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
import com.personaltrack.stats.TrackPresenter
import com.personaltrack.stats.elevation.DemSampler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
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
 * The read-side presentation contract as a screen actually sees it, end to end: a
 * [com.personaltrack.stats.TrackPresenter] with a real DEM behind
 * [com.personaltrack.ui.stats.StatsViewModel.sessionSummary], and the smoothing toggle flipped under
 * an already-collected flow.
 *
 * What it pins down is the part unit tests of the engines cannot: that the per-point
 * [com.personaltrack.stats.elevation.ElevationSource]s survive the trip from the presenter to
 * [com.personaltrack.stats.TripSummaryCalculator] — without them the summary falls back to the 8 m
 * GNSS hysteresis and quietly under-reports the ascent of every corrected track — and that the
 * trip's own stored distance is never touched by any of it.
 */
@RunWith(RobolectricTestRunner::class)
class StatsSessionPresentationTest {
    private lateinit var db: PersonalTrackDatabase

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        RecordingState.snapshot.value = RecordingSnapshot()
        db =
            Room.inMemoryDatabaseBuilder(
                ApplicationProvider.getApplicationContext<Application>(),
                PersonalTrackDatabase::class.java,
            ).allowMainThreadQueries().build()
    }

    @After
    fun tearDown() {
        db.close()
        RecordingState.snapshot.value = RecordingSnapshot()
        Dispatchers.resetMain()
    }

    @Test
    fun `sessionSummary derives its ascent from the presented altitudes and their sources`() =
        runBlocking {
            // Stored altitudes rise in 4 m steps: below AscentDescent's 8 m GNSS dead-band, above the
            // 2 m one a DEM sample earns. The trip's own distance must stay put through both modes.
            val tripId =
                db.tripDao().insertTrip(
                    TripEntity(
                        startTs = 0L,
                        endTs = 20_000L,
                        distanceMeters = 222.0,
                        movingTimeMillis = 20_000L,
                        state = TripState.COMPLETED,
                    ),
                )
            (0 until 3).forEach { index ->
                db.tripDao().insertPoint(
                    TrackPointEntity(
                        tripId = tripId,
                        ts = index * 10_000L,
                        lat = 45.0 + index * 0.001,
                        lon = 5.0,
                        altitude = 100.0 + index * 4.0,
                    ),
                )
            }
            // 4 m of terrain per 0.001 degree of latitude, i.e. the same 100/104/108 profile.
            val dem = DemSampler { lat, _ -> 100.0 + (lat - 45.0) / 0.001 * 4.0 }
            val smoothedTracks = MutableStateFlow(true)

            val viewModel =
                StatsViewModel(
                    db.tripDao(),
                    RecordingState.snapshot,
                    tripId = tripId,
                    liveSampleMillis = 0L,
                    presenter = TrackPresenter(dem = dem),
                    smoothedTracks = smoothedTracks,
                )

            awaitCondition { viewModel.sessionSummary.value != null }
            val smoothed = viewModel.sessionSummary.value!!.summary
            assertEquals(8.0, smoothed.ascentMeters, 0.05)
            assertEquals(222.0, smoothed.distanceMeters, 0.0)

            // Toggle off: no DEM is consulted, the stored altitudes stand, and their GNSS noise floor
            // swallows the very same 4 m steps.
            smoothedTracks.value = false
            awaitCondition { viewModel.sessionSummary.value?.summary?.ascentMeters == 0.0 }
            assertEquals(222.0, viewModel.sessionSummary.value!!.summary.distanceMeters, 0.0)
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
