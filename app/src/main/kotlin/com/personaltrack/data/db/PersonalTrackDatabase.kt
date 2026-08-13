package com.personaltrack.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        TripEntity::class,
        TrackPointEntity::class,
        WaypointEntity::class,
        OfflineAreaEntity::class,
        CorridorChunkEntity::class,
    ],
    version = 3,
    exportSchema = true,
)
abstract class PersonalTrackDatabase : RoomDatabase() {
    abstract fun tripDao(): TripDao

    abstract fun waypointDao(): WaypointDao

    abstract fun offlineAreaDao(): OfflineAreaDao

    abstract fun corridorChunkDao(): CorridorChunkDao

    companion object {
        const val NAME = "personaltrack.db"

        fun build(context: Context): PersonalTrackDatabase =
            Room.databaseBuilder(context.applicationContext, PersonalTrackDatabase::class.java, NAME)
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
                .build()
    }
}
