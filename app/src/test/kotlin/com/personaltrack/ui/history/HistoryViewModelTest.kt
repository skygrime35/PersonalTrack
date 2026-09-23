package com.personaltrack.ui.history

import android.app.Application
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.personaltrack.data.db.PersonalTrackDatabase
import com.personaltrack.data.db.TrackPointEntity
import com.personaltrack.data.db.TripEntity
import com.personaltrack.data.db.TripState
import com.personaltrack.data.settings.SettingsRepository
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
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
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Exercises [HistoryViewModel]'s delegation to [com.personaltrack.data.trips.TripOperations] —
 * rename/delete/split/crop — plus the refusal messages it pushes through [HistoryViewModel.events].
 * [UnconfinedTestDispatcher] as the Main dispatcher lets the `withContext(Dispatchers.IO)` inside
 * each call resume its continuation (and any onDone callback) on the real IO thread that finished
 * the work, so a [CountDownLatch] on that callback is enough to synchronize — no Robolectric main
 * looper idling needed.
 */
@OptIn(DelicateCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class HistoryViewModelTest {
    private lateinit var db: PersonalTrackDatabase
    private lateinit var settings: SettingsRepository
    private lateinit var viewModel: HistoryViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        val application = ApplicationProvider.getApplicationContext<Application>()
        db =
            Room.inMemoryDatabaseBuilder(application, PersonalTrackDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        settings = SettingsRepository(application)
        viewModel = HistoryViewModel(application, db.tripDao(), db.waypointDao(), settings)
    }

    @After
    fun tearDown() {
        db.close()
        Dispatchers.resetMain()
    }

    /**
     * [startTs] defaults to 0L for every existing call site; pass a distinct value to seed trips
     * with a real chronological order (e.g. for merge-preview ordering assertions).
     */
    private suspend fun seedTrip(startTs: Long = 0L): Long {
        val tripId = db.tripDao().insertTrip(TripEntity(name = "Ride", startTs = startTs))
        db.tripDao().insertPoints(
            listOf(
                TrackPointEntity(tripId = tripId, ts = startTs, lat = 45.0, lon = 5.0),
                TrackPointEntity(tripId = tripId, ts = startTs + 10_000L, lat = 45.01, lon = 5.01),
                TrackPointEntity(tripId = tripId, ts = startTs + 20_000L, lat = 45.02, lon = 5.02),
                TrackPointEntity(tripId = tripId, ts = startTs + 30_000L, lat = 45.03, lon = 5.03),
            ),
        )
        return tripId
    }

    @Test
    fun `rename updates the trip name`() =
        runBlocking {
            val tripId = seedTrip()

            viewModel.rename(tripId, "New name")
            awaitCondition { db.tripDao().getTrip(tripId)?.name == "New name" }

            assertEquals("New name", db.tripDao().getTrip(tripId)?.name)
        }

    @Test
    fun `rename with a blank name clears it`() =
        runBlocking {
            val tripId = seedTrip()

            viewModel.rename(tripId, "   ")
            awaitCondition { db.tripDao().getTrip(tripId)?.name == null }

            assertNull(db.tripDao().getTrip(tripId)?.name)
        }

    @Test
    fun `delete removes the trip and calls back on the main thread`() {
        val latch = CountDownLatch(1)
        var deleted = false
        runBlocking {
            val tripId = seedTrip()
            viewModel.delete(tripId) {
                deleted = true
                latch.countDown()
            }
            assertTrue(latch.await(5, TimeUnit.SECONDS))
            assertTrue(deleted)
            assertNull(db.tripDao().getTrip(tripId))
        }
    }

    @Test
    fun `split creates a second trip on a valid cut point`() {
        val latch = CountDownLatch(1)
        var success = false
        runBlocking {
            val tripId = seedTrip()
            viewModel.split(tripId, atTs = 20_000L) { result ->
                success = result
                latch.countDown()
            }
            assertTrue(latch.await(5, TimeUnit.SECONDS))
            assertTrue(success)
            assertEquals(2, db.tripDao().getPoints(tripId).size)
        }
    }

    @Test
    fun `split refuses a cut point that leaves one side empty and reports it via events`() {
        val doneLatch = CountDownLatch(1)
        val eventLatch = CountDownLatch(1)
        var success = true
        var message: String? = null
        runBlocking {
            val tripId = seedTrip()
            val job =
                GlobalScope.launch {
                    message = viewModel.events.first()
                    eventLatch.countDown()
                }
            viewModel.split(tripId, atTs = 0L) { result ->
                success = result
                doneLatch.countDown()
            }
            assertTrue(doneLatch.await(5, TimeUnit.SECONDS))
            assertTrue(eventLatch.await(5, TimeUnit.SECONDS))
            job.cancel()
            assertTrue(!success)
            assertTrue(message.orEmpty().contains("Split point"))
        }
    }

    @Test
    fun `deleteTrips removes all selected`() {
        val latch = CountDownLatch(1)
        var done = false
        runBlocking {
            val tripA = seedTrip()
            val tripB = seedTrip()
            viewModel.deleteTrips(setOf(tripA, tripB)) {
                done = true
                latch.countDown()
            }
            assertTrue(latch.await(5, TimeUnit.SECONDS))
            assertTrue(done)
            assertNull(db.tripDao().getTrip(tripA))
            assertNull(db.tripDao().getTrip(tripB))
        }
    }

    @Test
    fun `mergeTrips merges and completes`() {
        val latch = CountDownLatch(1)
        var targetId: Long? = null
        runBlocking {
            val tripA = seedTrip()
            val tripB = seedTrip()
            viewModel.mergeTrips(setOf(tripA, tripB)) { result ->
                targetId = result
                latch.countDown()
            }
            assertTrue(latch.await(5, TimeUnit.SECONDS))
            requireNotNull(targetId)
            assertEquals(tripA, targetId)
            assertNull(db.tripDao().getTrip(tripB))
            assertEquals(8, db.tripDao().getPoints(targetId!!).size)
        }
    }

    @Test
    fun `mergeTrips refuses fewer than 2 trips and reports it via events`() {
        val doneLatch = CountDownLatch(1)
        val eventLatch = CountDownLatch(1)
        var result: Long? = -1
        var message: String? = null
        runBlocking {
            val tripId = seedTrip()
            val job =
                GlobalScope.launch {
                    message = viewModel.events.first()
                    eventLatch.countDown()
                }
            viewModel.mergeTrips(setOf(tripId)) {
                result = it
                doneLatch.countDown()
            }
            assertTrue(doneLatch.await(5, TimeUnit.SECONDS))
            assertTrue(eventLatch.await(5, TimeUnit.SECONDS))
            job.cancel()
            assertNull(result)
            assertTrue(message.orEmpty().contains("Merge refused"))
        }
    }

    @Test
    fun `openMergePreview exposes the selected trips chronologically with their points`() {
        runBlocking {
            val tripA = seedTrip(startTs = 0L)
            val tripB = seedTrip(startTs = 100_000L)
            // Passed in reverse chronological order on purpose — the preview must still list the
            // oldest trip first, matching TripOperations.mergeTrips' own target choice.
            viewModel.openMergePreview(setOf(tripB, tripA))
            awaitCondition { viewModel.mergePreview.value != null }

            val preview = requireNotNull(viewModel.mergePreview.value)
            assertEquals(listOf(tripA, tripB), preview.trips.map { it.id })
            assertEquals(4, preview.pointsByTrip[tripA]?.size)
            assertEquals(4, preview.pointsByTrip[tripB]?.size)
        }
    }

    @Test
    fun `openMergePreview refuses fewer than 2 trips and reports it via events`() {
        val eventLatch = CountDownLatch(1)
        var message: String? = null
        runBlocking {
            val tripId = seedTrip()
            val job =
                GlobalScope.launch {
                    message = viewModel.events.first()
                    eventLatch.countDown()
                }
            viewModel.openMergePreview(setOf(tripId))
            assertTrue(eventLatch.await(5, TimeUnit.SECONDS))
            job.cancel()
            assertNull(viewModel.mergePreview.value)
            assertTrue(message.orEmpty().contains("Merge refused"))
        }
    }

    @Test
    fun `closeMergePreview clears the preview`() {
        runBlocking {
            val tripA = seedTrip()
            val tripB = seedTrip()
            viewModel.openMergePreview(setOf(tripA, tripB))
            awaitCondition { viewModel.mergePreview.value != null }

            viewModel.closeMergePreview()

            assertNull(viewModel.mergePreview.value)
        }
    }

    @Test
    fun `merging the ids surfaced by the preview produces a single trip`() {
        val latch = CountDownLatch(1)
        var targetId: Long? = null
        runBlocking {
            val tripA = seedTrip()
            val tripB = seedTrip()
            viewModel.openMergePreview(setOf(tripA, tripB))
            awaitCondition { viewModel.mergePreview.value != null }
            val ids = viewModel.mergePreview.value!!.trips.map { it.id }.toSet()

            viewModel.mergeTrips(ids) { result ->
                targetId = result
                latch.countDown()
            }
            assertTrue(latch.await(5, TimeUnit.SECONDS))

            val resolvedTargetId = requireNotNull(targetId)
            assertTrue(resolvedTargetId in ids)
            val mergedAwaySourceId = (ids - resolvedTargetId).single()
            assertNull(db.tripDao().getTrip(mergedAwaySourceId))
            assertEquals(8, db.tripDao().getPoints(resolvedTargetId).size)
        }
    }

    @Test
    fun `cropRange refuses when fewer than 2 points would remain`() {
        val latch = CountDownLatch(1)
        var success = true
        runBlocking {
            val tripId = seedTrip()
            viewModel.cropRange(tripId, startTs = 25_000L, endTs = 30_000L) { result ->
                success = result
                latch.countDown()
            }
            assertTrue(latch.await(5, TimeUnit.SECONDS))
            assertTrue(!success)
            assertEquals(4, db.tripDao().getPoints(tripId).size)
        }
    }

    @Test
    fun `activeTrip emits the RECORDING trip and null when completed`() {
        // stateIn(WhileSubscribed) only starts collecting the DAO flow once someone subscribes —
        // keep a collector alive for the whole test so `.value` reflects the DB in real time.
        val job = GlobalScope.launch { viewModel.activeTrip.collect {} }
        runBlocking {
            assertNull(viewModel.activeTrip.value)

            val tripId = db.tripDao().insertTrip(TripEntity(name = "Live", startTs = 0L, state = TripState.RECORDING))
            awaitCondition { viewModel.activeTrip.value?.id == tripId }
            assertEquals(tripId, viewModel.activeTrip.value?.id)

            db.tripDao().updateTrip(
                db.tripDao().getTrip(tripId)!!.copy(state = TripState.COMPLETED, endTs = 10_000L),
            )
            awaitCondition { viewModel.activeTrip.value == null }
            assertNull(viewModel.activeTrip.value)
        }
        job.cancel()
    }

    /** A track that zig-zags either side of a straight line, so smoothing has something to remove. */
    private suspend fun seedZigzagTrip(): Long {
        val tripId = db.tripDao().insertTrip(TripEntity(name = "Zigzag", startTs = 0L))
        db.tripDao().insertPoints(
            (0 until 8).map { index ->
                TrackPointEntity(
                    tripId = tripId,
                    ts = index * 5_000L,
                    lat = 45.0 + index * 0.0005,
                    lon = 5.0 + if (index % 2 == 0) 0.0002 else -0.0002,
                    accuracyMeters = 10f,
                )
            },
        )
        return tripId
    }

    /**
     * The read side's contract: what a screen collects is presented, and flipping the setting
     * reaches a flow that is already being collected — no navigation, no reload. The ViewModel's
     * default [com.personaltrack.stats.TrackPresenter] carries no geoid, so only the geometry side
     * shows here; the elevation side is [com.personaltrack.stats.TrackPresenterTest]'s job.
     */
    @Test
    fun `observePoints presents the stored track and re-emits when the smoothing toggle flips`() {
        val emissions = CopyOnWriteArrayList<List<TrackPointEntity>>()
        runBlocking {
            val tripId = seedZigzagTrip()
            val raw = db.tripDao().getPoints(tripId)
            settings.setSmoothedTracksEnabled(true)

            val job = GlobalScope.launch { viewModel.observePoints(tripId).collect { emissions.add(it) } }
            try {
                awaitCondition { emissions.lastOrNull()?.let { it.size == raw.size && it != raw } == true }
                val smoothed = emissions.last()
                assertEquals(raw.map { it.id }, smoothed.map { it.id })
                assertEquals(raw.map { it.ts }, smoothed.map { it.ts })
                val rawSpread = raw.maxOf { it.lon } - raw.minOf { it.lon }
                val smoothedSpread = smoothed.maxOf { it.lon } - smoothed.minOf { it.lon }
                assertTrue("smoothing must flatten the zig-zag", smoothedSpread < rawSpread * 0.9)

                settings.setSmoothedTracksEnabled(false)
                awaitCondition { emissions.last() == raw }
                assertEquals(raw, emissions.last())
            } finally {
                job.cancel()
            }
        }
    }

    /** An export carries what was recorded: the smoothing toggle is a display preference only. */
    @Test
    fun `exportGpx writes the recorded geometry even with smoothing on`() {
        val messages = CopyOnWriteArrayList<String>()
        val file = File.createTempFile("export", ".gpx")
        runBlocking {
            val tripId = seedZigzagTrip()
            val raw = db.tripDao().getPoints(tripId)
            settings.setSmoothedTracksEnabled(true)

            val job = GlobalScope.launch { viewModel.events.collect { messages.add(it) } }
            try {
                viewModel.exportGpx(tripId, Uri.fromFile(file))
                awaitCondition { messages.isNotEmpty() }
                val gpx = file.readText()
                raw.forEach { point -> assertTrue(gpx.contains("<trkpt lat=\"${point.lat}\" lon=\"${point.lon}\"")) }
            } finally {
                job.cancel()
                file.delete()
            }
        }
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
