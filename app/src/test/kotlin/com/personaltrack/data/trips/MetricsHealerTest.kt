package com.personaltrack.data.trips

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.personaltrack.core.Geo
import com.personaltrack.data.db.PersonalTrackDatabase
import com.personaltrack.data.db.TrackPointEntity
import com.personaltrack.data.db.TripEntity
import com.personaltrack.data.db.TripState
import com.personaltrack.data.settings.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/**
 * Exercises [MetricsHealer.healIfNeeded] against a real in-memory Room database (same pattern as
 * [TripOperationsTest]) and an isolated [SettingsRepository] DataStore (same pattern as
 * [com.personaltrack.data.settings.SettingsRepositoryTest]) — the two dependencies it coordinates.
 */
@RunWith(RobolectricTestRunner::class)
class MetricsHealerTest {
    private val testDispatcher = StandardTestDispatcher()
    private val dataStoreScope = CoroutineScope(testDispatcher + SupervisorJob())

    @get:Rule
    val tmpFolder = TemporaryFolder()

    private lateinit var db: PersonalTrackDatabase
    private lateinit var settings: SettingsRepository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db =
            Room.inMemoryDatabaseBuilder(context, PersonalTrackDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        val store =
            PreferenceDataStoreFactory.create(scope = dataStoreScope) {
                File(tmpFolder.root, "settings.preferences_pb")
            }
        settings = SettingsRepository(context, store)
    }

    @After
    fun tearDown() {
        db.close()
        dataStoreScope.cancel()
    }

    private suspend fun seedCorruptedCompletedTrip(): Long {
        // distanceMeters below is a stand-in for a value computed before the plausibility gate
        // existed — deliberately not the sum the (guarded) points below would actually produce.
        val tripId =
            db.tripDao().insertTrip(
                TripEntity(startTs = 0L, endTs = 20_000L, distanceMeters = 999_999.0, state = TripState.COMPLETED),
            )
        db.tripDao().insertPoints(
            listOf(
                TrackPointEntity(tripId = tripId, ts = 0L, lat = 45.0, lon = 5.0, segment = 0),
                // ~1000 km away in 10 s — the corrupted pair the recompute must exclude.
                TrackPointEntity(tripId = tripId, ts = 10_000L, lat = 45.0, lon = 16.0, segment = 0),
                TrackPointEntity(tripId = tripId, ts = 20_000L, lat = 45.0001, lon = 16.0001, segment = 0),
            ),
        )
        return tripId
    }

    @Test
    fun `healIfNeeded recomputes a COMPLETED trip's distance and records the heal version`() =
        runTest(testDispatcher) {
            val tripId = seedCorruptedCompletedTrip()

            MetricsHealer.healIfNeeded(db.tripDao(), settings)

            val healed = db.tripDao().getTrip(tripId)!!
            // Recomputed from the points (smoothed geometry, plausibility-gated): the corrupted stored
            // value is gone and the 1000 km jump is not counted.
            assertTrue("healed ${healed.distanceMeters}", healed.distanceMeters < Geo.TELEPORT_DISTANCE_METERS_WITHOUT_DT)
            assertEquals(MetricsHealer.CURRENT_HEAL_VERSION, settings.metricsHealVersion.first())
        }

    @Test
    fun `a second pass no-ops once the heal version is already recorded`() =
        runTest(testDispatcher) {
            val tripId = seedCorruptedCompletedTrip()
            MetricsHealer.healIfNeeded(db.tripDao(), settings)
            val healed = db.tripDao().getTrip(tripId)!!

            // Re-corrupt the stored value directly, simulating drift that the (already-run) heal must
            // not touch again.
            db.tripDao().updateTrip(healed.copy(distanceMeters = 999_999.0))

            MetricsHealer.healIfNeeded(db.tripDao(), settings)

            assertEquals(999_999.0, db.tripDao().getTrip(tripId)!!.distanceMeters, 0.0)
        }

    @Test
    fun `a RECORDING trip is left untouched`() =
        runTest(testDispatcher) {
            val recordingId =
                db.tripDao().insertTrip(TripEntity(startTs = 0L, distanceMeters = 999_999.0, state = TripState.RECORDING))

            MetricsHealer.healIfNeeded(db.tripDao(), settings)

            assertEquals(999_999.0, db.tripDao().getTrip(recordingId)!!.distanceMeters, 0.0)
            assertEquals(MetricsHealer.CURRENT_HEAL_VERSION, settings.metricsHealVersion.first())
        }
}
