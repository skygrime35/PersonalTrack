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
                assertEquals(2, db.tripDao().getPoints(tripId).size)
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

    @Test
    fun `updateWithMedia renames the waypoint, adds a media, edits a title and removes a media`() =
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
                val existing = dao.getMediaForWaypoint(waypointId)
                val kept = existing[0]
                val removed = existing[1]

                dao.updateWithMedia(
                    waypoint = WaypointEntity(id = waypointId, tripId = null, ts = 1_000L, lat = 45.0, lon = 5.0, name = "Peak", note = ""),
                    newMedia =
                        listOf(
                            WaypointMediaEntity(
                                waypointId = waypointId,
                                type = WaypointMediaType.PHOTO,
                                path = "photos/c.jpg",
                                sortOrder = 2,
                            ),
                        ),
                    updatedMedia = listOf(kept.copy(title = "Renamed title")),
                    removedMedia = listOf(removed),
                )

                assertEquals("Peak", dao.get(waypointId)?.name)
                val media = dao.getMediaForWaypoint(waypointId)
                assertEquals(2, media.size)
                assertEquals("photos/a.jpg", media[0].path)
                assertEquals("Renamed title", media[0].title)
                assertEquals("photos/c.jpg", media[1].path)
                assertEquals(0, media[0].sortOrder)
                assertEquals(2, media[1].sortOrder)
            } finally {
                db.close()
            }
        }

    @Test
    fun `insert and read back a styled waypoint round-trips colorHex, shape and emoji`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db =
                Room.inMemoryDatabaseBuilder(context, PersonalTrackDatabase::class.java)
                    .allowMainThreadQueries()
                    .build()
            try {
                val dao = db.waypointDao()
                val waypointId =
                    dao.insert(
                        WaypointEntity(
                            tripId = null,
                            ts = 1_000L,
                            lat = 45.0,
                            lon = 5.0,
                            name = "Summit",
                            note = "",
                            colorHex = "#FF00FF",
                            shape = WaypointShape.STAR,
                            emoji = "⛰️",
                        ),
                    )

                val stored = dao.get(waypointId)
                assertEquals("#FF00FF", stored?.colorHex)
                assertEquals(WaypointShape.STAR, stored?.shape)
                assertEquals("⛰️", stored?.emoji)
            } finally {
                db.close()
            }
        }

    @Test
    fun `deleteWithMedia removes the waypoint and its media rows`() =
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
                        ),
                    )

                dao.deleteWithMedia(dao.get(waypointId)!!)

                assertEquals(null, dao.get(waypointId))
                assertEquals(0, dao.getMediaForWaypoint(waypointId).size)
            } finally {
                db.close()
            }
        }
}
