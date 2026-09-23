package com.personaltrack.data.trips

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.personaltrack.core.Geo
import com.personaltrack.data.db.PersonalTrackDatabase
import com.personaltrack.data.db.TrackPointEntity
import com.personaltrack.data.db.TripEntity
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Exercises [TripMetrics.recomputeTripMetrics] against a real in-memory Room database — same
 * pattern as [TripOperationsTest], which already covers it indirectly through split/crop/merge.
 * This file focuses on the recompute itself, in particular the plausibility gate it applies via
 * [Geo.plausibleDistanceMeters] (see that function's own doc for the "biggest day: 1400 km" bug it
 * guards against).
 */
@RunWith(RobolectricTestRunner::class)
class TripMetricsTest {
    private lateinit var db: PersonalTrackDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db =
            Room.inMemoryDatabaseBuilder(context, PersonalTrackDatabase::class.java)
                .allowMainThreadQueries()
                .build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `no points zeroes distance and moving time`() =
        runTest {
            val tripId = db.tripDao().insertTrip(TripEntity(startTs = 0L))

            TripMetrics.recomputeTripMetrics(db.tripDao(), tripId)

            val trip = db.tripDao().getTrip(tripId)!!
            assertEquals(0.0, trip.distanceMeters, 0.0)
            assertEquals(0L, trip.movingTimeMillis)
        }

    @Test
    fun `measures the smoothed geometry and sets startTs and endTs from the points`() =
        runTest {
            val tripId = db.tripDao().insertTrip(TripEntity(startTs = 0L))
            db.tripDao().insertPoints(
                listOf(
                    TrackPointEntity(tripId = tripId, ts = 1_000L, lat = 45.0, lon = 5.0, segment = 0),
                    TrackPointEntity(tripId = tripId, ts = 8_000L, lat = 45.0001, lon = 5.0001, segment = 0),
                    TrackPointEntity(tripId = tripId, ts = 15_000L, lat = 45.0002, lon = 5.0002, segment = 0),
                ),
            )

            TripMetrics.recomputeTripMetrics(db.tripDao(), tripId)

            val trip = db.tripDao().getTrip(tripId)!!
            val expected =
                Geo.haversineMeters(45.0, 5.0, 45.0001, 5.0001) + Geo.haversineMeters(45.0001, 5.0001, 45.0002, 5.0002)
            // The smoothed length of three collinear points: within a percent of their raw sum (three sparse
            // fixes without Doppler leave the smoother's loose zero-speed prior a visible say).
            assertEquals(expected, trip.distanceMeters, expected * 0.01)
            assertEquals(1_000L, trip.startTs)
            assertEquals(15_000L, trip.endTs)
        }

    @Test
    fun `a teleported point injects no absurd distance`() =
        runTest {
            val tripId = db.tripDao().insertTrip(TripEntity(startTs = 0L))
            db.tripDao().insertPoints(
                listOf(
                    TrackPointEntity(tripId = tripId, ts = 0L, lat = 45.0, lon = 5.0, segment = 0),
                    // ~1000 km away in 10 s: implied speed is absurdly above the plausibility cap —
                    // e.g. a corrupted GPX import point. The smoothed geometry around it is distorted,
                    // but no pair of it may count the jump.
                    TrackPointEntity(tripId = tripId, ts = 10_000L, lat = 45.0, lon = 16.0, segment = 0),
                    TrackPointEntity(tripId = tripId, ts = 20_000L, lat = 45.0001, lon = 16.0001, segment = 0),
                ),
            )

            TripMetrics.recomputeTripMetrics(db.tripDao(), tripId)

            val trip = db.tripDao().getTrip(tripId)!!
            assertTrue(trip.distanceMeters < 2 * Geo.TELEPORT_DISTANCE_METERS_WITHOUT_DT)
        }

    @Test
    fun `distance across a segment boundary over 60 s is never counted, plausible or not`() =
        runTest {
            val tripId = db.tripDao().insertTrip(TripEntity(startTs = 0L))
            db.tripDao().insertPoints(
                listOf(
                    TrackPointEntity(tripId = tripId, ts = 0L, lat = 45.0, lon = 5.0, segment = 0),
                    TrackPointEntity(tripId = tripId, ts = 7_000L, lat = 45.0001, lon = 5.0001, segment = 0),
                    // New segment: this jump itself must never be counted as travelled distance,
                    // regardless of the plausibility gate.
                    TrackPointEntity(tripId = tripId, ts = 400_000L, lat = 46.0, lon = 6.0, segment = 1),
                    TrackPointEntity(tripId = tripId, ts = 407_000L, lat = 46.0001, lon = 6.0001, segment = 1),
                ),
            )

            TripMetrics.recomputeTripMetrics(db.tripDao(), tripId)

            val trip = db.tripDao().getTrip(tripId)!!
            val expected =
                Geo.haversineMeters(45.0, 5.0, 45.0001, 5.0001) + Geo.haversineMeters(46.0, 6.0, 46.0001, 6.0001)
            assertEquals(expected, trip.distanceMeters, 0.001)
        }
}
