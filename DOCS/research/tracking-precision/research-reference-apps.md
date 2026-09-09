# GPS track-recording pipelines: reference research

> Agent research snapshot, 2026-09-09 -- not maintained documentation. Source for AGENTS/adr/0005-tracking-precision-pipeline.md; on divergence, the code and AGENTS/ win. See README.md in this folder for the synthesis.


Context: PersonalTrack (`app/src/main/kotlin/com/personaltrack/recording/TrackPointProcessor.kt`)
currently filters fixes with: `MAX_ACCURACY_METERS=50f`, `MOVING_MAX_ACCURACY_METERS=35f`,
`STATIONARY_MAX_ACCURACY_METERS=20f`, `STATIONARY_SPEED_THRESHOLD_MPS=0.5`, ultra tier
(30/25/15), `WARMUP_MAX_ACCURACY_METERS=25f` over `WARMUP_WINDOW_MILLIS=30s`,
`MAX_IMPLIED_SPEED_MPS = Geo.MAX_PLAUSIBLE_SPEED_MPS`, `OUTLIER_RECOVERY_STREAK=2`,
`SEGMENT_GAP_MULTIPLIER=3`, `MIN_STORE_DISPLACEMENT_METERS=6.0`,
`STORE_DISPLACEMENT_ACCURACY_MULTIPLIER=0.7`. No barometer/altitude smoothing, no Kalman
filter, no raw-GNSS usage.

---

## 1. OpenTracks (Apache-2.0, github.com/OpenTracksApp/OpenTracks, moved to
codeberg.org/OpenTracksApp/OpenTracks)

Source read: `src/main/java/de/dennisguse/opentracks/services/handlers/TrackPointCreator.java`,
`sensors/GpsHandler.java`, `sensors/GpsStatusManager.java`, `sensors/AltitudeChangeHandler.java`,
`sensors/PressureSensorUtils.java`, `services/TrackRecordingManager.java`,
`data/models/Position.java`, `res/values/settings.xml` (all on `main` branch, codeberg mirror).

**Accuracy filter** — `Position.fulfillsAccuracy()`
(`data/models/Position.java`): `hasHorizontalAccuracy() && horizontalAccuracy.lessThan(thresholdHorizontalAccuracy)`.
Applied once, in `GpsHandler.onDataReceived()`
(`sensors/GpsHandler.java`): fixes with `!position.hasValidLocation()` (lat/lon out of range) or
failing `fulfillsAccuracy()` are dropped before ever reaching the aggregator — i.e. **no
adaptive/tiered accuracy** (unlike PersonalTrack's moving/stationary/ultra tiers): one static
threshold only.

Defaults (`res/values/settings.xml`):
- `recording_gps_accuracy_default = 50` (m) — user-selectable list: 10 (excellent) / 20 / 30 /
  50 (default) / 100 / 200 / 500 / 1000 / 2000 (poor).
- `recording_distance_interval_default = 10` (m) — this is the **min-displacement gate**
  (`TrackRecordingManager.onNewTrackPoint`: stores only if
  `distanceToLastStoredTrackPoint.greaterOrEqualThan(recordingDistanceInterval)`).
- `min_sampling_interval_default = 0` (s) — min time between *sensor samples* (not storage).
- `idle_duration_default = 10` (s, options 0/off, 5, 10, 15, 30, 45, 60, 120).

**Idle detection is purely timer-based, not speed-based**
(`services/TrackRecordingManager.java`): every time a point is stored (moved
`>= recordingDistanceInterval`), `scheduleNewIdleTimeout()` re-arms a `Handler.postDelayed`
for `idleDuration` millis. If it fires before the next stored point, `onIdle()` inserts a
synthetic `TrackPoint.Type.IDLE` and calls back `IdleObserver.onIdle()`. There is **no implied
speed / GPS-jump sanity check anywhere** in OpenTracks (confirmed absent from `GpsHandler`,
`AggregatorGPS`, `TrackRecordingManager`) — a bad long-distance jump is filtered only if it also
fails the (static) accuracy threshold.

**GPS signal-loss / stale detection** — `sensors/GpsStatusManager.java`:
`SIGNAL_LOST_THRESHOLD = Duration.ofSeconds(30)`, extended by the min-sampling-interval setting;
distinguishes `GPS_SIGNAL_BAD` (fix received but fails `fulfillsAccuracy`) from `GPS_SIGNAL_LOST`
(nothing received within the threshold).

**Altitude / barometer fusion** — `sensors/AltitudeChangeHandler.java` +
`sensors/PressureSensorUtils.java`: altitude gain/loss is computed from the barometer (internal
or Bluetooth Environmental Sensing Service), independent of GPS altitude. Constants:
`ALTITUDE_CHANGE_DIFF_M = 3.0f` (a pressure-derived altitude delta smaller than 3 m is treated as
noise and dropped) and `EXPONENTIAL_SMOOTHING = 0.3f` (exponential smoothing factor applied to
raw pressure before differencing). This is a genuinely useful, cheap technique: barometer noise
floor is far lower than GPS-altitude noise, and OpenTracks uses it purely for gain/loss
accumulation (not absolute altitude).

No Kalman filter, no WLS, no raw-GNSS. Architecture is a clean per-sensor `SensorHandler` chain
feeding a `SensorDataSet`, aggregated once per `TrackPointCreator.createTrackPoint()` call.

---

## 2. GPSLogger for Android (GPLv2+, github.com/mendhak/gpslogger)

Source read: `gpslogger/src/main/java/com/mendhak/gpslogger/GpsLoggingService.java` (1419 lines,
`onLocationChanged` ~L960-1130), `GeneralLocationListener.java`,
`common/PreferenceHelper.java`, `common/PreferenceNames.java`.

`GeneralLocationListener` (implements `LocationListener`, `GpsStatus.Listener`,
`GpsStatus.NmeaListener`) is a thin per-provider (GPS / Network / Passive) relay: it stuffs
NMEA-derived HDOP/PDOP/VDOP/geoid-height/DGPS-age/DGPS-id into the `Location`'s `Bundle` and
forwards to `GpsLoggingService.onLocationChanged(loc)`, where **all** filtering happens
sequentially:

1. Stale-cache guard: drop if `loc.getTime() <= previousLocationInfo.getTime()`.
2. **Time filter**: drop unless `(now - lastTimestamp) >= minimumLoggingInterval * 1000`
   (skipped for passive locations / annotations / single-point mode). Passive locations instead
   use a separate `passiveFilterInterval`.
3. Listener-selection filter (respect GPS-only vs Network-only vs Passive-only user choice).
4. **Implied-speed "ridiculous jump" guard** (hardcoded, not configurable):
   `distanceTravelled / timeDifference > 357` m/s (~1285 km/h) → discard with a warning log.
   This is the closest published analogue to PersonalTrack's `MAX_IMPLIED_SPEED_MPS` gate, but
   GPSLogger's is a single hardcoded supersonic-jet-speed ceiling, not tiered to accuracy/motion
   state.
5. **Accuracy filter + retry/best-of window**: if `minimumAccuracy > 0` and
   `loc.getAccuracy() > minimumAccuracy`, the point is provisionally rejected; a
   `firstRetryTimeStamp` starts a `loggingRetryPeriod`-second window during which points keep
   being discarded (`"Only accuracy of X m. Point discarded"`); if the window expires without a
   good fix, GPSLogger gives up for this cycle (`stopManagerAndResetAlarm()`, i.e. stops trying
   until the next scheduled interval) rather than storing a bad point. An optional
   `shouldGetBestPossibleAccuracy` mode instead keeps the single best (lowest-accuracy-value)
   fix seen during the retry window and uses that once the window elapses — a manual "best of N"
   approximation of a real fusion filter.
6. **Min-distance filter**: if `minimumDistanceInterval > 0` and the new fix is closer than that
   to the last stored point, discard (`stopManagerAndResetAlarm()` again — i.e. also cuts the GPS
   listening cycle short).
7. `absoluteTimeout`: separately bounds how long the location manager is kept listening per fix
   attempt regardless of accuracy outcome (battery/duty-cycle guard, not a data-quality filter).

Defaults (`common/PreferenceHelper.java`, `SharedPreferences` string defaults):
- `MINIMUM_INTERVAL` (time_before_logging) = **60 s**.
- `MINIMUM_DISTANCE` (distance_before_logging) = **0 m** (disabled by default).
- `MINIMUM_ACCURACY` (accuracy_before_logging) = **40 m**.
- `LOGGING_RETRY_TIME` (retry_time) = **60 s**.
- `ABSOLUTE_TIMEOUT` (absolute_timeout) = **120 s**.
- `PASSIVE_FILTER_INTERVAL` = **1 min**.
- `shouldGetBestPossibleAccuracy` = **false** by default.

GPSLogger is duty-cycled (start GPS, wait up to `absolute_timeout`, get best/first fix passing
accuracy, log, stop GPS, sleep `MINIMUM_INTERVAL`, repeat) — a fundamentally different model from
OpenTracks/PersonalTrack's continuously-open `FusedLocationProviderClient` stream; less relevant
for a continuous track recorder but the retry/best-of-window idea and the single hardcoded
implausible-speed ceiling are directly reusable ideas.

---

## 3. mad-location-manager (MIT, github.com/maddevsio/mad-location-manager)

Source read: `madlocationmanager/src/main/java/mad/location/manager/lib/Services/Settings.java`,
`Filters/GeoHash.java`, README, demo app `MainActivity.java`.

**Maturity / status**: 576 stars, last commit 2025-06-13, **not archived** but the README itself
says *"New version with a lot of fixes is available [here]"* pointing to
`github.com/maddevsio/mad-location-manager-lib` — i.e. the classic repo is effectively
superseded/frozen by its own author. Licence: MIT.

**Approach**: fuses `FusedLocationProvider`/GPS fixes with accelerometer + rotation-vector (or
Madgwick-filtered gyro/magnetometer) linear acceleration through a Kalman filter
(`Filters/KalmanFilter.java`, `GPSAccKalmanFilter.java`) so that between sparse/noisy GPS fixes
the position is propagated by double-integrating device acceleration, with GPS fixes acting as
the correction/measurement step. Rationale (blog + README): "GPS coordinates are not very
accurate but don't accumulate error; accelerometer is precise short-term but integration drift
accumulates — Kalman is the standard way to fuse a bias-free-but-noisy sensor with a
precise-but-drifting one."

**GeoHash "thinning" filter** (`Filters/GeoHash.java`): encodes each fused point to a geohash at
a configurable precision (`geoHashPrecision`, demo default **6**, i.e. ~1.2 km x 0.6 km cell —
actually GeoHash precision 6 is closer to ~1.2km; used here as a coarse dedup/merge key) and
requires a minimum point count (`geoHashMinPointCount`, demo default **2**) inside a cell before
treating a cluster as significant — this is the mechanism that "eliminates additional distance
when the object is motionless" (i.e. absorbs GPS jitter around a stationary point instead of
integrating fake displacement).

**`Settings` fields and demo defaults** (`app/.../MainActivity.java`):
`accelerationDeviation = Utils.ACCELEROMETER_DEFAULT_DEVIATION`, `gpsMinDistance = 10` (m),
`gpsMinTime = 2000` (ms), `positionMinTime = 500` (ms, output position tick), `geoHashPrecision =
6`, `geoHashMinPointCount = 2`, `sensorFrequencyHz = 10`, `filterMockGpsCoordinates = true`,
`onlyGpsSensor = false` (i.e. use fused provider), `useGpsSpeed = true`,
`velFactor = Utils.DEFAULT_VEL_FACTOR`, `posFactor = Utils.DEFAULT_POS_FACTOR` (Kalman
process/measurement-noise tuning knobs, values not shown in the fetched file — defined in
`Utils.java`, not fetched here).

**Claimed results**: README/blog claim reduced route noise and elimination of "sharp jumps to
points remote from the real route" and of drift while stationary; no quantitative accuracy
numbers (e.g. RMSE) are published in the README — claims are qualitative/marketing, not backed
by a benchmark table in-repo.

**Verdict for reuse**: the *idea* (accelerometer-aided dead-reckoning between fixes via Kalman,
plus a geohash-based stationary-jitter absorber) is the most sophisticated of the FOSS trackers
reviewed and the closest to what "the most precise pipeline possible" would need, but the
concrete library is stagnant/superseded, Java (not Kotlin-idiomatic), and requires continuous
accelerometer/gyro sampling — a real battery-life cost PersonalTrack's guardrails (single-user,
frugal host, no anticipated flexibility) argue against adopting wholesale. The dead-reckoning
technique is worth reading `mad-location-manager-lib` before deciding, but is a bigger
architectural commitment than a constants/threshold tweak.

---

## 4. OsmAnd (GPLv3 for code, github.com/osmandapp/OsmAnd)

Source read: `OsmAnd/src/net/osmand/plus/OsmAndLocationProvider.java` (946 lines),
`OsmAnd/src/net/osmand/plus/plugins/monitoring/SavingTrackHelper.java`,
`OsmAnd/src/net/osmand/plus/settings/backend/OsmandSettings.java`.

**Important correction of a common assumption**: OsmAnd's `USE_KALMAN_FILTER` constant
(`OsmAndLocationProvider.java` L126-127, `KALMAN_COEFFICIENT = 0.04f`) is used **only to smooth
the compass/bearing heading** (`filterCompassValue()`, exponential-style smoothing of sin/cos of
the heading), gated by the user setting `USE_KALMAN_FILTER_FOR_COMPASS`. **It is not applied to
GPS position at all.** There is no location-domain Kalman filter in OsmAnd's live location
provider — position fixes are used essentially as received from the platform location APIs.

**Staleness constants** (`OsmAndLocationProvider.java`):
`LOCATION_TIMEOUT_TO_BE_STALE = 2 minutes`, `STALE_LOCATION_TIMEOUT_TO_BE_GONE = 20 minutes`
(after which a cached last-known location is discarded entirely, not just flagged stale).
`ACCURACY_FOR_GPX_AND_ROUTING = 50` (m) — a static accuracy gate used to decide whether a fix is
good enough to use for GPX/routing purposes (`isPointAccurateForRouting`-style check at L373:
`!loc.hasAccuracy() || loc.getAccuracy() < ACCURACY_FOR_GPX_AND_ROUTING`) — same 50 m figure as
OpenTracks' default and PersonalTrack's `MAX_ACCURACY_METERS`.

**MSL/geoid altitude correction** (`convertLocation()`, L578-608): on Android 14+ (`UPSIDE_DOWN_CAKE`),
if the platform `Location` exposes `hasMslAltitude()`, OsmAnd prefers the platform's own
Mean-Sea-Level altitude, gated by `MSL_CALIBRATION_MAX_ACCURACY = 10f` — MSL altitude is trusted
only if its own reported vertical accuracy is `<= 10 m`; a dynamic geoid offset
(`ellipsoidal - MSL`) is cached from the first qualifying fix and reused. On older Android, it
falls back to a bundled geoid-height grid (`GeoidAltitudeCorrection`) subtracted from the raw
ellipsoidal GPS altitude, or to the last cached MSL-derived offset if the fix has moved less than
some distance from the cached reference point (`MapUtils.getDistance` check before reuse). This
is the standard WGS84-ellipsoid-to-MSL geoid correction that GPS altitude needs and that
PersonalTrack currently has no equivalent of.

**Track-recording plugin filters** (`SavingTrackHelper.shouldRecordLocation()`), i.e. OsmAnd's
actual GPX-recording gate, separate from the live map-following provider above:
- `SAVE_TRACK_INTERVAL` (ms) default **5000** (5 s) — time-based recording cadence.
- `SAVE_TRACK_MIN_DISTANCE` (m) default **0** (disabled) — min-displacement gate, same role as
  PersonalTrack's `MIN_STORE_DISPLACEMENT_METERS`; code comment explicitly says
  min-distance/precision/min-speed "should all be 0 for the default profile, as we have no
  interface to change them" — per-profile overrides for Car/Bicycle/Pedestrian exist in source
  but are commented out (dead code, never shipped: e.g. `SAVE_TRACK_MIN_DISTANCE.setModeDefaultValue(CAR, 5f)`).
- `SAVE_TRACK_PRECISION` (m) default **50.0f** — accuracy gate: `location.getAccuracy() > precision`
  → don't record.
- `SAVE_TRACK_MIN_SPEED` (m/s) default **0** (disabled) — points below this speed are dropped
  entirely (a much blunter idle strategy than OpenTracks' timer-based idle or PersonalTrack's
  stationary-tier accuracy tightening: OsmAnd's, when enabled, throws the point away instead of
  keeping a tighter-tolerance stationary point).

No implied-speed / GPS-jump sanity check found anywhere in the reviewed files (neither in the
live provider nor in `SavingTrackHelper`).

---

## 5. Locus Map (closed-source; docs only, help.locusmap.eu / docs.locusmap.eu)

No source available (proprietary). Documented behaviour:
- **Altitude Manager**: GPS/FLP altitude is the *baseline* measurement; the barometric pressure
  sensor (internal or paired) is used to interpolate/smooth between GPS-altitude updates and to
  damp short-term GPS-altitude noise, not the other way around. Pressure sensor auto-calibrates
  against GPS-or-SRTM altitude at start, then periodically re-syncs — admin-stated cadence
  (community help-desk answer, not official spec): full pressure recalibration "currently once
  per hour", with sensitivity/step changes applied "over 15 minutes" to avoid visible jumps.
- **GPS filter on altitude**: selectable strength from none to "ultra heavy"; heavier settings
  trade responsiveness for smoothness (explicit trade-off documented, no published numeric
  window/alpha).
- **SRTM assistance**: can either blend with or fully replace GPS-derived altitude ("replace GPS
  values" mode confirmed in a help-desk thread), i.e. Locus treats offline DEM data as an
  optional ground truth for altitude, independent of live GPS/barometer.

No numeric horizontal-accuracy / min-distance constants are published; Locus's manual focuses on
altitude handling, not the horizontal fix-acceptance pipeline.

---

## 6. Strava / Garmin / Komoot (closed-source; public docs only)

**Strava** (support.strava.com):
- *How Distance is Calculated*: two families of algorithm — "ground speed distance" (wheel-sensor
  revolution counting, e.g. Garmin GSC-10, prioritized over GPS when present: PowerTap hub >
  GSC-10 > GPS) vs "GPS-calculated distance" (straight-line connect-the-dots between fixes,
  assumes flat ground, ignores elevation contribution to path length). Real-time on-device
  distance streams can suffer "stuck points" (no distance added despite movement); Strava can
  optionally re-derive distance server-side from raw GPS coordinates post-upload to smooth these
  out. A user-facing "Correct Distance" manual override exists for outlier GPS removal.
- *Elevation*: for barometric-altimeter devices, uses the recorded barometric stream directly.
  For non-barometric devices, cross-references GPS lat/lon against **Strava's own elevation
  basemap**, itself built by aggregating barometric-altimeter activities uploaded by other users
  over time (crowdsourced ground truth), explicitly to counter "inherent variability in GPS
  data" — falls back to "the former method with a public [elevation] database" when basemap
  coverage is missing for a segment.
- *Bad GPS Data* support article names three distinct, terminology-worthy failure modes:
  **GPS drift** (path deviates from ground truth, caused by signal obstruction — trees, canyons,
  buildings, cloud cover), **GPS bounce** (multipath: signal reflects off tall structures before
  reaching the receiver, adding spurious distance), **lost GPS signal** (gap in fixes; Strava
  explicitly connects the pre-loss and post-reacquisition points with a straight line — i.e. no
  special gap handling beyond linear interpolation, which will under-report distance/elevation
  across the gap). No numeric thresholds published for any of this; it's proprietary.

**Garmin**: Connect/device docs confirm elevation gain/loss is "filtered" server- and
device-side to "get rid of junk data" (their wording), with an `Auto` / `Altimeter Only` /
`Barometer Only` mode selectable on barometric watches, and automatic elevation correction
applied server-side in Garmin Connect for non-barometric devices. No algorithm or numeric filter
constants are published — acknowledged proprietary.

**Komoot**: states it "analyzes and processes GPS data by means of especially developed
algorithms", explicitly removes "virtual inclines" and handles "significant jumps in the GPS
signal" as a stated design goal, and separately smooths/corrects barometric vs GPS elevation
streams. Built on GraphHopper for routing but the recording/elevation-correction pipeline itself
is not open source and no constants are published.

**Takeaway from this trio**: the only reusable, non-proprietary idea is architectural, not
numeric — (a) treat GPS gaps explicitly rather than silently straight-line-interpolating across
them (Strava's own docs flag this as a known accuracy loss, i.e. a place competitors are weaker,
not a target to imitate), and (b) elevation correction quality in the industry converges on
*either* a real barometer *or* a crowdsourced/DEM basemap — GPS-only altitude is treated
industry-wide as the least trustworthy source, consistent with OpenTracks' and OsmAnd's designs.

---

## 7. Google GnssLogger / gps-measurement-tools (Apache-2.0,
github.com/google/gps-measurement-tools)

Source read: `GNSSLogger/app/.../RealTimePositionVelocityCalculator.java`,
`GNSSLogger/pseudorange/.../UserPositionVelocityWeightedLeastSquare.java` (1056 lines),
`GNSSLogger/pseudorange/.../PseudorangeSmoother.java`.

This is **not** a filtered-fix consumer like the other six apps — it operates one layer below
`FusedLocationProvider`, directly on raw `GnssMeasurementsEvent`/`GnssNavigationMessage`
(pseudoranges, Doppler, carrier phase) exposed since Android 7/8's raw-GNSS API, and computes its
own position fix from scratch via `UserPositionVelocityWeightedLeastSquare`:
- Iterative **weighted least-squares** solver over per-satellite pseudoranges (Apache Commons
  Math `RealMatrix`/`QRDecomposition`/`LUDecomposition`), with named constants exposing exactly
  what a from-scratch GNSS solver needs: `LEAST_SQUARE_TOLERANCE_METERS = 4.0e-8`,
  `ATMOSPHERIC_CORRECTIONS_THRESHOLD_METERS = 1000.0` (ionospheric/tropospheric correction only
  applied once the position correction is below this, to avoid destabilizing early iterations),
  `MINIMUM_NUMBER_OF_SATELLITES = 4`, `RESIDUAL_TO_REPEAT_LEAST_SQUARE_METERS = 20.0` (re-run
  the solve if residuals exceed this), `MAXIMUM_NUMBER_OF_LEAST_SQUARE_ITERATIONS = 100`, plus
  DLL-correlator-modeling constants (`GPS_CHIP_WIDTH_T_C_SEC = 1e-6`,
  `GPS_CORRELATOR_SPACING_IN_CHIPS = 0.1`, `GPS_DLL_AVERAGING_TIME_SEC = 20e-3`).
- A `PseudorangeSmoother` interface with at least a `PseudorangeNoSmoothingSmoother`
  implementation present in-tree (classic carrier-smoothing / Hatch-filter slot exists
  architecturally even where unused by default).
- Full satellite-position (`SatellitePositionCalculator`), clock-correction
  (`SatelliteClockCorrectionCalculator`), ionospheric (`IonosphericModel`) and tropospheric
  (`TroposphericModelEgnos`) correction stages — i.e. a genuine, from-first-principles GNSS
  positioning engine.

**Reusability verdict for PersonalTrack**: **not reusable as-is and not worth adopting.**
`GnssMeasurementsEvent` raw data (a) is not exposed by `FusedLocationProviderClient` (which is
what PersonalTrack uses and what the app's guardrails imply — no reason given to abandon it), (b)
requires `LocationManager.registerGnssMeasurementsCallback`, a hardware capability that varies a
lot across devices/chipsets and years (`minSdk 29` devices are inconsistent), and (c) reimplementing
a WLS GNSS solver is a multi-week undertaking that duplicates work Android's own fused/GNSS chip
firmware already does, for uncertain gains on a phone (vs. a survey-grade receiver). This is
useful purely as *reference knowledge* of what "as precise as physically possible" looks like,
confirming that FusedLocationProviderClient + a good post-filter (which is what all six consumer
apps above do) is the right layer to work at, not raw pseudoranges.

---

## Comparison table

| Project | Horizontal-accuracy gate | Min displacement | Implied-speed / jump guard | Idle handling | Altitude source | Position smoothing/fusion | Licence |
|---|---|---|---|---|---|---|---|
| **PersonalTrack (current)** | tiered: 50/35/20 m (default), 30/25/15 (ultra), moving vs stationary | 6 m, scaled by accuracy (x0.7) | yes, `MAX_IMPLIED_SPEED_MPS` (`Geo.MAX_PLAUSIBLE_SPEED_MPS`) | speed threshold 0.5 m/s + tighter stationary accuracy tier | raw FLP altitude, no correction | outlier-recovery streak (2), warmup window (30s @ 25m) | (proprietary, personal) |
| **OpenTracks** | single static threshold, default 50 m (10-2000 range) | 10 m (`recording_distance_interval`) | **none** | pure timer (10 s default) since last stored point | barometer gain/loss (3 m noise floor, 0.3 exp. smoothing), GPS altitude for absolute position | none (no Kalman/WLS) | Apache-2.0 |
| **GPSLogger** | static, default 40 m, with retry/best-of window (60 s) | 0 m default (disabled) | yes, hardcoded 357 m/s (~1285 km/h) | n/a (duty-cycled, not continuous) | not GPS-altitude-corrected (not reviewed in depth) | none; optional "best fix in window" | GPLv2+ |
| **mad-location-manager** | not primarily accuracy-gated; GPS min-distance 10 m / min-time 2 s (demo) | geohash-cluster based (precision 6, min 2 pts) | implicit via Kalman correction step | absorbed by geohash clustering | not its focus | **Kalman filter, GPS+accelerometer dead-reckoning fusion** | MIT (repo itself stagnant/superseded) |
| **OsmAnd** (recording plugin) | static, default 50 m (`SAVE_TRACK_PRECISION`) | 0 m default (disabled) | **none found** | min-speed filter, 0 m/s default (disabled) — binary drop, not a tier | MSL/geoid correction gated at 10 m vertical accuracy, geoid-grid fallback | "Kalman filter" exists but only smooths **compass heading**, not position | GPLv3 |
| **Locus Map** | not published | not published | not published | not published | barometer-primary with periodic GPS/SRTM recalibration (~hourly), selectable filter strength (none..ultra heavy) | proprietary | closed |
| **Strava/Garmin/Komoot** | not published | not published | not published (Strava explicitly straight-lines across signal-loss gaps) | not published | barometer where available; else crowdsourced elevation basemap (Strava) / DEM correction (Komoot) | proprietary | closed |
| **Google GnssLogger** | n/a (raw-measurement engine) | n/a | n/a | n/a | n/a | full WLS GNSS solver from raw pseudoranges + carrier smoothing slot | Apache-2.0 (reference only, not reusable at this layer) |

## Ranked recommendations for PersonalTrack

1. **Barometer-assisted altitude gain/loss, OpenTracks-style** (highest value/cost ratio). Add an
   internal-barometer listener (`Sensor.TYPE_PRESSURE`) that accumulates elevation gain/loss
   independently of GPS altitude, with a noise floor around OpenTracks' `3 m` and light
   exponential smoothing (`~0.3`) before differencing; keep GPS/FLP altitude for absolute
   position but stop trusting it for gain/loss stats. This directly fixes the "no altitude
   correction" gap and is a bounded, self-contained addition (`stats/` engine + one new sensor
   listener in `recording/`), consistent with "engines stay pure/testable, Android glue thin."
2. **Ellipsoidal-to-MSL geoid correction for absolute altitude display**, OsmAnd-style: prefer
   platform `hasMslAltitude()` when available (gated at reported vertical accuracy `<= 10 m`, per
   OsmAnd's `MSL_CALIBRATION_MAX_ACCURACY`), else bundle/compute a geoid offset. Improves absolute
   elevation numbers (records, stats) without touching the recording hot path.
3. **Keep the current tiered accuracy + implied-speed + min-displacement design as-is** — it is
   already more sophisticated than every open-source competitor reviewed (OpenTracks, GPSLogger,
   OsmAnd all use a single static accuracy threshold; none has a stationary/moving split as fine
   as PersonalTrack's). No changes indicated here.
4. **Consider GPSLogger's "retry/best-of-window" idea only for the warmup phase**: instead of
   (or in addition to) `WARMUP_MAX_ACCURACY_METERS` gating, optionally hold the single best fix
   seen during the warmup window and emit that once the window elapses, rather than emitting the
   first fix that clears the bar. Small, bounded change to `TrackPointProcessor`'s warmup logic.
5. **Do not adopt Kalman/dead-reckoning fusion** (mad-location-manager's approach) or raw-GNSS WLS
   (GnssLogger's approach) — both fail the "simplicity first" / "no anticipated flexibility"
   guardrail for a single-user app already getting FLP-quality fixes, cost continuous
   accelerometer/gyro battery drain, and the reference implementation for the former is itself
   stagnant/superseded by its own author. Flag as explicitly rejected, not merely unconsidered.
6. **Do not add an OsmAnd/GPSLogger-style binary min-speed idle drop** — PersonalTrack's existing
   stationary-tier tightening (keep the point, but demand better accuracy) is strictly better
   than OsmAnd's default behavior of silently discarding any fix below a speed floor, which loses
   real stationary-position data (e.g. waypoints, pauses).
7. **GPS-gap handling**: Strava's own docs flag straight-line interpolation across signal-loss
   gaps as a known weak point industry-wide. PersonalTrack's `SEGMENT_GAP_MULTIPLIER = 3` already
   splits a track segment rather than bridging a long gap with a fake straight line — this is
   already better than what Strava describes doing; no change needed, but worth documenting in
   `AGENTS/GLOSSARY.md` or an ADR as a deliberate, verified-superior choice if not already there.
