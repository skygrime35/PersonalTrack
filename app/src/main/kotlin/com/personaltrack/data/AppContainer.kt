package com.personaltrack.data

import android.content.Context
import com.personaltrack.data.db.PersonalTrackDatabase
import com.personaltrack.data.settings.SettingsRepository
import com.personaltrack.data.trips.MetricsHealer
import com.personaltrack.map.OfflineAreaManager
import com.personaltrack.map.OfflineContentManager
import com.personaltrack.map.dem.DemDownloader
import com.personaltrack.map.dem.DemTileStore
import com.personaltrack.map.dem.DemTileStoreApi
import com.personaltrack.map.dem.OkHttpDemTileFetcher
import com.personaltrack.recording.RecordingController
import com.personaltrack.recording.RecordingControllerImpl
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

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

    /** One-shot healing pass over every COMPLETED trip's stored distance (see [MetricsHealer]):
     *  corrects trips whose distanceMeters was inflated by a corrupted point before
     *  [com.personaltrack.core.Geo]'s plausibility gate existed. Launched eagerly at container
     *  construction, same fire-and-forget-with-an-exposed-job pattern as
     *  [RecordingControllerImpl.orphanRecoveryJob] — exposed so a test can [Job.join] it instead of
     *  racing an arbitrary IO-dispatcher delay. Asynchronous and idempotent by design: never blocks
     *  app boot, and [MetricsHealer]'s own version gate makes a second launch (e.g. a second
     *  [AppContainer] built in a test) a no-op once healed. */
    internal val metricsHealJob: Job =
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch { MetricsHealer.healIfNeeded(tripDao, settings) }

    /** Standalone DEM (relief) tile store — see `map/dem/DemTileStore.kt` for why it isn't Room. */
    val demTileStore: DemTileStoreApi by lazy { DemTileStore(context) }

    /** Native MapLibre base-map region downloads. Lazy: touches `OfflineManager.getInstance`, which needs MapLibre
     * bootstrapped first — done in `PersonalTrackApp.onCreate` before this container is constructed, so laziness
     * here is just deferred construction cost, not an ordering requirement. */
    val offlineAreaManager: OfflineAreaManager by lazy { OfflineAreaManager(context, offlineAreaDao) }

    /** App-scoped coordinator for both offline-area contents (base map + DEM terrain); see its own KDoc for why app-scoped. */
    val offlineContentManager: OfflineContentManager by lazy {
        OfflineContentManager(
            offlineAreaManager,
            offlineAreaDao,
            demTileStore,
            DemDownloader(demTileStore, OkHttpDemTileFetcher(downloadHttpClient)),
        )
    }

    /** One client for every offline tile download — shared connection pool over per-call clients. */
    private val downloadHttpClient: OkHttpClient by lazy { OkHttpClient() }
}
