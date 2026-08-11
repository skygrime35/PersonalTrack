package com.personaltrack.data

import android.content.Context
import com.personaltrack.data.db.PersonalTrackDatabase
import com.personaltrack.data.settings.SettingsRepository
import com.personaltrack.recording.RecordingController
import com.personaltrack.recording.RecordingControllerImpl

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

    /** Singleton recording engine: built eagerly so its orphan-trip recovery (crash/reboot) runs right at app init. */
    val recordingController: RecordingController = RecordingControllerImpl(context, tripDao)
}
