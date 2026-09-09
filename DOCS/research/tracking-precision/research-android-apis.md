# Research: maximizing offline GNSS positional accuracy on Android (minSdk 29 / targetSdk 35)

> Agent research snapshot, 2026-09-09 -- not maintained documentation. Source for AGENTS/adr/0005-tracking-precision-pipeline.md; on divergence, the code and AGENTS/ win. See README.md in this folder for the synthesis.


Context: PersonalTrack records GPS tracks 100% on-device, currently FusedLocationProviderClient
(FLP) + LocationRequest.Builder(intervalMs).setPriority(PRIORITY_HIGH_ACCURACY)
.setMinUpdateIntervalMillis(...).setMaxUpdateDelayMillis(0), filtered by Location.accuracy.
Hard constraint: no network calls beyond the four map-tile endpoints already allow-listed in
AGENTS.md (no NTRIP/RTK corrections, no Google assisted-GNSS beyond what the OS does natively).

---

## 1. Provider choice: FLP vs LocationManager.GPS_PROVIDER vs LocationManager.FUSED_PROVIDER

- **FusedLocationProviderClient (Google Play services)** is a black box: it fuses GPS, Wi-Fi,
  cell and sensor signals even under `PRIORITY_HIGH_ACCURACY`; Google does not document a way to
  force GPS-only fixes through it, and it applies its own internal smoothing/snapping. For a track
  recorder that wants raw GNSS fixes, this is the wrong primitive — it optimizes for
  general-purpose "best guess location", not geodetic fidelity.
  Source: https://developers.google.com/location-context/fused-location-provider/
- **`LocationManager.GPS_PROVIDER`** (`android.location`, available since API 1) gives direct,
  unmixed access to the GNSS chipset: `requestLocationUpdates(LocationManager.GPS_PROVIDER,
  minTimeMs, minDistanceM, listener)`. This is what both open-source reference apps use (see §7).
  It is the only provider guaranteed to be pure-GNSS with no Wi-Fi/cell blending.
- **`LocationManager.FUSED_PROVIDER`** — the constant `"fused"` was added in **API 31 (Android
  12)**: "if present, this provider may combine inputs from several other location providers to
  provide the best possible location fix" — i.e. it is the *platform's own* fused provider
  (distinct from Google Play services FLP, but conceptually the same kind of blend). Not useful
  for raw-GNSS goals either, and unavailable below API 31.
  Source: https://developer.android.com/reference/android/location/LocationManager
- **Detecting a fix's real source**:
  - `Location.getProvider()` returns the provider string (`"gps"`, `"network"`, `"fused"`,
    `"passive"`) — reliable when *not* going through FLP; FLP's fused fixes may still tag
    `"fused"` or `"gps"` depending on internal blend, undocumented in detail.
  - `Location.getExtras()` — with `GPS_PROVIDER`, the bundle exposes a `"satellites"` int key
    (count of satellites used in the fix); with the network provider a `"networkLocationType"`
    key can appear (`"wifi"`/`"cell"`) but this is only present with `NETWORK_PROVIDER`, not
    reliably with FLP output.
  - `Location.isMock()` (API 31+) replaces the deprecated `isFromMockProvider()` (deprecated
    Android 12) to detect spoofed locations — irrelevant to accuracy but useful defensively.
    **Caveat found in the wild**: `FusedLocationProviderClient.getLastLocation()` has been
    reported to return `isFromMockProvider() == false` even when the underlying fix *is* mocked —
    another argument for bypassing FLP.
    Source: https://github.com/googlesamples/android-play-location/issues/133
  - **Conclusion for Q1**: `LocationManager.GPS_PROVIDER` is the rawest, most accuracy-faithful
    choice for a dedicated track recorder. `requestLocationUpdates(GPS_PROVIDER, intervalMs, 0f,
    listener)` reliably delivers GPS-only fixes at up to 1 Hz on essentially all devices (this is
    exactly what GPSLogger and BasicAirData GPSLogger do, both with `1000` ms — see §7). Below
    1 s, delivery becomes chipset-dependent (§6).

## 2. Dual-frequency (L1+L5) multi-constellation GNSS

- Support is **discovered at runtime**, never assumed from a device list — it's chipset/firmware
  dependent, not modeled by device-tier heuristics:
  - `LocationManager.getGnssCapabilities()` → `GnssCapabilities` (class since **API 30**), check
    `hasMeasurements()` (raw measurements support, API 31 accessor on the class though raw
    measurements themselves existed since API 24) — the class does not expose a direct
    "hasDualFrequency()" boolean; dual-frequency capability is inferred from **actually observing
    two different `getCarrierFrequencyHz()` values for the same satellite (svid) in a
    `GnssMeasurementsEvent`** — e.g. one measurement at ~1575.45 MHz (L1) and another at
    ~1176.45 MHz (L5) for the same SVID.
    Source: https://developer.android.com/reference/android/location/GnssCapabilities
  - `GnssMeasurement.getCarrierFrequencyHz()` (API 26+, `hasCarrierFrequencyHz()` guards it) is
    the concrete signal. First Android phone to expose it was the Xiaomi Mi 8 (2018, GPS L1/L5 +
    Galileo E1/E5a). Most 2019+ flagships (Pixel, Samsung, Xiaomi, Motorola, OnePlus) report it.
    Source: https://barbeau.medium.com/tl-dr-dual-frequency-gnss-on-android-table-of-devices-9be4bbb83a7b
- **The app does not need to request anything special** to receive dual-frequency observations —
  if the chipset tracks L5, the extra `GnssMeasurement` entries simply appear in the same
  `GnssMeasurementsEvent` callback stream once registered
  (`LocationManager.registerGnssMeasurementsCallback`). There is no dual-frequency flag on
  `LocationRequest`/`GPS_PROVIDER` fixes themselves — `Location` objects don't say which
  frequency(ies) contributed; only the raw-measurement API exposes per-frequency detail.
  L5's narrower/cleaner signal and lower multipath susceptibility improves the *chipset's own*
  internal fix (used by GPS_PROVIDER) automatically when available — no app-level fusion of L1/L5
  is realistic without reimplementing the positioning engine (see §5).

## 3. GnssStatus / GnssMeasurementsEvent for fix-quality scoring

- **`GnssStatus.Callback`** (API 24+, replaced the older `GpsStatus.Listener` used on API<24)
  gives, per satellite in view: `getCn0DbHz(i)`, `getElevationDegrees(i)`, `getAzimuthDegrees(i)`,
  `usedInFix(i)`, `getConstellationType(i)`, `hasEphemerisData(i)`, `hasAlmanacData(i)`.
  Source: https://github.com/aosp-mirror/platform_frameworks_base/blob/master/location/java/android/location/GnssStatus.java
  - Practical scoring heuristic (used by tools like GPSTest): count `usedInFix()` satellites,
    weight by `Cn0DbHz` (typical open-sky values 30-45 dB-Hz; <20 dB-Hz = weak/urban-canyon/NLOS),
    and require satellites across multiple constellations/elevation angles for good geometry.
- **`GnssMeasurementsEvent.Callback`** (API 24+ raw measurements) gives per-measurement:
  `getCn0DbHz()`, `getAutomaticGainControlLevelDb()` (`AgcDb`), `getMultipathIndicator()`
  (`MULTIPATH_INDICATOR_PRESENT` / `_NOT_PRESENT` / `_UNKNOWN` — only reliable on strong signals),
  `getAccumulatedDeltaRangeState()` (carrier-phase/ADR validity bitmask — useful to detect cycle
  slips), and on Android 11+ `getBasebandCn0DbHz()`.
  Source: https://github.com/barbeau/gpstest/blob/master/LOGGING.md
  This is the right layer to build a per-fix quality score (reject fixes when few satellites are
  `usedInFix`, low average Cn0, or `MULTIPATH_INDICATOR_PRESENT` dominates) — but it is
  significantly more implementation effort than filtering on `Location.accuracy`.
- **HDOP/PDOP/VDOP**: **not exposed as a first-class Android API field.** Neither `GnssStatus`
  nor `Location.getExtras()` (for `GPS_PROVIDER`) carries DOP values directly. The only way to get
  HDOP/PDOP/VDOP on Android is to **parse NMEA sentences** via
  `LocationManager.addNmeaListener(OnNmeaMessageListener)` (API 24+, the callback form; the older
  `addNmeaListener(GpsStatus.NmeaListener)` is deprecated since API 24 too) and read the **GSA**
  sentence's HDOP/PDOP/VDOP fields directly, or GGA's HDOP field. This is a **valid approach on
  Android 10+**: `OnNmeaMessageListener.onNmeaMessage(String message, long timestamp)` fires raw
  NMEA-0183 strings whenever `GPS_PROVIDER` (or the GNSS HAL) emits them — device/vendor dependent
  whether GSA is actually emitted (some chipsets only emit GGA+RMC+GSV). Must be treated as
  best-effort, not guaranteed present on all OEMs.
  Sources: NMEA background — https://medium.com/@vahitdurmuss/how-to-listen-to-nmea-messages-and-convert-them-meaningful-values-in-android-1-3b5e4ad2f470 ;
  API — https://developer.android.com/reference/android/location/LocationManager#addNmeaListener(android.location.OnNmeaMessageListener)

## 4. Location quality fields, timestamps, MSL altitude

- `Location.hasSpeedAccuracy()` / `getSpeedAccuracyMetersPerSecond()` (API 26+): 68th-percentile
  uncertainty; often *more* accurate than differencing sequential fixes because it derives from
  Doppler measurements at the GNSS chip level — worth trusting over your own speed-from-positions
  computation when present.
- `Location.hasBearingAccuracy()` / `getBearingAccuracyDegrees()` (API 26+),
  `Location.hasVerticalAccuracy()` / `getVerticalAccuracyMeters()` (API 26+): same family, use as
  additional fix-quality signals.
- **Timestamps — trust `elapsedRealtimeNanos`, not `getTime()`.** `Location.getTime()` is
  wall-clock (`System.currentTimeMillis()` basis) — subject to NTP/user clock changes, DST, clock
  skew, and can even jump backward. `Location.getElapsedRealtimeNanos()` (API 17+) is monotonic,
  based on `SystemClock.elapsedRealtimeNanos()` (survives sleep, not user-settable), and is the
  field Android's own docs recommend for computing intervals/durations between fixes and for
  ordering fixes. `getElapsedRealtimeUncertaintyNanos()` (API 33+, guarded by
  `hasElapsedRealtimeUncertaintyNanos()`) quantifies the confidence in that monotonic timestamp
  itself — useful to discard fixes whose very timing is uncertain (e.g. after certain batched/HAL
  edge cases).
- **Android 14 MSL altitude**: `Location.hasMslAltitude()` / `getMslAltitudeMeters()` /
  `getMslAltitudeAccuracyMeters()` are new in **API 34**. The conversion itself
  (WGS84-ellipsoid-height -> mean-sea-level) is performed **on-device, offline**, by
  `android.location.altitude.AltitudeConverter` (platform, API 34) or its backport
  `androidx.core.location.altitude.AltitudeConverterCompat` (works down to lower minSdk via
  AndroidX) — both use a **bundled/downloadable geoid offline dataset**, not a network call; the
  androidx compat variant documents an on-first-use expansion of a bundled data file (still local,
  no network egress). Given minSdk 29, the AndroidX `AltitudeConverterCompat` is the only path
  that reaches devices below API 34, and it is offline-safe under the app's no-network guardrail.
  Sources: https://developer.android.com/reference/android/location/altitude/AltitudeConverter ,
  https://developer.android.com/reference/androidx/core/location/altitude/AltitudeConverterCompat

## 5. Offline PPP/RTK-like techniques — realistic ceiling without network corrections

- Real-time RTK/PPP on Android **requires correction streams** (NTRIP/CORS or a base station) to
  reach centimeter accuracy — explicitly out of scope here per the no-network constraint. Without
  corrections, achievable accuracy from raw measurements alone is **standalone SPP (Standard
  Point Positioning)**, i.e. still meter-level, not centimeter/decimeter.
  Source: https://open-receiver.com/blogs/android-raw-gnss-measurements-rtk/
- What *is* achievable offline and on-device:
  - **Doppler smoothing / carrier-phase smoothing of pseudoranges** (classic "Hatch filter"
    technique): uses `GnssMeasurement.getAccumulatedDeltaRange()` (carrier phase) or Doppler
    (`getPseudorangeRateMetersPerSecond()`) to smooth the noisier pseudorange over time, reducing
    fix jitter without needing corrections. This is roughly what Google's own **"Weighted Least
    Squares" (WLS)** computation in the reference **GnssLogger** app demonstrates (open source,
    Google) — it recomputes a position from raw pseudoranges as an alternative to the chipset's
    own fix, primarily for research/comparison rather than production use.
    Source: https://play.google.com/store/apps/details?id=com.google.android.apps.location.gps.gnsslogger
  - Carrier-phase (ADR) support is **optional and chipset-dependent** (inconsistent on many
    Snapdragon devices) — must be runtime-detected via `getAccumulatedDeltaRangeState()`, never
    assumed.
  - Open-source libraries that do pseudorange-based positioning on-device: **RTKLIB** (C, the
    reference GNSS positioning toolkit, has an Android raw-measurement bridge used in several
    research apps) and **goGPS** (Java, academic). Both are heavyweight to integrate and mainly
    designed for post-processing / RTK-with-corrections workflows, not a lightweight always-on
    track recorder. **myGNSS** is a more recent open-source Android app doing real-time
    SPP/RTK positioning from raw measurements (RTK branch needs corrections).
    Sources: https://open-receiver.com/blogs/android-raw-gnss-measurements-rtk/ ,
    https://www.sciencedirect.com/science/article/pii/S2352711025002924
  - **Realistic assessment for this app**: implementing a from-scratch WLS/Doppler-smoothing
    positioning engine is a multi-week research-grade undertaking with a payoff that is unlikely
    to beat the chipset's own internal fix (which already does its own smoothing/Kalman filtering
    at the HAL level) for the accuracy delta gained. **The pragmatic ceiling without network
    corrections is: (a) get GPS_PROVIDER's own best fix, (b) disable duty-cycling so the chipset
    keeps continuous carrier lock (§6), (c) post-filter fixes by GnssStatus/GnssMeasurement
    quality (§3), (d) apply your own lightweight smoothing (e.g. simple Kalman on
    position+speed, as OsmAnd does — §7) — not raw pseudorange PPP.**

## 6. Power/OS pitfalls that silently degrade accuracy

- **GNSS duty-cycling**: to save battery, most chipsets power the GNSS radio on/off in bursts
  when the requested interval is low-frequency or under `PRIORITY_BALANCED_POWER_ACCURACY`; this
  breaks continuous carrier-phase lock (destroys ADR continuity → cycle slips) and can degrade
  fixes to the point that raw-measurement-based techniques become useless. Since **Android 9**
  there's a developer option **"Force full GNSS measurements"** that disables duty-cycling
  system-wide — but this is a **user-toggled Developer Options setting, not something an app can
  set programmatically**; an app can only *detect* it via
  `GnssCapabilities.hasLowPowerMode()` /  the chipset's reported low-power-mode bit, not force it.
  Real-world reports: turning it on can improve accuracy to the 1-2 m range vs default duty-cycled
  behavior, at a real, measurable battery cost.
  Sources: https://barbeau.medium.com/gnss-interrupted-the-hidden-android-setting-you-need-to-know-d812d28a3821 ,
  https://groups.google.com/g/gpstest_android/c/UDVDd1ctX1Q
  - **What the app *can* control**: requesting updates at **1 Hz via `GPS_PROVIDER`
    (minTime=1000ms) is the sweet spot** most chipsets keep in full/near-full tracking mode for;
    faster than 1 Hz or requests with large `setMaxUpdateDelayMillis` batching windows push the
    chipset toward power-saving duty cycles. `setMaxUpdateDelayMillis(0)` (already used by
    PersonalTrack) correctly disables FLP-side batching — but with FLP itself removed in favor of
    GPS_PROVIDER (§1), this parameter becomes moot; `LocationManager.requestLocationUpdates` has
    no batching parameter to fight in the first place.
- **Doze / App Standby**: irrelevant while a **foreground service** is active — which the app
  already needs to run continuous recording. Confirm the foreground service continues to declare
  `android:foregroundServiceType="location"` (mandatory on **Android 14 / API 34**, with the
  matching `FOREGROUND_SERVICE_LOCATION` manifest permission) or the OS will kill/restrict
  location callbacks in the background.
  Source: https://developer.android.com/about/versions/14/changes/fgs-types-required
- **Android 12 "approximate location" toggle**: since **API 31**, requesting only
  `ACCESS_FINE_LOCATION` is silently downgraded/ignored on some Android 12 builds; the app must
  request **both** `ACCESS_FINE_LOCATION` and `ACCESS_COARSE_LOCATION` in the same runtime
  request, and should verify the user granted *Precise* (not *Approximate*) via
  `ContextCompat.checkSelfPermission(ACCESS_FINE_LOCATION)` post-grant — approximate-only access
  caps accuracy at ~city-block level regardless of provider/API choices above.
  Source: https://developer.android.com/training/location/permissions
- **"Google Location Accuracy" (Wi-Fi/Bluetooth scanning) setting**: a *system* setting (Settings
  > Location > Location Services > Google Location Accuracy, naming varies by OEM/Android
  version) that lets the OS scan Wi-Fi/BT even with GPS off, feeding FLP's network blend — not
  relevant once the app bypasses FLP for `GPS_PROVIDER`, since GPS_PROVIDER fixes are chipset-only
  regardless of this toggle.
- **`HIGH_SAMPLING_RATE_SENSORS`** (API 31+, normal permission, no runtime prompt): only relevant
  if the app also samples raw accelerometer/gyro/magnetometer above ~200 Hz (e.g. for
  sensor-fusion dead-reckoning between GNSS fixes) — not needed for GNSS-only recording, but would
  be required if the app later adds IMU-based path-smoothing between low-rate fixes.
  Source: https://developer.android.com/develop/sensors-and-location/sensors/sensors_overview
- **Battery Saver**: known to throttle or suspend GNSS wake locks system-wide; no app-level
  override exists (short of prompting the user to disable it during a recording session), worth
  a warning banner in-app when detected via `PowerManager.isPowerSaveMode()`.

## 7. What comparable/open-source apps actually do

| App | Provider | Interval / filtering | Source |
|---|---|---|---|
| **GPSLogger for Android** (mendhak) | `LocationManager.GPS_PROVIDER` directly (also runs `NETWORK_PROVIDER` and `PASSIVE_PROVIDER` in parallel for fallback/other use cases) | `requestLocationUpdates(GPS_PROVIDER, 1000, 0, listener)` — 1 Hz, 0 m distance filter; app-level time-based dedupe against `MinimumLoggingInterval`, plus stale-fix rejection (`loc.getTime() <= previous.getTime()`); **no explicit `Location.accuracy` threshold filtering** found in the reviewed excerpt. | https://github.com/mendhak/gpslogger/blob/master/gpslogger/src/main/java/com/mendhak/gpslogger/GpsLoggingService.java |
| **GPSLogger (BasicAirData)** | `LocationManager` directly (not FLP) | Configurable interval/distance prefs (`prefGPSupdatefrequency` default 1000ms); tracks `numberOfSatellitesUsedInFix` and a "stabilizer" that requires several consecutive samples (`numberOfStabilizationSamples = 3`) before accepting a fix as stable — i.e. **quality gating via satellite count + consecutive-sample stabilization**, using both `GnssStatus.Callback` (API 24+) and the legacy `GpsStatus.Listener` for older devices. | https://github.com/BasicAirData/GPSLogger/blob/master/app/src/main/java/eu/basicairdata/graziano/gpslogger/GPSApplication.java |
| **OsmAnd** | Uses platform `LocationManager`/providers with its own post-processing | Applies a simple **Kalman filter** on the position stream (`USE_KALMAN_FILTER = true`, `KALMAN_COEFFICIENT = 0.04f`) to smooth jitter — a lightweight, cheap technique worth replicating rather than a full PPP engine. | https://github.com/osmandapp/OsmAnd/blob/master/OsmAnd/src/net/osmand/plus/OsmAndLocationProvider.java |
| **OpenTracks** | Historically `LocationManager`, migrated over versions; repo moved to Codeberg (GitHub archived Aug 2025) | Not confirmed in this pass (GitHub archive blocked scripted access) — recommend a follow-up direct read at https://codeberg.org/OpenTracksApp/OpenTracks if exact constants are needed. | https://codeberg.org/OpenTracksApp/OpenTracks |
| **Strava / Komoot / Locus Map** | Closed-source; public statements only | Strava is known to apply an undisclosed **post-recording smoothing** pass (visible in the discrepancy between "raw" and "corrected" elevation/track data after upload) — not useful as an on-device recording-time technique, only as evidence that even market leaders lean on post-hoc smoothing rather than exotic real-time positioning. | general web consensus, no single authoritative doc found |

General-purpose GNSS logging tools (**GPSTest**, **Google's GnssLogger**) are not track recorders
per se but are the reference implementations for reading `GnssStatus`/`GnssMeasurementsEvent`
correctly — worth reading their source for the exact API sequencing
(https://github.com/barbeau/gpstest).

---

## Ranked recommendations for PersonalTrack

1. **Switch from FusedLocationProviderClient to `LocationManager.GPS_PROVIDER`.**
   Expected gain: removes Wi-Fi/cell blending and FLP's undocumented internal smoothing/snapping;
   makes every fix traceable to the GNSS chip only. Risk: loses FLP's low-effort passive/battery
   optimizations and its cross-provider fallback (acceptable trade for a dedicated recorder);
   requires re-plumbing existing `LocationRequest`/`FusedLocationProviderClient` call sites in
   `recording/`. API: available since API 1, no minSdk concern.
   Effort: medium (touches the core recording pipeline).

2. **Request 1 Hz (`requestLocationUpdates(GPS_PROVIDER, 1000, 0f, listener)`), never faster.**
   Expected gain: 1 Hz is the interval most chipsets keep in continuous/near-continuous tracking
   mode without duty-cycling kicking in; going below 1 s risks the chipset throttling anyway
   (chipset-dependent, undocumented threshold) for no measured accuracy benefit. Matches both
   reference OSS loggers (§7). Risk: none, this is what the app effectively already targets via
   its interval config — just move the same interval to GPS_PROVIDER.

3. **Layer `GnssStatus.Callback` (API 24+) fix-quality scoring on top of `Location.accuracy`.**
   Reject/deprioritize fixes when `usedInFix` satellite count is low or the multi-constellation
   average `Cn0DbHz` is weak (<~20-25 dB-Hz), in addition to the existing `Location.accuracy`
   threshold — catches urban-canyon/multipath cases that a pure accuracy-radius filter misses.
   Expected gain: fewer bad "jump" points in dense urban/forest cover, without needing raw
   pseudorange math. Risk: low; adds a callback and a small scoring function. API: 24+ (well
   under minSdk 29).

4. **Prefer `elapsedRealtimeNanos` over `getTime()` for all interval/gap/duration logic.**
   Correctness fix, not accuracy per se: `getTime()` can jump on clock changes; monotonic
   `elapsedRealtimeNanos` (API 17+) is what Android's own docs recommend for this. Check
   `hasElapsedRealtimeUncertaintyNanos()`/`getElapsedRealtimeUncertaintyNanos()` (API 33+) to
   discard fixes whose own timing is uncertain, if not already done. Effort: trivial if
   `Location.accuracy`-based filtering already reads these fields; otherwise a small refactor.

5. **Add Android 14 MSL altitude via `androidx.core.location.altitude.AltitudeConverterCompat`.**
   Offline, on-device geoid conversion, no network egress (compatible with the app's absolute
   network guardrail) — improves altitude semantics (many users expect sea-level elevation, not
   ellipsoidal height) independent of horizontal accuracy. Available down through AndroidX
   regardless of minSdk 29. Effort: low; purely additive/display-layer.

6. **Detect (don't attempt to force) GNSS duty-cycling and low-power mode via
   `GnssCapabilities.hasLowPowerMode()`**, and surface a one-time settings hint pointing the user
   to Developer Options > "Force full GNSS measurements" for users who want maximum precision at
   a battery cost — the app **cannot** set this programmatically (Android exposes no public API
   to toggle it), so this is a documentation/UX recommendation, not code. Expected gain for users
   who enable it: reported improvement to ~1-2 m accuracy on affected chipsets. Risk: battery
   drain — must be opt-in and clearly labeled.

7. **Do not build a custom pseudorange/PPP positioning engine.** Given the no-network-corrections
   constraint, the realistic ceiling is standalone SPP — no better, and likely worse (reimplementing
   a Kalman/WLS solver rarely beats a modern chipset's own HAL-level fix), than trusting
   `GPS_PROVIDER`'s native fix plus the quality-scoring in (3). If a future iteration wants
   smoothing, replicate OsmAnd's cheap approach — a simple Kalman filter on position+speed
   (`KALMAN_COEFFICIENT`-style single-parameter filter) — rather than raw-measurement PPP/RTK
   libraries (RTKLIB/goGPS), which are heavyweight and designed for correction-stream workflows
   this app explicitly cannot use.

8. **Verify manifest compliance for Android 14 foreground service requirements**
   (`android:foregroundServiceType="location"` + `FOREGROUND_SERVICE_LOCATION` permission) if not
   already present — not an accuracy lever per se, but a prerequisite: without it, Android 14+
   devices (targetSdk 35 makes this mandatory) will not sustain the background GNSS callbacks
   needed for any of the above to matter during real recording sessions.

9. **Confirm the permission request always bundles `ACCESS_COARSE_LOCATION` with
   `ACCESS_FINE_LOCATION`** and that the app checks for granted *Precise* location post-permission
   (Android 12+ "approximate location" toggle) — a user who granted only Approximate silently
   caps every technique above at city-block accuracy regardless of provider/API choices.

### Not recommended / low payoff
- NMEA GGA/GSA parsing for HDOP/PDOP (§3): valid on Android 10+ via
  `OnNmeaMessageListener`, but OEM-inconsistent emission of GSA sentences makes this fragile as a
  primary signal; treat as a supplementary/debug-only data point, not a filtering gate.
- Custom Doppler/carrier-phase smoothing (§5): real technique, but a multi-week research
  investment for likely marginal gain over the chipset's own fix once duty-cycling is addressed —
  deprioritize unless (6)'s "Force full GNSS measurements" hint proves insufficient for target
  users.
