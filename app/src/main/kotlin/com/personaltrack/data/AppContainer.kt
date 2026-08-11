package com.personaltrack.data

import android.content.Context
import com.personaltrack.data.db.PersonalTrackDatabase
import com.personaltrack.data.settings.SettingsRepository

/**
 * Manual dependency container. Single source for the database, repositories
 * and settings. Engines (recording, map, stats) receive their dependencies
 * from here — never construct their own database instance.
 */
class AppContainer(context: Context) {
    val database: PersonalTrackDatabase = PersonalTrackDatabase.build(context)
    val settings: SettingsRepository = SettingsRepository(context)
    val tripDao get() = database.tripDao()
    val waypointDao get() = database.waypointDao()
    val offlineAreaDao get() = database.offlineAreaDao()
}
