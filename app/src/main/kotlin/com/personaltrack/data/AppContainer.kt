package com.personaltrack.data

import android.content.Context
import android.util.Log
import com.personaltrack.BuildConfig
import com.personaltrack.data.db.PersonalTrackDatabase
import com.personaltrack.data.settings.SettingsRepository
import com.personaltrack.data.trips.LiveTrackFeed
import com.personaltrack.data.trips.MetricsHealer
import com.personaltrack.fieldlab.FieldLab
import com.personaltrack.map.OfflineAreaManager
import com.personaltrack.map.OfflineContentManager
import com.personaltrack.map.dem.DemDownloader
import com.personaltrack.map.dem.DemTileStore
import com.personaltrack.map.dem.DemTileStoreApi
import com.personaltrack.map.dem.OkHttpDemTileFetcher
import com.personaltrack.recording.InterruptedRecordingNotice
import com.personaltrack.recording.InterruptionCauses
import com.personaltrack.recording.ProcessExits
import com.personaltrack.recording.RecordingController
import com.personaltrack.recording.RecordingControllerImpl
import com.personaltrack.stats.LiveTrack
import com.personaltrack.stats.TrackPresenter
import com.personaltrack.stats.elevation.Geoid
import com.personaltrack.stats.elevation.GeoidFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

/** Logcat tag for the read-side presentation source; see [AppContainer.trackPresenter]. */
private const val TRACK_PRESENTER_TAG = "TrackPresenter"

/** Grace period before [AppContainer.liveTrack] stops once its last collector leaves: survives a
 *  configuration change or a quick tab switch without rebuilding the presentation. */
private const val LIVE_TRACK_STOP_TIMEOUT_MILLIS = 5_000L

/**
 * Manual dependency container. Single source for the database, repositories
 * and settings. Engines (recording, map, stats) receive their dependencies
 * from here — never construct their own database instance.
 */
class AppContainer(
    context: Context,
    /** Carries [liveTrack]'s sharing: process-long in production; a test passes a scope it cancels at its end. */
    private val liveTrackScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
    /** See [RecordingControllerImpl.ORPHAN_RECOVERY_GRACE_MILLIS]; a test passes 0 to join the recovery at once. */
    orphanRecoveryGraceMillis: Long = RecordingControllerImpl.ORPHAN_RECOVERY_GRACE_MILLIS,
) {
    private val appContext = context.applicationContext
    val database: PersonalTrackDatabase = PersonalTrackDatabase.build(context)
    val settings: SettingsRepository = SettingsRepository(context)
    val tripDao get() = database.tripDao()
    val waypointDao get() = database.waypointDao()
    val offlineAreaDao get() = database.offlineAreaDao()

    /** Singleton recording engine: built eagerly so its orphan-trip recovery (crash/reboot) is scheduled at app init,
     *  after a grace that lets a sticky-restarted service keep its trip (see [com.personaltrack.recording.ActiveTripLock]). */
    val recordingController: RecordingController =
        RecordingControllerImpl(context, tripDao, orphanRecoveryGraceMillis) { tripId, lastPointTs ->
            val cause = InterruptionCauses.from(ProcessExits.recent(appContext), lastPointTs)
            settings.setInterruptedRecording(InterruptedRecordingNotice(tripId, lastPointTs, cause))
        }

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

    /**
     * The read side's single presentation choke point (see [TrackPresenter]): every screen and the
     * GPX export run stored points through this one instance so they cannot disagree about the same
     * trip. Cheap to build: the bundled 2 MB EGM96 grid is only parsed ([GeoidFactory] caches it for
     * the process) on the first correction, which callers run off the main thread.
     *
     * A corrupt grid is a packaging failure, and the right answer is a track drawn with ellipsoid
     * altitudes plus a log line, not a History screen that cannot open.
     */
    val trackPresenter: TrackPresenter = TrackPresenter { geoidOrNull() }

    /** Parses the EGM96 grid on `Dispatchers.Default` now rather than inside the first presentation:
     *  called as the UI starts, so a cold start into a recording does not add the parse to the wait
     *  for its first trace. */
    fun warmUpTrackPresenter() {
        liveTrackScope.launch(Dispatchers.Default) { trackPresenter.warmUp() }
    }

    /** Null (and logged) when the bundled EGM96 grid cannot be read: altitudes stay ellipsoid heights. */
    private fun geoidOrNull(): Geoid? =
        runCatching { GeoidFactory.get(appContext) }
            .onFailure { Log.e(TRACK_PRESENTER_TAG, "EGM96 grid unavailable; altitudes stay raw ellipsoid heights", it) }
            .getOrNull()

    /**
     * The trip being recorded, presented once for the Record screen, the global map and the Stats
     * session card (see [LiveTrackFeed]). `WhileSubscribed`: with no screen collecting it, the Room
     * subscriptions and the presentation stop entirely. The next subscriber gets the last presented
     * track at once (the StateFlow's value) while the feed catches up from the stored points, re-smoothing
     * only what was recorded meanwhile (the feed keeps its frozen prefix). The scope only carries the flow plumbing on the main thread; the presentation
     * itself hops to `Dispatchers.Default`.
     */
    val liveTrack: StateFlow<LiveTrack> by lazy {
        LiveTrackFeed(tripDao, settings.smoothedTracksEnabled, trackPresenter)
            .observe()
            .stateIn(
                liveTrackScope,
                SharingStarted.WhileSubscribed(LIVE_TRACK_STOP_TIMEOUT_MILLIS),
                LiveTrack.NONE,
            )
    }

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

    /** Preprod field-test kit (ADR 0007): null unless `BuildConfig.FIELD_LAB`, so release and debug never build it. */
    val fieldLab: FieldLab? =
        if (BuildConfig.FIELD_LAB) {
            FieldLab(context, settings, tripDao, waypointDao, trackPresenter, CoroutineScope(SupervisorJob() + Dispatchers.Default))
        } else {
            null
        }

    /** One client for every offline tile download — shared connection pool over per-call clients. */
    private val downloadHttpClient: OkHttpClient by lazy { OkHttpClient() }
}
