# Graph Report - AGENTS  (2026-09-02)

## Corpus Check
- 252 files · ~171,536 words
- Verdict: corpus is large enough that graph structure adds value.

## Summary
- 2502 nodes · 5294 edges · 150 communities (93 shown, 54 thin omitted)
- Extraction: 94% EXTRACTED · 6% INFERRED · 0% AMBIGUOUS · INFERRED: 343 edges (avg confidence: 0.85)
- Token cost: 216,799 input · 0 output

## Community Hubs (Navigation)
- map: AltitudeTrackCalculator / DarkStyleLightener
- db: CurrentPositionLayer / MediaViewer
- stats: ExplorationEngineTest / Fixtures
- map: WaypointDateTime / WaypointStylePicker
- recording: PrecisionMode / STANDARD
- map: TileMath / DemSpecTest
- map: LiveGradientGate / LiveRenderGate
- map: OfflineAreaManager
- recording: AutoPauseDetector / AutoPauseDetectorTest
- backup: BackupManager / BackupManagerTest
- settings: SettingsRepository / MetricsHealer
- recording: GpxWriter / StationaryPurgeAnchor
- record: TripNaming / TrackMap
- map: DirectionAnimation / DirectionRenderer
- settings: RestoreError / SettingsViewModel
- map: AltitudeTrackRenderer / GradientTrackRenderer
- common: WaypointRelocate / RelocateMathTest
- scripts: check_file_size
- map: OfflineContentManagerTest
- db: Daos
- history: HistoryViewModel
- db: Migrations / MigrationTest
- settings: RestartApp / SettingsRows
- history: TrackMapState / WaypointTapEffect
- dem: DemTileStore
- stats: RecordingState / StatsViewModelTest
- recording: ResumeTripPicker / GpxRoundTripTest
- dem: DemDownloaderTest
- scripts: check_errors_registry
- settings: AppLocale
- record: WaypointCaptureTest
- stats: MeasureFormatter / compactElevation
- core: HudMetric / TripSummary
- trips: PersonalTrackDatabase / TripOperations
- offline: MapStyles / OfflineMapsScreen
- map: GlobalMapViewModel / PeriodFilter
- AGENTS: AGENTS/GLOSSARY
- personaltrack: MainActivity / TripNameDialog
- offline: DemSpec / AddCustomAreaScreen
- offline: OfflineAreaUiModels
- stats: RecordCard / StatCard
- stats: StatsUiState
- db: Entities / OfflineContentManager
- stats: StatsViewModel
- AGENTS: AGENTS/DEPLOYMENT / errors/README
- core: Geo / TrackSegments
- stats: StatsModels
- common: HeatmapModeUi / HeatmapModeUiTest
- .claude: AGENTS/COMMANDS / claude/orchestration/check_agent_refs
- record: PermissionsState / RecordPermissionFlow
- trips: TripOperationsTest / `cropEnd drops later points and recomputes metrics`
- map: GlobalMapViewModelTest / `ActiveOnly keeps only the active pipeline, historical points disappear`
- map: MapActionsMenu / GlobalMapScreen
- recording: AppContainer / MapLibreInit
- stats: ChartPrimitives / PeriodBarChart
- history: HistoryViewModelTest / `activeTrip emits the RECORDING trip and null when completed`
- map: PredefinedPacks / PredefinedPacksTest
- common: FeedbackHint / ReduceMotion
- scripts: check_no_emoji
- record: CoroutineScope / RecordViewModelTest
- gpx: GpxParser
- record: WaypointCapture
- map: LayerAnchorTest
- scripts: check_no_stubs
- dem: DemDownloader / Map3dSpec
- common: PositionHistoryTest
- scripts: deploy
- adr: adr/README / AGENTS/terrain3d-parked
- deploy: scripts/bump / scripts/deploy
- recording: RecordingControllerImpl
- recording: RecordingService
- map: AltitudeColorScaleTest
- map: TripSelectionStateTest
- scripts: check_no_todos
- dem: DemTileStoreTest
- map: AltitudeColorScale / GradientLegend
- charts: RhythmCharts
- recording: DisplayPositionGateTest
- common: FullScreenDialogWindowTest
- misc: recording/ package / Must-have: enregistrement arrière-plan fiable
- new-project: OfflineAreaManager (NonCancellable pattern) / claude/new-project/journal.md (/new-project journal)
- DOCS: DOCS/README / AGENTS/errors/tooling/2026-09-02-gradle-dist-wiped-by-clean-disk-cron
- settings: UnitSystem / MeasureFormatter
- recording: TrackingTileService
- stats: ExplorationEngine / ExplorationChart
- offline: NetworkStatus
- map: AltitudeTrackCalculatorTest
- map: SpeedTrackCalculatorTest
- common: FeedbackHintStateTest
- history: TripEditMathTest
- orchestration: check_agent_refs
- misc: README
- AGENTS: AGENTS/ARCHITECTURE
- stats: SpeedEngine
- map: SpeedColorScaleTest
- stats: TripSummaryCalculatorTest
- common: WaypointDateTimeMathTest
- recording: buildOngoingNotification / buildPermissionRevokedNotification
- misc: Anti-monolith guardrail (400 LOC / 75 LOC) / scripts/monolith_allowlist.txt
- history: Measures / MergePreviewScreen
- common: CoordinateInputTest
- map: WaypointTapTest
- trips: TripOperations / cropEnd
- map: OfflineContentManager / addTerrain
- map: AllTime / Custom
- map: SegmentThinning / TrackDownsampler
- history: TripEditMath
- map: WaypointTap
- core: GeoTest
- map: Map3dSpecTest
- map: MapStylesTest
- map: PeriodFilterTest
- personaltrack: Destination / Customize
- map: CreateOfflineRegionCallback / onCreate
- recording: applyUltraPrecision / beginRecording
- gpx: GpxParseError
- history: HistoryScreen
- scripts: _check_common
- gpx: GpxImporter / import
- gpx: GpxParserTolerantTest
- settings: AppLocaleTest
- common: CoordinateEditorTest
- history: factory / Factory
- map: HillshadeRenderer
- recording: DisplayPositionGate
- ..: gradlew / gradlew script
- misc: stats/ package / dataviz skill
- misc: Multi-agent orchestration (rule 5) / Parallelize under mandatory isolation (rule 7)
- recording: PendingWrites
- scripts: bump
- misc: AppLocale.locale(context) / MeasureFormatter (stats/, pure)
- misc: Never modify or push main directly guardrail / Never commit secrets guardrail
- misc: Absolute guardrails
- misc: Anti-dead-code guardrail
- misc: Ask freely before dispatching agents (rule 8)
- misc: Establish branch and cohabitation before change (rule 12)
- misc: Doc sync rule
- misc: Goal-directed execution (rule 4)
- misc: Do not raise Gradle memory settings guardrail
- misc: All user data stays on the device guardrail
- misc: Output mode: high-density technical (rule 10)
- misc: Name agent sessions with a short task description (rule 9)
- misc: Simplicity first (rule 2)
- misc: Stage only the files you modified guardrail
- misc: Surgical changes (rule 3)
- misc: Think before coding (rule 1)
- misc: Verified commands list

## God Nodes (most connected - your core abstractions)
1. `TrackPointEntity` - 127 edges
2. `TripEntity` - 117 edges
3. `SettingsRepository` - 60 edges
4. `AppContainer` - 53 edges
5. `TrackRenderer` - 51 edges
6. `TrackPointProcessorTest` - 47 edges
7. `GeoBounds` - 45 edges
8. `WaypointEntity` - 43 edges
9. `RecordingSnapshot` - 41 edges
10. `Row` - 41 edges

## Surprising Connections (you probably didn't know these)
- `recording/ package` --semantically_similar_to--> `Must-have: Pastille Quick Settings`  [INFERRED] [semantically similar]
  README.md → SPECS.md
- `map/ package` --semantically_similar_to--> `Must-have: cartes hors-ligne (packs + zone cadrée)`  [INFERRED] [semantically similar]
  README.md → SPECS.md
- `stats/ package` --semantically_similar_to--> `Must-have: stats (cumuls, records, rythmes, exploration)`  [INFERRED] [semantically similar]
  README.md → SPECS.md
- `Anti-monolith guardrail (400 LOC / 75 LOC)` --references--> `scripts/check_file_size.py`  [EXTRACTED]
  AGENTS.md → TODO.md
- `.claude/new-project/journal.md (/new-project journal)` --references--> `SPECS.md (original brief, historical)`  [EXTRACTED]
  .claude/new-project/journal.md → SPECS.md

## Import Cycles
- None detected.

## Hyperedges (group relationships)
- **Mechanical guardrail scripts enforced by both CI and pre-commit** — scripts_check_no_todos, scripts_check_no_stubs, scripts_check_file_size, scripts_check_errors_registry, scripts_check_no_emoji, github_workflows_ci_ci_workflow, pre_commit_config [EXTRACTED 1.00]
- **develop/main deploy flow: branch, container, page, deploy script** — agents_md_branches_deployment_table, deploy_docker_compose_deploy, container_personaltrack_web, container_personaltrack_preprod, scripts_deploy_sh, deploy_preprod_index_html, deploy_prod_index_html, claude_full_test_yml_config, claude_safe_merge_yml_config [EXTRACTED 1.00]
- **Agent orchestration doctrine: rules, config, and mechanical check** — agents_md_multi_agent_orchestration, agents_md_systematic_delegation, agents_md_parallelize_isolation, claude_orchestration_yml_config, claude_orchestration_check_agent_refs [EXTRACTED 1.00]
- **Offline-content architecture: base map + DEM + corridor prefetch ADRs** — agents_adr_0001_offline_maps, agents_adr_0002_dem_offline_store, agents_adr_0003_corridor_3d_chunks, agents_architecture_offline_maps [INFERRED 0.85]
- **Documents governing the develop→main release/deploy pipeline** — agents_deployment, agents_pre_main_merge_checklist, agents_adr_0004_develop_main_preprod_flow, agents_commands [INFERRED 0.85]
- **Host-fragility error records affecting the shared build/deploy host** — agents_errors_tooling_2026_09_02_dl_google_com_404_over_ipv6, agents_errors_tooling_2026_09_02_gradle_dist_wiped_by_clean_disk_cron, agents_deployment [INFERRED 0.75]

## Communities (150 total, 54 thin omitted)

### Community 0 - "map: AltitudeTrackCalculator / DarkStyleLightener"
Cohesion: 0.05
Nodes (34): HeatmapLayer, AltitudeSegment, AltitudeTrackCalculator, DarkStyleLightener, Style, Anchor, Below, Kind (+26 more)

### Community 1 - "db: CurrentPositionLayer / MediaViewer"
Cohesion: 0.05
Nodes (28): Feature, WaypointDao, WaypointEntity, WaypointMediaEntity, WaypointMediaType, PHOTO, VIDEO, CurrentPositionLayer (+20 more)

### Community 2 - "stats: ExplorationEngineTest / Fixtures"
Cohesion: 0.06
Nodes (8): ExplorationEngineTest, multiDayTrip(), MultiDayTripFixture, point(), trip(), ts(), SpeedEngineTest, StatsEngineTest

### Community 3 - "map: WaypointDateTime / WaypointStylePicker"
Cohesion: 0.06
Nodes (33): Canvas, WaypointShape, CIRCLE, DIAMOND, SQUARE, STAR, TRIANGLE, formatWaypointDateTime() (+25 more)

### Community 4 - "recording: PrecisionMode / STANDARD"
Cohesion: 0.08
Nodes (9): PrecisionMode, STANDARD, ULTRA, ProcessedPoint, RawFix, StoredFix, Thresholds, TrackPointProcessor (+1 more)

### Community 5 - "map: TileMath / DemSpecTest"
Cohesion: 0.07
Nodes (6): GeoBounds, TileMath, TileRange, DemSpecTest, OfflineAreaManagerTest, TileMathTest

### Community 6 - "map: LiveGradientGate / LiveRenderGate"
Cohesion: 0.09
Nodes (12): C, S, LiveGradientGate, Render, Decision, LiveRenderGate, RenderAfter, RenderNow (+4 more)

### Community 7 - "map: OfflineAreaManager"
Cohesion: 0.09
Nodes (16): DownloadProgress, ByteArray, Flow, OfflineAreaManager, OfflineRegionDeleteCallback, OfflineRegionStatusCallback, ListOfflineRegionsCallback, OfflineAreaManagerApi (+8 more)

### Community 8 - "recording: AutoPauseDetector / AutoPauseDetectorTest"
Cohesion: 0.08
Nodes (3): AutoPauseDetector, AutoPauseDetectorTest, StationaryJitterPurgeScenarioTest

### Community 9 - "backup: BackupManager / BackupManagerTest"
Cohesion: 0.10
Nodes (9): BackupManager, Failure, RestartRequired, RestoreResult, BackupManagerTest, ByteArray, Context, SettingsViewModelTest (+1 more)

### Community 10 - "settings: SettingsRepository / MetricsHealer"
Cohesion: 0.08
Nodes (7): Keys, Flow, T, SettingsRepository, MetricsHealer, SettingsRepositoryTest, Preferences

### Community 11 - "recording: GpxWriter / StationaryPurgeAnchor"
Cohesion: 0.09
Nodes (5): TrackPointEntity, GpxWriter, StationaryPurgeAnchor, TripFinalizerTest, TrackDownsamplerTest

### Community 12 - "record: TripNaming / TrackMap"
Cohesion: 0.07
Nodes (20): MapMode, IGN, MINIMAL, SATELLITE, STANDARD, TERRAIN, TripNaming, Modifier (+12 more)

### Community 13 - "map: DirectionAnimation / DirectionRenderer"
Cohesion: 0.10
Nodes (13): DirectionDisplay, ANIMATED, BOTH, CHEVRONS, OFF, DirectionAnimation, DirectionRenderer, Bitmap (+5 more)

### Community 14 - "settings: RestoreError / SettingsViewModel"
Cohesion: 0.07
Nodes (19): RestoreError, INVALID, READ, ThemeMode, DARK, LIGHT, SYSTEM, ExportFailure (+11 more)

### Community 15 - "map: AltitudeTrackRenderer / GradientTrackRenderer"
Cohesion: 0.11
Nodes (13): AltitudeTrackRenderer, Style, GradientTrackRenderer, FeatureCollection, Style, Segment, Spec, percentile() (+5 more)

### Community 16 - "common: WaypointRelocate / RelocateMathTest"
Cohesion: 0.11
Nodes (18): Activity, CoordinateEditor, CoordinateInput, findActivity(), FullScreenDialogWindow, FullScreenDialogWindowEffect(), State, WindowManager (+10 more)

### Community 17 - "scripts: check_file_size"
Cohesion: 0.10
Nodes (31): _build_parser(), check_files(), _classify_after_signature(), clean_source(), code_loc(), collect_files(), find_functions(), _find_signature_end() (+23 more)

### Community 18 - "map: OfflineContentManagerTest"
Cohesion: 0.13
Nodes (8): FakeDemTileStore, FakeOfflineAreaManager, Key, ByteArray, CoroutineScope, Flow, OfflineContentManagerTest, slowSuccessFetcher()

### Community 20 - "history: HistoryViewModel"
Cohesion: 0.12
Nodes (6): AndroidViewModel, HistoryViewModel, Flow, StateFlow, Uri, MergePreview

### Community 21 - "db: Migrations / MigrationTest"
Cohesion: 0.14
Nodes (8): Callback, MigrationTest, V1Callback, V2Callback, V3Callback, V4Callback, V5Callback, SupportSQLiteDatabase

### Community 22 - "settings: RestartApp / SettingsRows"
Cohesion: 0.14
Nodes (25): Context, restartApp(), ImageVector, Modifier, NavigationRow(), SwitchSettingRow(), AboutSection(), AppearanceSection() (+17 more)

### Community 23 - "history: TrackMapState / WaypointTapEffect"
Cohesion: 0.13
Nodes (24): ClosedFloatingPointRange, mapModeLabelRes(), MapLibreMap, State, Style, rememberTrackMapState(), TrackMapState, MapLibreMap (+16 more)

### Community 24 - "dem: DemTileStore"
Cohesion: 0.10
Nodes (6): DemTileStore, DemTileStoreApi, ByteArray, Context, SQLiteDatabase, SQLiteOpenHelper

### Community 25 - "stats: RecordingState / StatsViewModelTest"
Cohesion: 0.23
Nodes (3): RecordingSnapshot, RecordingState, StatsViewModelTest

### Community 26 - "recording: ResumeTripPicker / GpxRoundTripTest"
Cohesion: 0.13
Nodes (6): TripEntity, ResumeTripPicker(), ResumeTripRow(), GpxRoundTripTest, TripMetricsTest, RecordingControllerImplTest

### Community 27 - "dem: DemDownloaderTest"
Cohesion: 0.23
Nodes (6): DemDownloader, DemTileFetcher, DemDownloaderTest, FakeDemTileStore, Key, ByteArray

### Community 28 - "scripts: check_errors_registry"
Cohesion: 0.15
Nodes (25): check_entry(), check_filename(), check_frontmatter(), check_indexed(), check_no_emoji(), check_titles(), collect_entries(), _is_valid_iso_date() (+17 more)

### Community 29 - "settings: AppLocale"
Cohesion: 0.16
Nodes (11): Configuration, AppLanguage, DE, EN, ES, FR, SYSTEM, AppLocale (+3 more)

### Community 30 - "record: WaypointCaptureTest"
Cohesion: 0.13
Nodes (8): ContentProvider, ContentValues, Cursor, FakeGalleryProvider, ByteArray, Uri, WaypointCaptureTest, ParcelFileDescriptor

### Community 32 - "core: HudMetric / TripSummary"
Cohesion: 0.12
Nodes (18): HudMetric, ALT_MAX, ALT_MIN, ASCENT, AVG_SPEED, DESCENT, DISTANCE, DURATION (+10 more)

### Community 33 - "trips: PersonalTrackDatabase / TripOperations"
Cohesion: 0.11
Nodes (8): TripState, COMPLETED, RECORDING, Context, PersonalTrackDatabase, GpxImporterTest, MetricsHealerTest, RoomDatabase

### Community 34 - "offline: MapStyles / OfflineMapsScreen"
Cohesion: 0.11
Nodes (14): MapStyles, AddChoice, AddCustom, AddPacks, AreaList, ContentStatusLine(), EmptyOfflineAreas(), Modifier (+6 more)

### Community 35 - "map: GlobalMapViewModel / PeriodFilter"
Cohesion: 0.13
Nodes (13): ActiveTrip, GlobalMapUiState, GlobalMapViewModel, HistoricalSnapshot, Flow, StateFlow, ViewModel, ViewModelProvider (+5 more)

### Community 36 - "AGENTS: AGENTS/GLOSSARY"
Cohesion: 0.12
Nodes (22): Offline maps architecture (base map + DEM), Accuracy gates (TrackPointProcessor), AppLocale, Auto-pause detection, Backup archive (BackupManager), DEM (Digital Elevation Model, Terrarium), Heatmap mode (TRACES/CLASSIC/HALO/SPEED/ALTITUDE), Hillshade relief layer (+14 more)

### Community 37 - "personaltrack: MainActivity / TripNameDialog"
Cohesion: 0.14
Nodes (17): Bundle, ComponentActivity, AppShell(), Context, MainActivity, routeFor(), BackgroundLocationRationaleDialog(), LocationDeniedDialog() (+9 more)

### Community 38 - "offline: DemSpec / AddCustomAreaScreen"
Cohesion: 0.14
Nodes (17): DemSpec, OfflineContentSelection, BASE_MAP, BOTH, TERRAIN, AddCustomAreaScreen(), CustomAreaControls(), Modifier (+9 more)

### Community 39 - "offline: OfflineAreaUiModels"
Cohesion: 0.20
Nodes (6): ContentProgress, PackAvailability, formatBytes(), mergeOfflineAreas(), OfflineAreaUi, OfflineAreaUiModelsTest

### Community 40 - "stats: RecordCard / StatCard"
Cohesion: 0.21
Nodes (19): SpeedRecords, Records, rememberMeasureFormatter(), Modifier, RecordCard(), Modifier, StatCard(), Modifier (+11 more)

### Community 41 - "stats: StatsUiState"
Cohesion: 0.13
Nodes (12): ExplorationStats, ExplorationSection(), currentMonthNoveltyRatio(), formatHour(), formatPercent(), DoubleArray, Loaded, Loading (+4 more)

### Community 42 - "db: Entities / OfflineContentManager"
Cohesion: 0.15
Nodes (10): OfflineAreaDao, OfflineAreaEntity, OfflineAreaKind, CUSTOM, PACK, OfflineAreaState, DOWNLOADING, FAILED (+2 more)

### Community 43 - "stats: StatsViewModel"
Cohesion: 0.16
Nodes (10): Factory, Flow, StateFlow, T, ViewModel, ViewModelProvider, LiveTick, SessionSummary (+2 more)

### Community 44 - "AGENTS: AGENTS/DEPLOYMENT / errors/README"
Cohesion: 0.15
Nodes (18): Decision: two branches, two environments, preprod build type, ADR 0004 — develop/main flow with preprod build type, Build variants (release/preprod/debug), Preproduction vs Production environments, develop→main deploy flow, Host infrastructure (VPS, nginx, docker compose), Rollback and its limits, bump.sh / deploy.sh scripts (+10 more)

### Community 45 - "core: Geo / TrackSegments"
Cohesion: 0.16
Nodes (6): Geo, groupConsecutiveBySegment(), movingTimeContributionMillis(), TripMetrics, Result, TripFinalizer

### Community 46 - "stats: StatsModels"
Cohesion: 0.17
Nodes (10): DoubleArray, PointAttribution, StatsEngine, DayDistance, Granularity, DAY, MONTH, WEEK (+2 more)

### Community 47 - "common: HeatmapModeUi / HeatmapModeUiTest"
Cohesion: 0.15
Nodes (12): HeatmapMode, ALTITUDE, CLASSIC, HALO, SPEED, TRACES, heatmapModeHintRes(), heatmapModeIcon() (+4 more)

### Community 48 - ".claude: AGENTS/COMMANDS / claude/orchestration/check_agent_refs"
Cohesion: 0.24
Nodes (15): Anti-stub guardrail, Anti-TODO guardrail, Capitalise fixed errors (rule 13), No emoji anywhere guardrail, .claude/agents-md.yml config, full-test blind_spots (no instrumented tests, no device E2E), .claude/full-test.yml config, .claude/orchestration/check_agent_refs.py (+7 more)

### Community 49 - "record: PermissionsState / RecordPermissionFlow"
Cohesion: 0.16
Nodes (8): Context, PermissionsState, RecordPermissionFlow, Step, EXPLAIN_BACKGROUND, REQUEST_FINE, START, RecordPermissionFlowTest

### Community 52 - "map: MapActionsMenu / GlobalMapScreen"
Cohesion: 0.25
Nodes (16): B, Modifier, MapActionsMenu(), MapMenuItem, MapMenuItemRow(), ChooseTripsDialog(), CustomRangePickerDialog(), EmptyOverlay() (+8 more)

### Community 53 - "recording: AppContainer / MapLibreInit"
Cohesion: 0.16
Nodes (9): AppContainer, Job, Context, MapLibreInit, Application, PersonalTrackApp, StateFlow, RecordingController (+1 more)

### Community 54 - "stats: ChartPrimitives / PeriodBarChart"
Cohesion: 0.22
Nodes (11): PeriodBucket, drawBar(), drawValueBar(), EmptyChartPlaceholder(), Color, Modifier, Modifier, PeriodBarChart() (+3 more)

### Community 56 - "map: PredefinedPacks / PredefinedPacksTest"
Cohesion: 0.23
Nodes (5): MapPack, PackSanityIssue, PredefinedPacks, sanityCheckPacks(), PredefinedPacksTest

### Community 57 - "common: FeedbackHint / ReduceMotion"
Cohesion: 0.19
Nodes (14): FeedbackHintHost(), Job, Modifier, rememberFeedbackHintState(), Context, readReduceMotion(), rememberReduceMotion(), ApproximateLocationWarning() (+6 more)

### Community 58 - "scripts: check_no_emoji"
Cohesion: 0.21
Nodes (16): _build_parser(), collect_md_files(), collect_strings_xml(), Finding, _is_excluded(), main(), ArgumentParser, NamedTuple (+8 more)

### Community 60 - "gpx: GpxParser"
Cohesion: 0.33
Nodes (7): Failure, GpxParseOutcome, GpxParser, GpxPoint, GpxWaypoint, Success, XmlPullParser

### Community 61 - "record: WaypointCapture"
Cohesion: 0.26
Nodes (5): Capture, Imported, Context, Uri, WaypointCapture

### Community 63 - "scripts: check_no_stubs"
Cohesion: 0.18
Nodes (15): _build_parser(), collect_files(), main(), ArgumentParser, NamedTuple, Path, Detect unimplemented stubs in Kotlin source. Rule (AGENTS.md § project…, Scan a Kotlin file line by line for stub markers. Args: path: File to scan.… (+7 more)

### Community 64 - "dem: DemDownloader / Map3dSpec"
Cohesion: 0.17
Nodes (6): ByteArray, Flow, OkHttpDemTileFetcher, TileDownloadOutcome, HillshadeColors, Map3dSpec

### Community 65 - "common: PositionHistoryTest"
Cohesion: 0.30
Nodes (3): GeoPoint, PositionHistory, PositionHistoryTest

### Community 66 - "scripts: deploy"
Cohesion: 0.41
Nodes (14): deploy.sh script, deploy_preprod(), deploy_prod(), deploy_rollback(), die(), find_build_tool(), probe(), render_template() (+6 more)

### Community 67 - "adr: adr/README / AGENTS/terrain3d-parked"
Cohesion: 0.25
Nodes (12): Decision: OfflineManager + OpenFreeMap over PMTiles, Decision: DEM gets its own SQLite store, not OfflineManager, Decision: persistent corridor chunk queue + two refcounted stores, ADR 0001 — Offline maps: OfflineManager + OpenFreeMap, ADR 0002 — DEM offline store: standalone SQLite, ADR 0003 — Corridor 3D prefetch, 3D mode (hillshade toggle), Corridor (removed chunk prefetch concept) (+4 more)

### Community 68 - "deploy: scripts/bump / scripts/deploy"
Cohesion: 0.21
Nodes (14): Branches and deployment table (develop/main/task), CHANGELOG.md (Keep a Changelog), v0.17.4 (2026-09-01) — stale-Style crash fix, full-test manual_gate (phone install pass), safe-merge migration_rehearsal procedure, .claude/safe-merge.yml config, container personaltrack-preprod (port 6403), container personaltrack-web (port 6401) (+6 more)

### Community 69 - "recording: RecordingControllerImpl"
Cohesion: 0.22
Nodes (3): Job, StateFlow, RecordingControllerImpl

### Community 70 - "recording: RecordingService"
Cohesion: 0.25
Nodes (7): FusedLocationProviderClient, Context, Job, RecordingService, LifecycleService, NotificationManager, PowerManager

### Community 73 - "scripts: check_no_todos"
Cohesion: 0.21
Nodes (13): _build_parser(), collect_files(), Finding, main(), ArgumentParser, NamedTuple, Path, Recursive grep for forbidden markers (TODO/FIXME/XXX/HACK/OPTIMIZE/REVIEW).… (+5 more)

### Community 75 - "map: AltitudeColorScale / GradientLegend"
Cohesion: 0.30
Nodes (8): AltitudeColorScale, Bounds, Stop, AltitudeLegend(), GradientLegend(), Color, Modifier, SpeedLegend()

### Community 76 - "charts: RhythmCharts"
Cohesion: 0.39
Nodes (11): rememberAppLocale(), HourlyProfileChart(), DoubleArray, Dp, Modifier, ProfileBarChart(), WeekdayProfileChart(), DoubleArray (+3 more)

### Community 79 - "misc: recording/ package / Must-have: enregistrement arrière-plan fiable"
Cohesion: 0.17
Nodes (12): recording/ package, Must-have: enregistrement arrière-plan fiable, Must-have: sauvegarde complète, Must-have: vue globale + heatmap, Must-have: GPX import/export, Must-have: historique des trajets, Must-have: position live, Must-have: Pastille Quick Settings (+4 more)

### Community 80 - "new-project: OfflineAreaManager (NonCancellable pattern) / claude/new-project/journal.md (/new-project journal)"
Cohesion: 0.18
Nodes (11): OfflineAreaManager (NonCancellable pattern), .claude/new-project/journal.md (/new-project journal), Esri World Imagery (satellite mode), Géoplateforme WMTS (IGN mode), MapLibre Native (org.maplibre.gl:android-sdk-opengl), MapLibre OfflineManager, Offline maps feature (packs / custom areas), OpenFreeMap (vector tiles, keyless) (+3 more)

### Community 81 - "DOCS: DOCS/README / AGENTS/errors/tooling/2026-09-02-gradle-dist-wiped-by-clean-disk-cron"
Cohesion: 0.22
Nodes (10): AGENTS.md (root doc), Documentation structure (AGENTS/ vs DOCS/), Knowledge graph (AGENTS/graphify-out/), Locate via the graph before searching (rule 11), CLAUDE.md pointer file, /home/ubuntu/clean_disk.sh (host cron), DOCS/IDEAS.md (product backlog), AGENTS/errors/tooling/2026-09-02-gradle-dist-wiped-by-clean-disk-cron.md (+2 more)

### Community 82 - "settings: UnitSystem / MeasureFormatter"
Cohesion: 0.20
Nodes (6): UnitSystem, IMPERIAL, METRIC, UnitsSelector(), unitSystemHintRes(), unitSystemLabelRes()

### Community 83 - "recording: TrackingTileService"
Cohesion: 0.27
Nodes (4): Context, Job, TrackingTileService, TileService

### Community 84 - "stats: ExplorationEngine / ExplorationChart"
Cohesion: 0.31
Nodes (5): ExplorationEngine, GridCell, MonthlyExploration, ExplorationTrendChart(), Modifier

### Community 85 - "offline: NetworkStatus"
Cohesion: 0.36
Nodes (7): isOnWifiNow(), Context, State, rememberIsOnWifi(), NetworkCallback, Network, NetworkCapabilities

### Community 90 - "orchestration: check_agent_refs"
Cohesion: 0.33
Nodes (10): check_frontmatter(), collect_agent_files(), config_types(), finding(), main(), parse_frontmatter(), Minimal YAML scrape of agents.types entries: name/model/effort., Return (dict, first_body_line_index) or (None, 0) when malformed. (+2 more)

### Community 91 - "misc: README"
Cohesion: 0.18
Nodes (10): core/ package, data/ package, DataStore persistence (settings/preferences), GPX import/export and local backup/restore, Heatmap and per-trip map view, map/ package, Quick Settings tile (start/stop recording), Room persistence (trips, points, waypoints, media, offline areas) (+2 more)

### Community 92 - "AGENTS: AGENTS/ARCHITECTURE"
Cohesion: 0.27
Nodes (9): AppContainer manual DI, data/db/ package (Room schema), Recording data flow, map/ package, Process-death recovery model, recording/ package, stats/ package (pure engines), ui/<screen>/ packages (+1 more)

### Community 97 - "recording: buildOngoingNotification / buildPermissionRevokedNotification"
Cohesion: 0.24
Nodes (3): Location, Notification, PendingIntent

### Community 98 - "misc: Anti-monolith guardrail (400 LOC / 75 LOC) / scripts/monolith_allowlist.txt"
Cohesion: 0.22
Nodes (9): Anti-monolith guardrail (400 LOC / 75 LOC), scripts/monolith_allowlist.txt, TODO §5: Anti-monolith allowlist to drain, ui/common/WaypointDetailSheet.kt (558 LOC), ui/common/WaypointRelocate.kt (617 LOC), ui/history/TripDetailScreen.kt (520 LOC), ui/map/GlobalMapScreen.kt (961 LOC), ui/record/RecordScreen.kt (1067 LOC) (+1 more)

### Community 99 - "history: Measures / MergePreviewScreen"
Cohesion: 0.39
Nodes (7): FormatStyle, rememberDateFormatter(), Modifier, LegendRow(), MergeLegend(), MergePreviewScreen(), MergeSummary()

### Community 104 - "map: AllTime / Custom"
Cohesion: 0.28
Nodes (7): AllTime, Custom, PeriodFilter, ThisMonth, ThisWeek, ThisYear, LongRange

### Community 105 - "map: SegmentThinning / TrackDownsampler"
Cohesion: 0.32
Nodes (3): T, SegmentThinning, TrackDownsampler

### Community 107 - "map: WaypointTap"
Cohesion: 0.43
Nodes (4): HitBox, MapLibreMap, WaypointTap, LatLng

### Community 112 - "personaltrack: Destination / Customize"
Cohesion: 0.25
Nodes (8): Destination, Customize, History, Map, OfflineMaps, Record, Settings, Stats

### Community 113 - "map: CreateOfflineRegionCallback / onCreate"
Cohesion: 0.39
Nodes (3): CreateOfflineRegionCallback, OfflineRegionObserver, OfflineRegionError

### Community 115 - "gpx: GpxParseError"
Cohesion: 0.29
Nodes (6): GpxParseError, EMPTY, IO, NO_DATA, NOT_GPX, NOT_XML

### Community 116 - "history: HistoryScreen"
Cohesion: 0.52
Nodes (6): HistoryListScreen(), HistoryScreen(), Modifier, RecordingNowCard(), SelectionTopBar(), TripListItem()

### Community 117 - "scripts: _check_common"
Cohesion: 0.33
Nodes (6): collect_files(), is_excluded(), Path, Shared utilities for the quality checkers (``scripts/check_*.py``).…, Report whether a path sits under an excluded directory component. Args: path:…, Recursively collect eligible files under one or more root paths. Args: paths:…

### Community 118 - "gpx: GpxImporter / import"
Cohesion: 0.52
Nodes (3): GpxImporter, GpxParseResult, GpxTrip

### Community 122 - "history: factory / Factory"
Cohesion: 0.33
Nodes (4): Factory, Application, Factory, T

### Community 125 - "..: gradlew / gradlew script"
Cohesion: 0.83
Nodes (3): gradlew script, die(), warn()

### Community 126 - "misc: stats/ package / dataviz skill"
Cohesion: 0.50
Nodes (4): stats/ package, dataviz skill, Must-have: stats (cumuls, records, rythmes, exploration), Vico (charts Compose)

### Community 127 - "misc: Multi-agent orchestration (rule 5) / Parallelize under mandatory isolation (rule 7)"
Cohesion: 0.67
Nodes (3): Multi-agent orchestration (rule 5), Parallelize under mandatory isolation (rule 7), Systematic delegation of edits (rule 6)

## Ambiguous Edges - Review These
- `README.md` → `SPECS.md (original brief, historical)`  [AMBIGUOUS]
  README.md · relation: references

## Knowledge Gaps
- **159 isolated node(s):** `Record`, `History`, `Map`, `Stats`, `OfflineMaps` (+154 more)
  These have ≤1 connection - possible missing edges or undocumented components. (Counts symbols only; 609 node(s) total have ≤1 connection when file, concept and rationale nodes are included.)
- **54 thin communities (<3 nodes) omitted from report** — run `graphify query` to explore isolated nodes.

## Suggested Questions
_Questions this graph is uniquely positioned to answer:_

- **What is the exact relationship between `README.md` and `SPECS.md (original brief, historical)`?**
  _Edge tagged AMBIGUOUS (relation: references) - confidence is low._
- **Why does `AppContainer` connect `recording: AppContainer / MapLibreInit` to `db: CurrentPositionLayer / MediaViewer`, `map: OfflineAreaManager`, `settings: SettingsRepository / MetricsHealer`, `record: TripNaming / TrackMap`, `settings: RestoreError / SettingsViewModel`, `history: HistoryViewModel`, `settings: RestartApp / SettingsRows`, `history: TrackMapState / WaypointTapEffect`, `dem: DemTileStore`, `dem: DemDownloaderTest`, `core: HudMetric / TripSummary`, `trips: PersonalTrackDatabase / TripOperations`, `offline: MapStyles / OfflineMapsScreen`, `map: GlobalMapViewModel / PeriodFilter`, `personaltrack: MainActivity / TripNameDialog`, `offline: DemSpec / AddCustomAreaScreen`, `stats: RecordCard / StatCard`, `stats: StatsViewModel`, `map: MapActionsMenu / GlobalMapScreen`, `common: FeedbackHint / ReduceMotion`, `record: CoroutineScope / RecordViewModelTest`, `dem: DemDownloader / Map3dSpec`, `recording: RecordingControllerImpl`, `history: Measures / MergePreviewScreen`, `map: OfflineContentManager / addTerrain`, `history: HistoryScreen`, `history: factory / Factory`?**
  _High betweenness centrality (0.167) - this node is a cross-community bridge._
- **Why does `TrackPointEntity` connect `recording: GpxWriter / StationaryPurgeAnchor` to `map: AltitudeTrackCalculator / DarkStyleLightener`, `db: CurrentPositionLayer / MediaViewer`, `stats: ExplorationEngineTest / Fixtures`, `recording: PrecisionMode / STANDARD`, `recording: AutoPauseDetector / AutoPauseDetectorTest`, `record: TripNaming / TrackMap`, `db: Daos`, `history: HistoryViewModel`, `stats: RecordingState / StatsViewModelTest`, `recording: ResumeTripPicker / GpxRoundTripTest`, `core: HudMetric / TripSummary`, `trips: PersonalTrackDatabase / TripOperations`, `map: GlobalMapViewModel / PeriodFilter`, `db: Entities / OfflineContentManager`, `stats: StatsViewModel`, `core: Geo / TrackSegments`, `stats: StatsModels`, `trips: TripOperationsTest / `cropEnd drops later points and recomputes metrics``, `map: GlobalMapViewModelTest / `ActiveOnly keeps only the active pipeline, historical points disappear``, `history: HistoryViewModelTest / `activeTrip emits the RECORDING trip and null when completed``, `common: FeedbackHint / ReduceMotion`, `record: CoroutineScope / RecordViewModelTest`, `recording: RecordingService`, `stats: ExplorationEngine / ExplorationChart`, `stats: SpeedEngine`, `stats: TripSummaryCalculatorTest`, `recording: buildOngoingNotification / buildPermissionRevokedNotification`, `map: SegmentThinning / TrackDownsampler`, `gpx: GpxImporter / import`?**
  _High betweenness centrality (0.101) - this node is a cross-community bridge._
- **Why does `TripEntity` connect `recording: ResumeTripPicker / GpxRoundTripTest` to `db: CurrentPositionLayer / MediaViewer`, `stats: ExplorationEngineTest / Fixtures`, `backup: BackupManager / BackupManagerTest`, `recording: GpxWriter / StationaryPurgeAnchor`, `record: TripNaming / TrackMap`, `db: Daos`, `history: HistoryViewModel`, `history: TrackMapState / WaypointTapEffect`, `stats: RecordingState / StatsViewModelTest`, `trips: PersonalTrackDatabase / TripOperations`, `map: GlobalMapViewModel / PeriodFilter`, `db: Entities / OfflineContentManager`, `stats: StatsViewModel`, `core: Geo / TrackSegments`, `stats: StatsModels`, `trips: TripOperationsTest / `cropEnd drops later points and recomputes metrics``, `map: GlobalMapViewModelTest / `ActiveOnly keeps only the active pipeline, historical points disappear``, `map: MapActionsMenu / GlobalMapScreen`, `history: HistoryViewModelTest / `activeTrip emits the RECORDING trip and null when completed``, `common: FeedbackHint / ReduceMotion`, `record: CoroutineScope / RecordViewModelTest`, `recording: RecordingControllerImpl`, `stats: SpeedEngine`, `history: Measures / MergePreviewScreen`, `trips: TripOperations / cropEnd`, `history: HistoryScreen`, `gpx: GpxImporter / import`?**
  _High betweenness centrality (0.067) - this node is a cross-community bridge._
- **Are the 8 inferred relationships involving `SettingsRepository` (e.g. with `.`heatmapMode round-trips ALTITUDE and falls back to TRACES for an unknown stored value`()` and `.`hudMetrics defaults to DURATION and DISTANCE, round-trips a selection in enum order, and ignores unknown CSV entries`()`) actually correct?**
  _`SettingsRepository` has 8 INFERRED edges - model-reasoned connections that need verification._
- **What connects `Record`, `History`, `Map` to the rest of the system?**
  _159 weakly-connected nodes found - possible documentation gaps or missing edges._
- **Should `map: AltitudeTrackCalculator / DarkStyleLightener` be split into smaller, more focused modules?**
  _Cohesion score 0.05362614913176711 - nodes in this community are weakly interconnected._
