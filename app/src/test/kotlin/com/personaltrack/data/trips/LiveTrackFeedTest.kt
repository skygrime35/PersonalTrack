package com.personaltrack.data.trips

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.personaltrack.data.db.PersonalTrackDatabase
import com.personaltrack.data.db.TrackPointEntity
import com.personaltrack.data.db.TripEntity
import com.personaltrack.data.db.TripState
import com.personaltrack.stats.LiveTrack
import com.personaltrack.stats.TrackPresenter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.concurrent.CopyOnWriteArrayList

/**
 * [LiveTrackFeed] against a real (in-memory) Room: it follows whichever trip is RECORDING, grows
 * with every insert, honours the smoothing setting, and falls back to [LiveTrack.NONE] once the trip
 * completes. Sampling is disabled (`sampleMillis = 0`) so emissions land as Room delivers them.
 */
@RunWith(RobolectricTestRunner::class)
class LiveTrackFeedTest {
    private lateinit var db: PersonalTrackDatabase
    private val smoothed = MutableStateFlow(true)
    private val emissions = CopyOnWriteArrayList<LiveTrack>()
    private lateinit var scope: CoroutineScope

    @Before
    fun setUp() {
        db =
            Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Application>(), PersonalTrackDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        val feed = LiveTrackFeed(db.tripDao(), smoothed, TrackPresenter(), sampleMillis = 0L)
        scope = CoroutineScope(Dispatchers.Unconfined)
        scope.launch { feed.observe().collect { emissions.add(it) } }
    }

    @After
    fun tearDown() {
        scope.cancel()
        db.close()
    }

    private fun point(
        tripId: Long,
        index: Int,
    ) = TrackPointEntity(tripId = tripId, ts = index * 1_000L, lat = 45.0 + index * 0.0001, lon = 5.0, accuracyMeters = 5f)

    @Test
    fun `follows the recording trip as it grows, then drops it once completed`() =
        runBlocking {
            awaitCondition { emissions.lastOrNull() == LiveTrack.NONE }

            val tripId = db.tripDao().insertTrip(TripEntity(startTs = 0L, state = TripState.RECORDING))
            (0 until 5).forEach { db.tripDao().insertPoint(point(tripId, it)) }
            awaitCondition { emissions.lastOrNull()?.recorded?.size == 5 }
            val live = emissions.last()
            assertEquals(tripId, live.tripId)
            assertEquals(db.tripDao().getPoints(tripId).map { it.id }, live.drawn.map { it.id })

            db.tripDao().updateTrip(db.tripDao().getTrip(tripId)!!.copy(state = TripState.COMPLETED, endTs = 5_000L))
            awaitCondition { emissions.last() == LiveTrack.NONE }
        }

    @Test
    fun `with smoothing off the drawn track is the recorded one`() =
        runBlocking {
            smoothed.value = false
            val tripId = db.tripDao().insertTrip(TripEntity(startTs = 0L, state = TripState.RECORDING))
            (0 until 5).forEach { db.tripDao().insertPoint(point(tripId, it)) }

            awaitCondition { emissions.lastOrNull()?.recorded?.size == 5 }
            assertEquals(emissions.last().recorded, emissions.last().drawn)
        }

    private suspend fun awaitCondition(
        timeoutMs: Long = 10_000,
        check: () -> Boolean,
    ) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (check()) return
            delay(10)
        }
        assertTrue("condition never became true within ${timeoutMs}ms", check())
    }
}
