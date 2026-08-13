package com.personaltrack.data

import android.content.Context
import com.personaltrack.data.db.PersonalTrackDatabase
import com.personaltrack.data.settings.SettingsRepository
import com.personaltrack.map.ConnectivityMonitor
import com.personaltrack.map.MapStyles
import com.personaltrack.map.OfflineAreaManager
import com.personaltrack.map.OfflineContentManager
import com.personaltrack.map.corridor.CorridorPrefetchManager
import com.personaltrack.map.dem.DemDownloader
import com.personaltrack.map.dem.DemTileStore
import com.personaltrack.map.dem.DemTileStoreApi
import com.personaltrack.map.dem.OkHttpDemTileFetcher
import com.personaltrack.map.vector.OkHttpVectorTileFetcher
import com.personaltrack.map.vector.VectorTileDownloader
import com.personaltrack.map.vector.VectorTileStore
import com.personaltrack.map.vector.VectorTileStoreApi
import com.personaltrack.recording.RecordingController
import com.personaltrack.recording.RecordingControllerImpl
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

    /** One client for every corridor/offline tile download — shared connection pool over three per-call clients. */
    private val downloadHttpClient: OkHttpClient by lazy { OkHttpClient() }

    /** Standalone vector (base-map) tile store serving the 3D WebView — mirror of [demTileStore]. */
    val vectorTileStore: VectorTileStoreApi by lazy { VectorTileStore(context) }

    val corridorChunkDao get() = database.corridorChunkDao()

    /**
     * Corridor prefetch engine. Eager like [recordingController]: AUTO mode must enqueue/drain from
     * app start (its init runs reconcile and starts listening to the recording flow) — a lazy
     * property would only exist once some screen happened to touch it.
     */
    val corridorPrefetchManager: CorridorPrefetchManager =
        CorridorPrefetchManager(
            recordingController = recordingController,
            tripDao = tripDao,
            corridorChunkDao = corridorChunkDao,
            demTileStore = demTileStore,
            vectorTileStore = vectorTileStore,
            demDownloader = DemDownloader(demTileStore, OkHttpDemTileFetcher(downloadHttpClient)),
            vectorTileDownloader =
                VectorTileDownloader(vectorTileStore, OkHttpVectorTileFetcher(downloadHttpClient), downloadHttpClient),
            connectivityMonitor = ConnectivityMonitor(context),
            settings = settings,
            // Corridor content is theme-independent: both OpenFreeMap styles share one vector source.
            vectorStyleUrl = MapStyles.LIGHT_STYLE_URL,
        )
}
