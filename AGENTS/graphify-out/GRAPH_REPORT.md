# Graph Report - AGENTS  (2026-10-12)

## Corpus Check
- 335 files · ~277,355 words
- Verdict: corpus is large enough that graph structure adds value.

## Summary
- 3043 nodes · 6565 edges · 182 communities (117 shown, 62 thin omitted)
- Extraction: 94% EXTRACTED · 6% INFERRED · 0% AMBIGUOUS · INFERRED: 420 edges (avg confidence: 0.84)
- Token cost: 0 input · 0 output

## Community Hubs (Navigation)
- Recording Contract and Controller
- Fix Pipeline
- Waypoint and Trip DAOs
- Bench Trace Evaluation
- Offline Map Downloads
- History ViewModel
- App Locale
- Stats Fixtures and Tests
- Dataset Conversion Scripts
- Settings Repository
- Waypoint Relocation
- Trip Recording Tests
- Tile Math
- Live Gradient Gate
- Robust Track Smoother
- Constant Velocity RTS Smoother
- Offline Area Manager
- Backup and Restore
- Database Migrations
- Track Map Renderer
- Restore Errors
- Trip DAO
- Trip Operations
- Auto-Pause Detector
- Settings Screen
- Waypoint Pin Bitmaps
- Track Point Processor Tests
- DEM Tile Store
- Errors Registry Checks
- Map Styles
- Stats Records Screen
- Waypoint Capture Tests
- HUD Metrics
- Offline Area DAO
- Live Track Feed and Database
- GPX Parser
- Robust Smoother Tests
- Offline UI Models
- Stats Rhythm Charts
- Waypoint Date Time
- Map Layer Anchor
- Trip Detail Map Actions
- Current Position Layer
- Global Map ViewModel Tests
- Offline Maps Screen
- Main Activity and Shell
- Permission Flow
- Exploration Engine
- Record Map Mode
- Recording Defects Tests
- Smoother Evaluation
- File Size Check Script
- Emoji Check Script
- Heatmap Mode Settings
- Track Presenter
- Global Map ViewModel
- Trace Continuity Tests
- Stubs Check Script
- Geo and Local Plane
- Geoid Elevation
- DEM Spec
- Predefined Map Packs
- Display Position Gate
- Global Map Heatmap Labels
- Bench JSON Output
- Record ViewModel Tests
- Agent Docs and ADRs
- Stats Models
- Layer Anchor Tests
- Bench Render Script
- Baseline Auto-Pause
- App Container
- Speed Color Scale
- Stats Engine
- Feedback Hint State
- Deploy Script
- Altitude Color Scale
- Merge Preview
- Trip Selection State
- Altitude Color Tests
- Pipeline Evaluation Tests
- Live Track Presenter Tests
- Legacy Smoother
- TODO Check Script
- ADRs 0001-0003
- Live Track Presenter
- Gradient Track Renderer
- Waypoint Marker Renderer
- DEM Tile Store Tests
- Track Curves Tests
- Agent Refs Check Script
- Direction Animation
- Direction Renderer
- Offline Content Selection
- Live Smoothed Totals
- Speed Track Tests
- HUD Aggregation Tests
- Dialog Window Tests
- Global Map HUD Summary
- Tracking Precision Research
- Waypoint Tap Effect
- Network Status
- Altitude Track Tests
- Direction Animation Tests
- Trip Finalizer Tests
- Geoid Tests
- Exploration Engine Tests
- Trip Edit Math Tests
- Pipeline 0.21 Evaluation
- Track Geometry Tests
- Speed Engine
- Speed Color Tests
- Trip Summary Tests
- Waypoint DST Tests
- Error Records
- GPX Writer
- Offline Content Manager
- Chart Primitives
- Period Filter
- Synthetic Tracks
- Smoothed Totals Tests
- Coordinate Input Tests
- Waypoint Pin Tests
- Waypoint Tap Tests
- Unit System
- HUD Aggregation
- Trip Edit Math
- Geo Tests
- Map 3D Spec Tests
- Baseline Processor
- Period Filter Tests
- Track Downsampler Tests
- Tracking Precision Research 2
- Function Size Check Script
- EGM96 Grid Script
- History Screen
- Period Filter Display
- Stationary Purge Tests
- Correlated Noise Simulation
- Preview Thinning Tests
- Tracking Precision Notes
- Size Ceiling Notes
- Altitude Track Calculator
- Altitude Track Renderer
- Dark Style Lightener
- Track Curves
- Track Map State
- GPX Tolerant Tests
- App Locale Tests
- Coordinate Editor Tests
- Product Ideas
- Tracking Precision Research 3
- Hillshade Renderer
- Map 3D Spec
- Segment Thinning
- Speed Track Calculator
- Track Thinning
- Download Pages
- Check Common Script
- Bench Scoring Script
- Reduce Motion
- Geoid Factory Tests
- Research Notes Sections
- Research Notes Sections 2
- Gradle Wrapper Script
- Project README
- Disk Cleanup Errors
- Terrain 3D Parked
- Offline Region Callbacks
- Pending Writes
- Restart App
- Bench Runner Tests
- Research Sections 3
- Egm96 R8 Keep Notes
- Research Sections 4
- Bump Script
- Monolith Allowlist
- Bench Run Script
- Changelog

## God Nodes (most connected - your core abstractions)
1. `TrackPointEntity` - 222 edges
2. `TripEntity` - 129 edges
3. `SettingsRepository` - 66 edges
4. `AppContainer` - 58 edges
5. `TrackRenderer` - 53 edges
6. `RecordingSnapshot` - 46 edges
7. `GeoBounds` - 45 edges
8. `WaypointEntity` - 43 edges
9. `Row` - 41 edges
10. `TripDao` - 39 edges

## Surprising Connections (you probably didn't know these)
- `Regression audit 0.19.2 versus 0.18.0 (replay harness)` --semantically_similar_to--> `Trace-fidelity gates shredded the trace they protected`  [INFERRED] [semantically similar]
  DOCS/research/tracking-precision-2/regression-audit.md → AGENTS/errors/recording/2026-09-11-quality-gates-shred-trace-into-holes.md
- `Store everything then smooth, instead of record-time hard gates` --semantically_similar_to--> `Root cause: one-shot irreversible decision taken from the past alone`  [INFERRED] [semantically similar]
  DOCS/research/tracking-precision-2/state-of-the-art.md → AGENTS/errors/recording/2026-09-11-quality-gates-shred-trace-into-holes.md
- `TrackGeometry continuous line (map/TrackGeometry.kt)` --semantically_similar_to--> `continuousLineOf (single continuous trace line)`  [INFERRED] [semantically similar]
  DOCS/IDEAS.md → AGENTS/errors/recording/2026-10-12-empty-space-between-trace-parts.md
- `CHANGELOG 0.19.2 (walking jump fixes, later reverted)` --references--> `Trace-fidelity gates shredded the trace they protected`  [INFERRED]
  CHANGELOG.md → AGENTS/errors/recording/2026-09-11-quality-gates-shred-trace-into-holes.md
- `Branch flow (main, develop, worktrees)` --conceptually_related_to--> `Original SPECS brief (superseded)`  [AMBIGUOUS]
  README.md → SPECS.md

## Import Cycles
- None detected.

## Hyperedges (group relationships)
- **Improvement loop iterations 1 to 6** — docs_research_tracking_precision_2_improvement_loop_iteration_1_curves, docs_research_tracking_precision_2_improvement_loop_iteration_2_walking_curves_rejected, docs_research_tracking_precision_2_improvement_loop_iteration_3_correlated_fixes, docs_research_tracking_precision_2_improvement_loop_iteration_4_hairpins_rejected, docs_research_tracking_precision_2_improvement_loop_iteration_5_process_noise_rejected, docs_research_tracking_precision_2_improvement_loop_iteration_6_doppler_lag_rejected [EXTRACTED 1.00]
- **Recording pipeline 0.21 components** — recording_fixpipeline, recording_trackpointprocessor, recording_stationarypurgeanchor, smoothing_robusttracksmoother, recording_pipelineevaluationtest [EXTRACTED 1.00]
- **FOSS recorders fused versus raw GPS comparison** — docs_research_tracking_precision_2_apps_in_practice_opentracks, docs_research_tracking_precision_2_apps_in_practice_osmand, docs_research_tracking_precision_2_apps_in_practice_flp_default_finding [INFERRED 0.75]

## Communities (182 total, 62 thin omitted)

### Community 0 - "Recording Contract and Controller"
Cohesion: 0.06
Nodes (29): StateFlow, RecordingController, RecordingSnapshot, RecordingStatus, IDLE, RECORDING, Job, StateFlow (+21 more)

### Community 1 - "Fix Pipeline"
Cohesion: 0.05
Nodes (23): FixPipeline, HeldFix, Outcome, Context, Job, RecordingService, LocationCallback, StoredFix (+15 more)

### Community 2 - "Waypoint and Trip DAOs"
Cohesion: 0.06
Nodes (27): WaypointDao, WaypointEntity, WaypointMediaEntity, WaypointMediaType, PHOTO, VIDEO, MediaViewerOverlay(), PhotoViewer() (+19 more)

### Community 3 - "Bench Trace Evaluation"
Cohesion: 0.07
Nodes (18): BenchCase, CaseResult, DoubleArray, Stats, DrawnPath, DoubleArray, ShapeMetrics, Spot (+10 more)

### Community 4 - "Offline Map Downloads"
Cohesion: 0.07
Nodes (17): DemDownloader, DemTileFetcher, ByteArray, Flow, TileDownloadOutcome, DemDownloaderTest, FakeDemTileStore, Key (+9 more)

### Community 5 - "History ViewModel"
Cohesion: 0.06
Nodes (17): AndroidViewModel, GpxParseError, EMPTY, IO, NO_DATA, NOT_GPX, NOT_XML, HistoryViewModel (+9 more)

### Community 6 - "App Locale"
Cohesion: 0.06
Nodes (16): AppLanguage, DE, EN, ES, FR, SYSTEM, AppLocale, Context (+8 more)

### Community 7 - "Stats Fixtures and Tests"
Cohesion: 0.07
Nodes (7): multiDayTrip(), MultiDayTripFixture, point(), trip(), ts(), SpeedEngineTest, StatsEngineTest

### Community 8 - "Dataset Conversion Scripts"
Cohesion: 0.08
Nodes (41): build_trace(), fix_rows(), google_traces(), hervanta_traces(), main(), nantes_traces(), nmea_degrees(), optional() (+33 more)

### Community 9 - "Settings Repository"
Cohesion: 0.06
Nodes (11): Keys, Flow, T, SettingsRepository, ThemeMode, DARK, LIGHT, SYSTEM (+3 more)

### Community 10 - "Waypoint Relocation"
Cohesion: 0.09
Nodes (19): Activity, CoordinateEditor, CoordinateInput, findActivity(), FullScreenDialogWindow, FullScreenDialogWindowEffect(), GeoPoint, State (+11 more)

### Community 11 - "Trip Recording Tests"
Cohesion: 0.07
Nodes (12): TripEntity, TripState, COMPLETED, RECORDING, GpxImporter, TripMetrics, TripNaming, ResumeTripPicker() (+4 more)

### Community 12 - "Tile Math"
Cohesion: 0.07
Nodes (6): GeoBounds, TileMath, TileRange, DemSpecTest, OfflineAreaManagerTest, TileMathTest

### Community 13 - "Live Gradient Gate"
Cohesion: 0.09
Nodes (12): S, LiveGradientGate, Render, Decision, LiveRenderGate, RenderAfter, RenderNow, UpToDate (+4 more)

### Community 14 - "Robust Track Smoother"
Cohesion: 0.10
Nodes (12): TrackPointEntity, StationaryPurgeAnchor, Result, TripFinalizer, RobustTrackSmoother, RunSmoother, SmoothedTotals, TripTotals (+4 more)

### Community 15 - "Constant Velocity RTS Smoother"
Cohesion: 0.09
Nodes (11): ConstantVelocityRts, DoubleArray, DoubleArray, ProcessNoise, Kernel, CAUCHY, HUBER, DoubleArray (+3 more)

### Community 16 - "Offline Area Manager"
Cohesion: 0.09
Nodes (15): DownloadProgress, ByteArray, Flow, OfflineAreaManager, CreateOfflineRegionCallback, OfflineRegionObserver, OfflineRegionStatusCallback, ListOfflineRegionsCallback (+7 more)

### Community 17 - "Backup and Restore"
Cohesion: 0.10
Nodes (9): BackupManager, Failure, RestartRequired, RestoreResult, BackupManagerTest, ByteArray, Context, SettingsViewModelTest (+1 more)

### Community 18 - "Database Migrations"
Cohesion: 0.10
Nodes (13): MigrationLateTest, MigrationTest, indexNames(), tableInfoColumnNames(), tableNames(), V1Callback, V2Callback, V3Callback (+5 more)

### Community 19 - "Track Map Renderer"
Cohesion: 0.18
Nodes (10): FeatureCollection, Layer, MapLibreMap, Style, LineProps, toTrackPoint(), toTrackPoints(), TrackPoint (+2 more)

### Community 20 - "Restore Errors"
Cohesion: 0.08
Nodes (15): RestoreError, INVALID, READ, ExportFailure, ExportSuccess, Context, Factory, T (+7 more)

### Community 24 - "Settings Screen"
Cohesion: 0.15
Nodes (26): rememberFeedbackHintState(), ImageVector, Modifier, NavigationRow(), SwitchSettingRow(), AboutSection(), AppearanceSection(), BackupSection() (+18 more)

### Community 25 - "Waypoint Pin Bitmaps"
Cohesion: 0.15
Nodes (18): WaypointShape, CIRCLE, DIAMOND, SQUARE, STAR, TRIANGLE, colorNameRes(), ColorSwatch() (+10 more)

### Community 27 - "DEM Tile Store"
Cohesion: 0.10
Nodes (6): DemTileStore, DemTileStoreApi, ByteArray, Context, SQLiteDatabase, SQLiteOpenHelper

### Community 28 - "Errors Registry Checks"
Cohesion: 0.15
Nodes (25): check_entry(), check_filename(), check_frontmatter(), check_indexed(), check_no_emoji(), check_titles(), collect_entries(), _is_valid_iso_date() (+17 more)

### Community 29 - "Map Styles"
Cohesion: 0.10
Nodes (11): MapMode, IGN, MINIMAL, SATELLITE, STANDARD, TERRAIN, MapStyles, Modifier (+3 more)

### Community 30 - "Stats Records Screen"
Cohesion: 0.21
Nodes (21): SpeedRecords, Records, rememberMeasureFormatter(), Row, Modifier, RecordCard(), Modifier, StatCard() (+13 more)

### Community 31 - "Waypoint Capture Tests"
Cohesion: 0.13
Nodes (8): FakeGalleryProvider, ByteArray, Uri, WaypointCaptureTest, ContentProvider, ContentValues, Cursor, ParcelFileDescriptor

### Community 32 - "HUD Metrics"
Cohesion: 0.12
Nodes (19): HudMetric, ALT_MAX, ALT_MIN, ASCENT, AVG_SPEED, DESCENT, DISTANCE, DURATION (+11 more)

### Community 33 - "Offline Area DAO"
Cohesion: 0.14
Nodes (10): OfflineAreaDao, OfflineAreaEntity, OfflineAreaKind, CUSTOM, PACK, OfflineAreaState, DOWNLOADING, FAILED (+2 more)

### Community 34 - "Live Track Feed and Database"
Cohesion: 0.13
Nodes (6): Context, PersonalTrackDatabase, CoroutineScope, LiveTrackFeedTest, MetricsHealerTest, RoomDatabase

### Community 35 - "GPX Parser"
Cohesion: 0.20
Nodes (10): Failure, GpxParseOutcome, GpxParser, GpxParseResult, GpxPoint, GpxTrip, GpxWaypoint, Success (+2 more)

### Community 37 - "Offline UI Models"
Cohesion: 0.20
Nodes (6): ContentProgress, PackAvailability, formatBytes(), mergeOfflineAreas(), OfflineAreaUi, OfflineAreaUiModelsTest

### Community 38 - "Stats Rhythm Charts"
Cohesion: 0.18
Nodes (15): rememberAppLocale(), HourlyProfileChart(), DoubleArray, Dp, Modifier, ProfileBarChart(), WeekdayProfileChart(), DoubleArray (+7 more)

### Community 39 - "Waypoint Date Time"
Cohesion: 0.17
Nodes (13): formatWaypointDateTime(), Modifier, WaypointAdvancedSection(), WaypointDateTimeMath, WaypointRelocateDialog(), PinStyle, ImageVector, Modifier (+5 more)

### Community 40 - "Map Layer Anchor"
Cohesion: 0.17
Nodes (12): Anchor, Below, Kind, LINE, OTHER, SYMBOL, LayerAnchor, OnTop (+4 more)

### Community 41 - "Trip Detail Map Actions"
Cohesion: 0.17
Nodes (20): Modifier, MapActionsMenu(), MapMenuItem, MapMenuItemRow(), ConfirmCancelRow(), CropControls(), DetailTopBar(), EditActionsRow() (+12 more)

### Community 42 - "Current Position Layer"
Cohesion: 0.18
Nodes (16): CurrentPositionLayer, Style, RecordingIndicatorDot(), StatsHud(), ApproximateLocationWarning(), BackgroundLocationRationaleDialog(), IdleContent(), Modifier (+8 more)

### Community 44 - "Offline Maps Screen"
Cohesion: 0.14
Nodes (13): AddChoice, AddCustom, AddPacks, AreaList, ContentStatusLine(), EmptyOfflineAreas(), Modifier, OfflineAreaCard() (+5 more)

### Community 45 - "Main Activity and Shell"
Cohesion: 0.15
Nodes (15): AppShell(), Destination, Customize, History, Map, OfflineMaps, Record, Settings (+7 more)

### Community 46 - "Permission Flow"
Cohesion: 0.16
Nodes (8): Context, PermissionsState, RecordPermissionFlow, Step, EXPLAIN_BACKGROUND, REQUEST_FINE, START, RecordPermissionFlowTest

### Community 47 - "Exploration Engine"
Cohesion: 0.18
Nodes (9): ExplorationEngine, ExplorationStats, GridCell, MonthlyExploration, ExplorationTrendChart(), Modifier, currentMonthNoveltyRatio(), formatPercent() (+1 more)

### Community 48 - "Record Map Mode"
Cohesion: 0.13
Nodes (7): nextMapMode(), Factory, StateFlow, T, ViewModel, RecordViewModel, RecordViewModelFactory

### Community 49 - "Recording Defects Tests"
Cohesion: 0.30
Nodes (6): replayCurrent(), ReplayResult, Recording018DefectsTest, generate(), Scenario, SyntheticTrack

### Community 50 - "Smoother Evaluation"
Cohesion: 0.15
Nodes (9): Row, SmootherEvaluationTest, distanceToSegment(), distanceToTruthPath(), DoubleArray, latitudes(), longitudes(), measure() (+1 more)

### Community 51 - "File Size Check Script"
Cohesion: 0.16
Nodes (18): _build_parser(), check_files(), clean_source(), code_loc(), collect_files(), load_allowlist(), main(), parse_allowlist() (+10 more)

### Community 52 - "Emoji Check Script"
Cohesion: 0.19
Nodes (18): _build_parser(), collect_kotlin_files(), collect_md_files(), collect_strings_xml(), Finding, _is_excluded(), main(), ArgumentParser (+10 more)

### Community 53 - "Heatmap Mode Settings"
Cohesion: 0.14
Nodes (10): HeatmapMode, ALTITUDE, CLASSIC, HALO, SPEED, TRACES, heatmapModeIcon(), ImageVector (+2 more)

### Community 55 - "Global Map ViewModel"
Cohesion: 0.19
Nodes (10): GlobalMapUiState, GlobalMapViewModel, HistoricalKey, HistoricalSnapshot, Flow, StateFlow, ViewModel, ViewModelProvider (+2 more)

### Community 56 - "Trace Continuity Tests"
Cohesion: 0.16
Nodes (5): Case, Measured, Row, TraceContinuityTest, org

### Community 57 - "Stubs Check Script"
Cohesion: 0.16
Nodes (17): collect_files(), Recursively collect eligible files under one or more root paths. Args: paths:…, _build_parser(), collect_files(), main(), ArgumentParser, NamedTuple, Path (+9 more)

### Community 59 - "Geoid Elevation"
Cohesion: 0.17
Nodes (5): Geoid, ByteArray, GeoidFactory, Context, GeoidTestGrid

### Community 60 - "DEM Spec"
Cohesion: 0.18
Nodes (10): DemSpec, Ok, TileEstimate, TooLarge, AddOfflineAreaChoiceScreen(), AddPacksScreen(), ChoiceCard(), Header (+2 more)

### Community 61 - "Predefined Map Packs"
Cohesion: 0.23
Nodes (5): MapPack, PackSanityIssue, PredefinedPacks, sanityCheckPacks(), PredefinedPacksTest

### Community 62 - "Display Position Gate"
Cohesion: 0.14
Nodes (3): DisplayPosition, DisplayPositionGate, DisplayPositionGateTest

### Community 63 - "Global Map Heatmap Labels"
Cohesion: 0.23
Nodes (15): heatmapModeHintRes(), heatmapModeLabelRes(), mapModeHintRes(), mapModeLabelRes(), ChooseTripsDialog(), CustomRangePickerDialog(), EmptyOverlay(), FilterOptionSurface() (+7 more)

### Community 64 - "Bench JSON Output"
Cohesion: 0.24
Nodes (3): BenchJson, T, Parser

### Community 66 - "Agent Docs and ADRs"
Cohesion: 0.17
Nodes (13): ADR 0004 develop/main preprod flow, version.json, Dispatch ladder, Parallelism under mandatory isolation, Pre-merge checklist develop to main, Room migration risk, Preprod build type, agents-md configuration (+5 more)

### Community 67 - "Stats Models"
Cohesion: 0.20
Nodes (10): Granularity, DAY, MONTH, WEEK, YEAR, PeriodBucket, Modifier, PeriodBarChart() (+2 more)

### Community 69 - "Bench Render Script"
Cohesion: 0.27
Nodes (12): ndarray, draw_layers(), fmt(), frame(), inset(), main(), mercator(), Path (+4 more)

### Community 70 - "Baseline Auto-Pause"
Cohesion: 0.20
Nodes (7): movingTimeContributionMillis(), Baseline020AutoPause, baseline020SafeAfterTs(), baseline020Totals(), drawnLine(), replayBaseline020(), toRawFix()

### Community 71 - "App Container"
Cohesion: 0.22
Nodes (9): AppContainer, Job, StateFlow, OkHttpDemTileFetcher, Context, MapLibreInit, Application, PersonalTrackApp (+1 more)

### Community 72 - "Speed Color Scale"
Cohesion: 0.23
Nodes (5): Bounds, SpeedColorScale, Stop, Style, SpeedTrackRenderer

### Community 73 - "Stats Engine"
Cohesion: 0.27
Nodes (4): DoubleArray, PointAttribution, StatsEngine, DayDistance

### Community 74 - "Feedback Hint State"
Cohesion: 0.22
Nodes (5): FeedbackHintHost(), FeedbackHintState, Job, Modifier, FeedbackHintStateTest

### Community 75 - "Deploy Script"
Cohesion: 0.41
Nodes (14): deploy_preprod(), deploy_prod(), deploy_rollback(), die(), find_build_tool(), probe(), render_template(), require_clean_tree() (+6 more)

### Community 76 - "Altitude Color Scale"
Cohesion: 0.24
Nodes (9): AltitudeColorScale, Bounds, Stop, percentile(), AltitudeLegend(), GradientLegend(), Color, Modifier (+1 more)

### Community 77 - "Merge Preview"
Cohesion: 0.23
Nodes (11): rememberDateFormatter(), Modifier, LegendRow(), MergeLegend(), MergePreviewScreen(), MergeSummary(), hexToComposeColor(), Color (+3 more)

### Community 80 - "Pipeline Evaluation Tests"
Cohesion: 0.20
Nodes (3): Measured, PipelineEvaluationTest, Row

### Community 82 - "Legacy Smoother"
Cohesion: 0.30
Nodes (3): DoubleArray, LegacyTrackSmoother, Workspace

### Community 83 - "TODO Check Script"
Cohesion: 0.21
Nodes (13): _build_parser(), collect_files(), Finding, main(), ArgumentParser, NamedTuple, Path, Recursive grep for forbidden markers (TODO/FIXME/XXX/HACK/OPTIMIZE/REVIEW).… (+5 more)

### Community 84 - "ADRs 0001-0003"
Cohesion: 0.18
Nodes (11): ADR 0001 Offline maps, ADR 0002 DEM offline store, ADR 0003 Corridor 3D chunks, ADR 0005 Tracking precision pipeline, ADR 0006 Record everything, robust smoothing, Robust smoother, Smoothed totals, ADR index table (0001-0006) (+3 more)

### Community 85 - "Live Track Presenter"
Cohesion: 0.29
Nodes (5): Input, Flow, LiveTrackFeed, LiveTrack, LiveTrackPresenter

### Community 86 - "Gradient Track Renderer"
Cohesion: 0.38
Nodes (6): GradientTrackRenderer, FeatureCollection, Style, Segment, Spec, LineLayer

### Community 87 - "Waypoint Marker Renderer"
Cohesion: 0.33
Nodes (5): Context, Style, WaypointMarkerRenderer, Feature, SymbolLayer

### Community 90 - "Agent Refs Check Script"
Cohesion: 0.27
Nodes (12): check_frontmatter(), collect_agent_files(), config_types(), finding(), main(), parse_frontmatter(), quirks_text(), Minimal YAML scrape of agents.types entries: name/model/effort. (+4 more)

### Community 91 - "Direction Animation"
Cohesion: 0.23
Nodes (6): DirectionDisplay, ANIMATED, BOTH, CHEVRONS, OFF, DirectionAnimation

### Community 92 - "Direction Renderer"
Cohesion: 0.44
Nodes (5): DirectionRenderer, Bitmap, Context, Style, ValueAnimator

### Community 93 - "Offline Content Selection"
Cohesion: 0.29
Nodes (10): OfflineContentSelection, BASE_MAP, BOTH, TERRAIN, AddCustomAreaScreen(), CustomAreaControls(), Modifier, contentSelectionLabelRes() (+2 more)

### Community 99 - "Tracking Precision Research"
Cohesion: 0.17
Nodes (12): Doppler speed integration for distance, Physical GNSS ceiling, Finalization-time RTS smoother, Tracking precision programme, GnssStatus fix-quality scoring, 2D constant-velocity Kalman filter, Mahalanobis innovation gate (chi2 9.21), movingpandas KalmanSmootherCV (+4 more)

### Community 100 - "Waypoint Tap Effect"
Cohesion: 0.29
Nodes (6): MapLibreMap, rememberWaypointTapEffect(), HitBox, MapLibreMap, WaypointTap, LatLng

### Community 101 - "Network Status"
Cohesion: 0.36
Nodes (7): isOnWifiNow(), Context, State, rememberIsOnWifi(), NetworkCallback, Network, NetworkCapabilities

### Community 108 - "Pipeline 0.21 Evaluation"
Cohesion: 0.22
Nodes (11): Pipeline 0.21 versus 0.20.0 end-to-end evaluation (14 scenarios), 0.21 drawn trace closer to truth in all 14 scenarios, distance within 2.2 percent, State of the art: most accurate on-device GPS trace without correction streams, Root cause: one-shot irreversible decision taken from the past alone, FixPipeline (live dot, ceiling, auto-pause, store), PipelineEvaluationTest (end-to-end replay table), StationaryPurgeAnchor (bounds the auto-pause purge), TrackPointProcessor (record-everything processor, 0.21) (+3 more)

### Community 109 - "Track Geometry Tests"
Cohesion: 0.36
Nodes (3): continuousLineOf(), TrackGeometryTest, LineString

### Community 114 - "Error Records"
Cohesion: 0.25
Nodes (9): Error record domains (app, map, recording, data, tooling, deploy), Fixed-error registry (AGENTS/errors), Trace-fidelity gates shredded the trace they protected, Empty space between two parts of a trip trace, CHANGELOG 0.19.2 (walking jump fixes, later reverted), CHANGELOG 0.20.0 (recording reverted to 0.18.0), CHANGELOG 0.21.0 (record every fused fix, robust smoother), CHANGELOG 0.21.1 (continuous trace join) (+1 more)

### Community 117 - "Chart Primitives"
Cohesion: 0.44
Nodes (7): drawBar(), drawValueBar(), EmptyChartPlaceholder(), Color, Modifier, Offset, Size

### Community 118 - "Period Filter"
Cohesion: 0.28
Nodes (7): AllTime, Custom, PeriodFilter, ThisMonth, ThisWeek, ThisYear, LongRange

### Community 119 - "Synthetic Tracks"
Cohesion: 0.50
Nodes (6): Arc, Piece, Pose, poseAt(), Straight, SyntheticRoutes

### Community 124 - "Unit System"
Cohesion: 0.25
Nodes (3): UnitSystem, IMPERIAL, METRIC

### Community 125 - "HUD Aggregation"
Cohesion: 0.43
Nodes (3): HudAggregationCalculator, TripSummary, TripSummaryCalculator

### Community 129 - "Baseline Processor"
Cohesion: 0.43
Nodes (3): Baseline020Processor, StoredFix, StoredFix

### Community 132 - "Tracking Precision Research 2"
Cohesion: 0.29
Nodes (8): GNSS bench composite score (corner, zigzag, heading, cross p95, distance), google-2020 Android raw GNSS dataset (car, NovAtel truth), tau-hervanta-2023 walking traces (RTKLIB truth), uge-nantes-2024 walking traces (GrafNav PPK truth), Improvement loop baseline (0.21.1, commit 9001af3), Iteration 1: Hermite curves between sparse points (accepted), Drawn-trace improvement loop protocol (TUNING, SYNTHETIC, HOLDOUT confirm), BenchRunnerTest (replays traces through the production pipeline)

### Community 133 - "Function Size Check Script"
Cohesion: 0.25
Nodes (8): _classify_after_signature(), find_functions(), _find_signature_end(), _matching_brace(), Return the index right after the parameter list's matching ``)``. Args:…, Classify what follows a function signature: body, expression, or none. Args:…, Return the index of the ``}`` matching the ``{`` at ``open_idx``. Args:…, Find every measurable function body span in a cleaned source. Args: cleaned:…

### Community 134 - "EGM96 Grid Script"
Cohesion: 0.36
Nodes (7): build_grid(), download_pgm(), main(), parse_pgm(), Re-indexes the source grid to lon -180..+180 and encodes it as int16…, Returns the raw bytes of egm96-15.pgm, trying every mirror in SOURCE_URLS., Parses a 16-bit binary PGM (P5) with GeographicLib's Offset/Scale comments.…

### Community 135 - "History Screen"
Cohesion: 0.52
Nodes (6): HistoryListScreen(), HistoryScreen(), Modifier, RecordingNowCard(), SelectionTopBar(), TripListItem()

### Community 136 - "Period Filter Display"
Cohesion: 0.29
Nodes (4): ActiveOnly, Period, Selection, TripDisplayFilter

### Community 138 - "Correlated Noise Simulation"
Cohesion: 0.43
Nodes (5): CorrelatedNoise, Draw, drawFixes(), DoubleArray, BooleanArray

### Community 140 - "Tracking Precision Notes"
Cohesion: 0.33
Nodes (7): Improvement loop final state (decision 0.9508, HOLDOUT 0.9639), Iteration 2: walking-pace curves (rejected, zigzag constraint), Iteration 3: correlated walking fixes at 1 s (accepted), Iteration 4: curves through hairpins (rejected), Iteration 5: less process noise for walkers (rejected), Iteration 6: Doppler lag in curve headings (rejected), RunInputs.correlationInflation (correlated walking fixes)

### Community 141 - "Size Ceiling Notes"
Cohesion: 0.29
Nodes (7): CeilingNote, FunctionSpan, NamedTuple, A measured function body span., A blocking size violation., A non-blocking note: an allowlisted file now below its recorded ``max=``…, Violation

### Community 144 - "Dark Style Lightener"
Cohesion: 0.53
Nodes (3): DarkStyleLightener, Style, PropertyValue

### Community 146 - "Track Map State"
Cohesion: 0.60
Nodes (5): MapLibreMap, State, Style, rememberTrackMapState(), TrackMapState

### Community 150 - "Product Ideas"
Cohesion: 0.33
Nodes (6): Project CLAUDE.md entry point (imports AGENTS.md), Dashed joins across recording holes (product idea), DOCS folder (product and project notes, non-agentic), TrackCurves cubic Hermite arc builder (map/TrackCurves), TrackGeometry continuous line (map/TrackGeometry.kt), continuousLineOf (single continuous trace line)

### Community 151 - "Tracking Precision Research 3"
Cohesion: 0.33
Nodes (6): FOSS recorders use FLP by default, raw GPS only as a distribution fallback, OpenTracks (raw GPS_PROVIDER only, single static accuracy threshold), OsmAnd (FLP HIGH_ACCURACY 100 ms, 50 m accuracy gate, 5 s interval), FLP versus raw GPS_PROVIDER battery cost, Full-trip Kalman and RTS smoother recomputed per emission (battery regression cause), GNSS duty cycling and reacquisition cost at 1 s versus 3-12 s

### Community 157 - "Download Pages"
Cohesion: 0.50
Nodes (5): Docker Compose download page services, Preprod download page, Preprod QR code linking to APK, Production download page, Production QR code linking to APK

### Community 158 - "Check Common Script"
Cohesion: 0.40
Nodes (4): is_excluded(), Path, Shared utilities for the quality checkers (``scripts/check_*.py``).…, Report whether a path sits under an excluded directory component. Args: path:…

### Community 159 - "Bench Scoring Script"
Cohesion: 0.70
Nodes (4): cells(), known(), main(), score()

### Community 160 - "Reduce Motion"
Cohesion: 0.83
Nodes (3): Context, readReduceMotion(), rememberReduceMotion()

### Community 162 - "Research Notes Sections"
Cohesion: 0.50
Nodes (4): Regression audit 0.19.2 versus 0.18.0 (replay harness), Live and finalized distance disagree (correctness defect), Live screens redraw drawn points every second (small jumps), Replay results per scenario (0.18.0, 0.19.2 and ablations)

### Community 163 - "Research Notes Sections 2"
Cohesion: 0.50
Nodes (4): Barometer relative altitude (OpenTracks pattern), Ascent/descent noise inflation, Terrarium DEM height decoding, OpenTracks

### Community 164 - "Gradle Wrapper Script"
Cohesion: 0.83
Nodes (3): gradlew script, die(), warn()

### Community 165 - "Project README"
Cohesion: 0.50
Nodes (4): Package architecture (recording, map, data, stats, core, ui), Branch flow (main, develop, worktrees), PersonalTrack Android app, Original SPECS brief (superseded)

### Community 166 - "Disk Cleanup Errors"
Cohesion: 0.67
Nodes (3): dl.google.com 404 over IPv6, SDK downloads must force IPv4, Gradle distribution wiped by the clean_disk cron, clean_disk.sh host cleanup cron script

### Community 167 - "Terrain 3D Parked"
Cohesion: 1.00
Nodes (3): Hard-won lessons of the 3D terrain feature, Terrain3D reinstatement runbook (tag terrain3d-v0.4.0), True-3D terrain screen and corridor downloads (parked in 0.4.1)

### Community 172 - "Research Sections 3"
Cohesion: 0.67
Nodes (3): FusedLocationProviderClient (current pipeline), 1 Hz sampling recommendation, Provider choice: FLP vs GPS_PROVIDER

### Community 173 - "Egm96 R8 Keep Notes"
Cohesion: 1.00
Nodes (3): Geoid correction (ellipsoid to MSL), Android 14 MSL altitude API, R8 keep check for egm96 geoid resource

### Community 174 - "Research Sections 4"
Cohesion: 0.67
Nodes (3): Accelerometer stillness (ZUPT), Activity Recognition, Pedestrian dead reckoning (PDR)

### Community 176 - "Monolith Allowlist"
Cohesion: 0.67
Nodes (3): Anti-monolith allowlist (600 LOC tolerance, max=N ceilings), Stdlib Python quality checkers, Anti-monolith allowlist debt (section 5)

## Ambiguous Edges - Review These
- `Branch flow (main, develop, worktrees)` → `Original SPECS brief (superseded)`  [AMBIGUOUS]
  README.md · relation: conceptually_related_to

## Knowledge Gaps
- **151 isolated node(s):** `Record`, `History`, `Map`, `Stats`, `OfflineMaps` (+146 more)
  These have ≤1 connection - possible missing edges or undocumented components. (Counts symbols only; 680 node(s) total have ≤1 connection when file, concept and rationale nodes are included.)
- **62 thin communities (<3 nodes) omitted from report** — run `graphify query` to explore isolated nodes.

## Suggested Questions
_Questions this graph is uniquely positioned to answer:_

- **What is the exact relationship between `Branch flow (main, develop, worktrees)` and `Original SPECS brief (superseded)`?**
  _Edge tagged AMBIGUOUS (relation: conceptually_related_to) - confidence is low._
- **Why does `TrackPointEntity` connect `Robust Track Smoother` to `Recording Contract and Controller`, `Fix Pipeline`, `Waypoint and Trip DAOs`, `Bench Trace Evaluation`, `Baseline Processor`, `History ViewModel`, `Track Downsampler Tests`, `Stats Fixtures and Tests`, `Stationary Purge Tests`, `Correlated Noise Simulation`, `Trip Recording Tests`, `Constant Velocity RTS Smoother`, `Track Map Renderer`, `Trip DAO`, `Trip Operations`, `Track Point Processor Tests`, `HUD Metrics`, `Offline Area DAO`, `Live Track Feed and Database`, `Robust Smoother Tests`, `Current Position Layer`, `Global Map ViewModel Tests`, `Exploration Engine`, `Record Map Mode`, `Recording Defects Tests`, `Smoother Evaluation`, `Track Presenter`, `Global Map ViewModel`, `Trace Continuity Tests`, `Geo and Local Plane`, `Geoid Elevation`, `Record ViewModel Tests`, `Baseline Auto-Pause`, `Stats Engine`, `Pipeline Evaluation Tests`, `Live Track Presenter Tests`, `Legacy Smoother`, `Live Track Presenter`, `Live Smoothed Totals`, `HUD Aggregation Tests`, `Global Map HUD Summary`, `Trip Finalizer Tests`, `Speed Engine`, `Trip Summary Tests`, `GPX Writer`, `Synthetic Tracks`, `Smoothed Totals Tests`, `HUD Aggregation`?**
  _High betweenness centrality (0.224) - this node is a cross-community bridge._
- **Why does `AppContainer` connect `App Container` to `Recording Contract and Controller`, `Waypoint and Trip DAOs`, `Offline Map Downloads`, `History ViewModel`, `History Screen`, `Settings Repository`, `Offline Area Manager`, `Restore Errors`, `Settings Screen`, `DEM Tile Store`, `Stats Records Screen`, `HUD Metrics`, `Live Track Feed and Database`, `Trip Detail Map Actions`, `Current Position Layer`, `Offline Maps Screen`, `Main Activity and Shell`, `Record Map Mode`, `Track Presenter`, `Global Map ViewModel`, `Geoid Elevation`, `Global Map Heatmap Labels`, `Record ViewModel Tests`, `Merge Preview`, `Live Track Presenter`, `Offline Content Selection`, `Offline Content Manager`?**
  _High betweenness centrality (0.095) - this node is a cross-community bridge._
- **Why does `TripEntity` connect `Trip Recording Tests` to `Recording Contract and Controller`, `Waypoint and Trip DAOs`, `History ViewModel`, `History Screen`, `Stats Fixtures and Tests`, `Robust Track Smoother`, `Backup and Restore`, `Trip DAO`, `Trip Operations`, `Offline Area DAO`, `Live Track Feed and Database`, `Trip Detail Map Actions`, `Current Position Layer`, `Global Map ViewModel Tests`, `Record Map Mode`, `Global Map ViewModel`, `Geo and Local Plane`, `Global Map Heatmap Labels`, `Record ViewModel Tests`, `Stats Models`, `Stats Engine`, `Merge Preview`, `HUD Aggregation Tests`, `Global Map HUD Summary`, `Speed Engine`, `GPX Writer`?**
  _High betweenness centrality (0.061) - this node is a cross-community bridge._
- **Are the 10 inferred relationships involving `SettingsRepository` (e.g. with `.`heatmapMode round-trips ALTITUDE and falls back to TRACES for an unknown stored value`()` and `.`hudMetrics defaults to DURATION and DISTANCE, round-trips a selection in enum order, and ignores unknown CSV entries`()`) actually correct?**
  _`SettingsRepository` has 10 INFERRED edges - model-reasoned connections that need verification._
- **What connects `Record`, `History`, `Map` to the rest of the system?**
  _151 weakly-connected nodes found - possible documentation gaps or missing edges._
- **Should `Recording Contract and Controller` be split into smaller, more focused modules?**
  _Cohesion score 0.05555555555555555 - nodes in this community are weakly interconnected._