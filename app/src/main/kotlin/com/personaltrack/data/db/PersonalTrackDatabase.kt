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
        WaypointMediaEntity::class,
        OfflineAreaEntity::class,
    ],
    version = 7,
    exportSchema = true,
)
abstract class PersonalTrackDatabase : RoomDatabase() {
    abstract fun tripDao(): TripDao

    abstract fun waypointDao(): WaypointDao

    abstract fun offlineAreaDao(): OfflineAreaDao

    companion object {
        const val NAME = "personaltrack.db"

        fun build(context: Context): PersonalTrackDatabase =
            Room.databaseBuilder(context.applicationContext, PersonalTrackDatabase::class.java, NAME)
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7)
                .build()
    }
}
