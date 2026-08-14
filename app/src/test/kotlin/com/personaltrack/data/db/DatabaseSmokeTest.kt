package com.personaltrack.data.db

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class DatabaseSmokeTest {
    @Test
    fun `insert trip and points then read back`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db =
                Room.inMemoryDatabaseBuilder(context, PersonalTrackDatabase::class.java)
                    .allowMainThreadQueries()
                    .build()
            try {
                val tripId = db.tripDao().insertTrip(TripEntity(startTs = 1_000L))
                db.tripDao().insertPoints(
                    listOf(
                        TrackPointEntity(tripId = tripId, ts = 1_000L, lat = 45.0, lon = 5.0),
                        TrackPointEntity(tripId = tripId, ts = 8_000L, lat = 45.001, lon = 5.001),
                    ),
                )
                assertEquals(2, db.tripDao().countPoints(tripId))
                assertEquals(tripId, db.tripDao().getActiveTrip()?.id)
            } finally {
                db.close()
            }
        }

    @Test
    fun `insertWithMedia propagates the waypoint id and preserves media order, then deleteMediaForWaypoint clears it`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db =
                Room.inMemoryDatabaseBuilder(context, PersonalTrackDatabase::class.java)
                    .allowMainThreadQueries()
                    .build()
            try {
                val dao = db.waypointDao()
                val waypointId =
                    dao.insertWithMedia(
                        WaypointEntity(tripId = null, ts = 1_000L, lat = 45.0, lon = 5.0, name = "Summit", note = ""),
                        listOf(
                            WaypointMediaEntity(waypointId = 0, type = WaypointMediaType.PHOTO, path = "photos/a.jpg", sortOrder = 0),
                            WaypointMediaEntity(waypointId = 0, type = WaypointMediaType.VIDEO, path = "videos/b.mp4", sortOrder = 1),
                        ),
                    )

                val media = dao.getMediaForWaypoint(waypointId)
                assertEquals(2, media.size)
                assertEquals(waypointId, media[0].waypointId)
                assertEquals(waypointId, media[1].waypointId)
                assertEquals("photos/a.jpg", media[0].path)
                assertEquals("videos/b.mp4", media[1].path)

                dao.deleteMediaForWaypoint(waypointId)
                assertEquals(0, dao.getMediaForWaypoint(waypointId).size)
            } finally {
                db.close()
            }
        }
}
