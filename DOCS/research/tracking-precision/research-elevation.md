# Elevation accuracy research for PersonalTrack (GPS + barometer + DEM + geoid)

> Agent research snapshot, 2026-09-09 -- not maintained documentation. Source for AGENTS/adr/0005-tracking-precision-pipeline.md; on divergence, the code and AGENTS/ win. See README.md in this folder for the synthesis.


Date: 2026-09-09. Research only, no code changed.

## 1. GPS altitude, ellipsoid vs geoid, Android MSL API, offline geoid grids

**Android `Location.altitude` semantics.** For the GPS/GNSS provider, `Location.altitude` is
height in meters above the **WGS84 reference ellipsoid**, not above mean sea level (MSL). This is
the standard GNSS chipset output (raw pseudorange solution is ellipsoidal). Source:
[Location API discussion, xamarin/Essentials #1177](https://github.com/xamarin/Essentials/issues/1177),
[googlemaps/android-maps-utils #704](https://github.com/googlemaps/android-maps-utils/issues/704).

**Geoid offset (N = ellipsoid height − MSL height) in France/Europe.** Confirmed real-world
NMEA capture from the UK (Lake District, ~54.6°N): `$GNGGA` sentence shows MSL altitude 89.2 m and
geoidal separation +49.6 m
([jwhitham.org, "Understanding GPS Elevation and Geoidal Separation"](https://www.jwhitham.org/2025/07/gps-elevation.html)).
France (42–51°N) sits in the same EGM96/EGM2008 geoid trough as the UK/Western Europe; published
global EGM96 undulation maps put continental France consistently in the **+45 to +50 m** band
(N is *positive*, i.e. the ellipsoid is *above* MSL there — the geoid dips below the ellipsoid).
Global EGM96 range is −105 m to +85 m
([NGS EGM96 evaluation](https://www.ngs.noaa.gov/PUBS_LIB/egm96.html)). Practical takeaway: a raw
`Location.altitude` reading in France will read **~45-50 m too high** versus the MSL altitude a
user expects to see on a topo map, on top of GPS's own vertical noise. This is a constant bias,
easily correctable, and should not be confused with genuine GPS noise.

**Android 14 MSL altitude API** (`Location.hasMslAltitude()` / `getMslAltitudeMeters()` /
`getMslAltitudeAccuracyMeters()`, framework class `android.location.altitude.AltitudeConverter`,
androidx compat class `androidx.core.location.altitude.AltitudeConverterCompat` in the
`androidx.core:core-location-altitude` artifact):
- Purpose: convert `Location.altitude` (WGS84 ellipsoid) to MSL by adding the local geoid
  undulation, entirely **on-device / offline** — no network call.
- Mechanism (confirmed from AOSP source): the framework ships a **pre-baked, tiled geoid height
  map embedded in the OS image** — `frameworks/base/core/res/geoid_height_map_assets/tile-N.textpb`,
  each tile stored as a small JPEG- and PNG-encoded raster (i.e. same idea as encoding a
  height field into RGB channels, analogous to Terrarium). Confirmed files:
  [`tile-7.textpb`](https://android.googlesource.com/platform/frameworks/base/+/android-14.0.0_r2/core/res/geoid_height_map_assets/tile-7.textpb),
  [`tile-9.textpb`](https://android.googlesource.com/platform/frameworks/base/+/aml_art_341110110/core/res/geoid_height_map_assets/tile-9.textpb).
  This is almost certainly a coarse, low-resolution global grid (EGM2008-derived, down-sampled —
  full EGM2008 1'×1' grid is ~150 MB, far too large to ship in the OS, so Android's own grid is a
  reduced-resolution derivative — exact resolution/degree-order not published in any accessible
  doc).
- Availability: API 34+ natively; `AltitudeConverterCompat` in `androidx.core:core-location-altitude`
  back-ports it to older API levels ***only as a compatibility shim*** — it does not embed its own
  independent copy of the grid data; it wraps the same underlying computation and, per the
  androidx `LocationCompat.hasMslAltitude()` source description, falls back to checking an
  `EXTRA_MSL_ALTITUDE` bundle extra on API < 34 rather than doing real conversion itself. In
  practice, on minSdk 29 devices without the API-34 platform component, this compat path is
  **not guaranteed to produce a real MSL value** — it is a forward-compat shim for reading
  extras, not a full independent offline-geoid implementation for old OS versions. **Do not rely
  on it below API 34.**
- Real-world reliability, even on Android 14+: at least one documented case where
  `getMslAltitudeMeters()` returns "not available" on a real device
  ([jwhitham.org](https://www.jwhitham.org/2025/07/gps-elevation.html), and corroborated by a
  search hit on device-dependent unavailability). Treat as **best-effort, not guaranteed** even
  when `minSdk`/device qualify.
- **Recommendation implication**: because minSdk is 29 and the API is unreliable even where
  available, the MSL API is not a solid foundation to build the whole feature on. It's usable as
  a *free, zero-cost opportunistic correction* on API 34+ devices where it works, but the app
  needs its own EGM constant-offset or DEM-based correction as the real, always-available path.

**Offline EGM96/EGM2008 implementations usable from Kotlin/JVM:**
- [`barbeau/earth-gravitational-model`](https://github.com/barbeau/earth-gravitational-model) —
  lightweight Java port of GeoTools' `EarthGravitationalModel`, ships a bundled `egm180.nor`
  coefficient file (an EGM84/180-degree-order variant, not the full EGM2008 grid), JDK 8+,
  **license: LGPL** (inherited from GeoTools — copyleft, LGPL is generally fine to depend on as a
  dynamically-linked library from an Apache/MIT app, but must be checked against the project's own
  licensing policy since it changes the dependency graph's license mix). Usage:
  `new EarthGravitationalModel().load("/egm180.nor"); gh.heightOffset(lon, lat, altitudeWgs84)`.
  This gives sub-meter accuracy without any grid file size issue (spherical-harmonic evaluation,
  not a big lookup grid) but the coefficient count trades CPU for size — 180×180 is cheap
  (single-digit ms per point on a phone) and accurate to roughly ±1 m in most of Europe (EGM96
  undulation error is quoted at ±0.5-1.0 m worldwide by NOAA).
- [`Geo-Linux-Calculations/egm96`](https://github.com/Geo-Linux-Calculations/egm96) — C++, would
  need a JNI wrapper, not directly usable from Kotlin without porting; **lower priority** than the
  Java port above for this project (avoid adding a native toolchain to a Compose app for a
  constant-ish offset problem).
- Simpler alternative recommended for this app given its accuracy needs: **do not implement a
  degree-180 spherical harmonic model at all.** A single hardcoded regional geoid offset lookup
  (a small pre-computed France-bounding-box grid, e.g. 1°×1° cells from an EGM2008 table, a few
  hundred floats bundled as a resource) is enough — the app is scoped to France/Europe per the
  DEM coverage already downloaded, and geoid undulation varies smoothly over ~tens of km, so a
  coarse local lookup table (bilinear-interpolated, exactly like the DEM sampling already done for
  Terrarium tiles) achieves <0.5 m error there for near-zero engineering cost, reusing the
  bilinear-sampling code that will already exist for DEM correction (§3). This avoids the LGPL
  dependency question entirely.

## 2. Barometric altimeter fusion

**API surface**: `Sensor.TYPE_PRESSURE` reports hPa; `SensorManager.getAltitude(float p0, float p)`
converts pressure to altitude using the international barometric formula (with p0 = reference
pressure at the altitude origin, typically `SensorManager.PRESSURE_STANDARD_ATMOSPHERE` = 1013.25
hPa when no absolute reference is known).

**What real production apps actually do (verified from OpenTracks source, GPL/Apache2, Java,
directly comparable Android app)** — this is the strongest concrete precedent found, fetched
directly from `OpenTracksApp/OpenTracks` (GitHub, Apache-2.0):

- `sensors/driver/BarometerInternal.java`: registers `TYPE_PRESSURE` at
  `SAMPLING_PERIOD = 5 seconds` (`TimeUnit.SECONDS.toMicros(5)`), i.e. a *slow* sample rate — no
  need for high-frequency IMU-grade sampling for hiking/cycling gain tracking.
- `sensors/PressureSensorUtils.java` — the actual fusion/smoothing algorithm, reproduced verbatim
  (constants: `ALTITUDE_CHANGE_DIFF_M = 3.0f`, `EXPONENTIAL_SMOOTHING = 0.3f`):
  ```java
  // exponential smoothing of the raw pressure signal
  nextValue = 0.3 * currentRaw + 0.7 * lastSeenValue;

  // convert smoothed pressure to relative altitude (p0 = standard atmosphere, i.e. purely
  // relative — no absolute GPS/DEM calibration needed since only *cumulative* gain/loss matters)
  lastAlt_m    = SensorManager.getAltitude(p0, lastAcceptedPressure);
  currentAlt_m = SensorManager.getAltitude(p0, nextValue);
  delta = currentAlt_m - lastAlt_m;

  // hysteresis: ignore anything under 3 m, and even when accepted, clamp the accepted delta to
  // exactly +/-3 m (not the raw delta) — the "lastAccepted" pressure is back-computed from the
  // clamped altitude via the barometric formula, so noise below 3 m never accumulates rounding
  // error into the running total.
  if (abs(delta) < 3.0) return null; // no accepted change
  accepted_delta = sign(delta) * 3.0;
  ```
  Gain/loss are accumulated separately (`AggregatorBarometer`): `gain += max(delta,0)`,
  `loss += max(-delta,0)`. **Barometric pressure formula used for the inverse
  (altitude→pressure) step**: the international barometric height formula
  `p(h) = p0 * (1 - 0.0065·h / 288.15)^5.255` (from the German Wikipedia article they cite),
  i.e. matches ICAO standard atmosphere lapse rate 6.5 K/km, T0 = 288.15 K.
- **Key architectural finding**: OpenTracks does **not** fuse GPS and barometer with a Kalman
  filter. It treats them as **mutually exclusive alternative sources** selected by the user
  (barometer if present and selected, else GPS-derived elevation) — confirmed by an open feature
  request asking for GPS-elevation fallback
  ([issue #1570](https://github.com/OpenTracksApp/OpenTracks/issues/1570),
  [issue #619](https://github.com/OpenTracksApp/OpenTracks/issues/619)). Because only *relative*
  gain/loss is computed, no absolute calibration against GPS/DEM is even needed — this
  drastically simplifies the "fusion" problem for the ascent/descent use case specifically (as
  opposed to the absolute per-point altitude / elevation-profile use case, which does need an
  absolute reference).

**Kalman/complementary filter for *absolute* altitude (needed for the elevation profile, not just
totals)**: [`rblilja/AltitudeKF`](https://github.com/rblilja/AltitudeKF) — 2-state (altitude,
vertical velocity) linear KF: propagate with accelerometer (vertical accel minus g) as the process
model, update with barometer/GPS altitude as measurement; tuning constants `Q_ACCEL` and `R_PT`
around 0.1 as a starting point; pre-low-pass the accelerometer to avoid inflating the measurement
band with vibration noise, rather than trying to tune covariance around it. For a foreground
GPS-track recorder that's not doing dead-reckoning, a simpler **complementary filter** is more
appropriate than a full 2-state accel-driven KF (no need to model vertical velocity from
accelerometer noise): treat barometer as a high-pass/short-term-trusted relative signal and
GPS/DEM as a low-pass/long-term-trusted absolute anchor.

**Garmin's approach** (for calibration precedent): GPS-based **auto-calibration** of the
barometric altimeter at the start of an activity (device continuously nudges the barometric
baseline using GPS fixes), manual calibration against known elevation, or calibration against a
built-in DEM; passive drift-settling by leaving the unit stationary with sky view for 30+ minutes.
Source: [Garmin support](https://support.garmin.com/en-US/?faq=FhOYuggxmV6Atph276U4h8),
[owner's manuals](https://www8.garmin.com/manuals/webhelp/GUID-676967A0-1B23-4384-9BC9-76F3D643F1C8/EN-US/GUID-BC734846-01A7-4F33-86D4-DFBDBC06CDB4.html).

**Sensor characteristics / pitfalls**:
- Relative resolution excellent: 0.01–0.1 hPa ≈ few tens of cm of altitude change detectable.
- Absolute accuracy poor without calibration: typical uncalibrated offset ±1 hPa or more (≈ ±8 m).
- **Weather drift**: passing weather systems change local sea-level pressure by up to a few hPa
  over hours (≈ tens of meters over the course of a long hike if never recalibrated) — this is why
  a *slow* GPS/DEM recalibration is needed even when the barometer is the primary short-term
  signal.
- **Pockets / bags / car windows / HVAC**: sealed or semi-sealed enclosures create local pressure
  offsets independent of true altitude (a phone in a tight pocket, a car cabin with A/C, a closed
  door) — produces spurious spikes uncorrelated with GPS movement; a barometer-vs-GPS/DEM
  cross-check (large disagreement over a short window with no elevation change per GPS) is the
  standard tell.
- **Indoors**: HVAC systems actively control pressure differentials — barometric altitude is
  unusable indoors; not directly relevant to an outdoor GPS tracker but relevant if recording
  starts inside a building/car before the user steps outside.

**Practical fusion algorithm recommended for this app** (see pseudocode in the final section) —
combine OpenTracks' proven pattern (fast relative barometer deltas with hysteresis) with a slow
absolute recalibration anchor from DEM (not GPS raw altitude, since DEM is much less noisy — see
§3), i.e.: **barometer drives the shape of the profile (fast, relative, low-noise), DEM anchors
its absolute level (slow, ~every N seconds or every M meters of horizontal travel, low weight
per-update to avoid injecting DEM resolution artifacts as step-jumps)**.

## 3. DEM-based elevation correction ("Strava Elevation correction" style)

**What Strava does** (from Strava's own help center,
[Elevation for Your Activity](https://support.strava.com/hc/en-us/articles/216919447-Elevation-for-Your-Activity),
[Elevation FAQs](https://support.strava.com/hc/en-us/articles/115001294564-Elevation-Elevation-FAQs)):
- If the recording device had a barometric altimeter, Strava uses **the recorded barometric data
  as-is** (lightly smoothed, outlier-removed) — it does *not* override good barometric data with
  DEM.
- If GPS-only (phone with no barometer, or barometer data missing), Strava looks up elevation from
  its own **crowd-sourced "elevation basemap"** (built by snapping millions of barometric-recorded
  activities to the map, essentially a community DEM more accurate than open DEMs on
  well-traveled trails/roads) with a path-matching step (snap GPS trace to the most likely trail,
  not literal lat/lon, to survive GPS horizontal drift), falling back to public DEM databases
  where their basemap has no coverage.
- Smoothing/threshold specifics: **>10 m sustained climbing required to count towards gain/loss
  for GPS-derived (non-barometric) elevation; only >2 m required when the source has strong
  barometric data** — i.e. Strava trusts barometric noise floor to be ~5x lower than GPS-derived
  noise floor, and sizes its hysteresis threshold accordingly.

**Terrarium DEM decoding** (already in use in this app for the 3D hillshade, AWS
`elevation-tiles-prod`, confirmed format):
```
height_meters = (R * 256 + G + B / 256) - 32768
```
R/G channels carry the 16-bit integer meters part, B carries an 8-bit (1/256 m) fractional part;
the -32768 offset lets the format represent below-sea-level terrain without negative pixel values.
Source/blog cross-reference:
[Mapzen terrarium blog](https://www.mapzen.com/blog/terrain-tile-service/),
[mapzen/terrarium repo](https://github.com/mapzen/terrarium),
tile URL pattern `https://s3.amazonaws.com/elevation-tiles-prod/terrarium/{z}/{x}/{y}.png`
(already the exact source this app uses).

**Bilinear sampling from a tile** (standard technique, same idea Strava/gpsvisualizer/gpx-studio
type tools use to turn a discrete raster into a continuous elevation function along a GPS track):
1. Project the point's lon/lat to the tile's pixel space at the chosen zoom (Web Mercator, same
   math already used for the 3D hillshade tile addressing).
2. Let `(px, py)` be the fractional pixel coordinate; take the 4 neighboring texels
   `(x0,y0),(x0+1,y0),(x0,y0+1),(x0+1,y0+1)`, decode each with the Terrarium formula above, and
   bilinearly interpolate:
   ```
   fx = px - floor(px); fy = py - floor(py)
   top    = h(x0,y0)   * (1-fx) + h(x0+1,y0)   * fx
   bottom = h(x0,y0+1) * (1-fx) + h(x0+1,y0+1) * fx
   h = top * (1-fy) + bottom * fy
   ```
3. Handle tile-edge crossings (fetch/keep the neighboring tile cached, or clamp to edge texel —
   clamping is simplest and the error at a tile edge is bounded by one DEM cell, ~30 m horizontally
   ≈ negligible vertical error on typical terrain slope).

**When DEM beats raw GPS altitude**: essentially always for absolute level and long-run
consistency — DEM has no drift, no multipath vertical bias, and (at 30 m resolution) is generally
smoother and closer to ground truth than a single noisy GPS fix, *except*:
- **Bridges/viaducts/tunnels/overpasses**: DEM represents the *ground* surface, not the bridge deck
  — a track crossing a viaduct will be pulled down to valley-floor elevation if naively DEM-snapped,
  which is *wrong* (a real, well-known Strava/Komoot correction failure mode). Requires either
  ignoring DEM correction on isolated large disagreements (some threshold, e.g. >20-30 m
  disagreement with barometer/GPS trend combined with high speed indicating a road/bridge) or not
  correcting at all when the disagreement is large and the barometer/GPS agree with each other.
- **Tunnels**: no GPS fix at all during the tunnel (already outside DEM scope — this is a GPS
  availability problem, not a DEM one).
- **Dense forest canopy**: SRTM/Copernicus/Terrarium DEMs are largely **DSM-like** (surface models
  that include canopy top in wooded areas, not bare-earth) — under heavy tree cover the DEM value
  can read several meters (occasionally 10-20 m in dense conifer) too high versus the actual trail
  surface. Barometric data, where available, is unaffected by canopy and is the better source here.
- **Steep terrain at 30 m resolution**: a single DEM cell straddling a cliff or ridge can average
  away real elevation changes below the ~30 m horizontal / one-cell scale (a switchback trail
  climbing 20 m within one 30 m cell is invisible to the DEM), so DEM-only reconstruction
  systematically *under-counts* total ascent/descent on very steep, tightly-switchbacked terrain
  compared to a good barometer trace. This is a structural limitation independent of the specific
  DEM (SRTM/Copernicus GLO-30/Terrarium's Mapzen synthesis are all ~30 m in Europe).

**Achievable quality**: 30 m open DEMs (SRTM/Copernicus GLO-30, and Terrarium which synthesizes
SRTM+other sources) give **vertical RMSE typically in the 3-6 m range** in moderate terrain (better
in flat/open terrain, worse in steep/forested terrain) — this is already *far* better than raw
single-epoch smartphone GPS altitude (which the literature below puts at tens of meters of error),
though somewhat worse than a well-calibrated barometer's few-meter *relative* accuracy over short
timescales.

## 4. Ascent/descent computation — the noise-inflation problem

**The problem**: naively summing `max(0, alt[i+1]-alt[i])` over noisy per-point altitude
massively over-counts total ascent (a few meters of GPS noise, summed as if it were all genuine
up-and-down movement, can double or triple the "true" total gain on a long flat/rolling track).

**Recommended mitigations, in order of what's actually used in the field**:
1. **Smoothing before differencing** — gpxpy's `calculate_uphill_downhill` (verified from source,
   `tkrajina/gpxpy`, `gpxpy/geo.py`) applies a **3-point weighted moving average**
   (`0.3*prev + 0.4*current + 0.3*next`) to the elevation series *before* computing deltas, with
   no explicit threshold beyond the smoothing itself. Simple, cheap, but a fixed 3-point window
   under-smooths high-noise GPS altitude and over-smooths on short, punchy real climbs — the
   window size should scale with sample density (time or distance based), not point count.
2. **Hysteresis threshold** — OpenTracks' barometric path uses a **fixed 3 m dead-band with
   clamped acceptance** (§2 above) — small enough to preserve short real climbs when the sensor
   truly is that clean, because barometer noise floor is sub-meter. Strava documents an explicit
   **10 m threshold for GPS-only data vs 2 m for barometric data** — i.e. the threshold itself
   should be an order of magnitude larger when the underlying signal is GPS-derived vs
   barometer-derived, because the noise floors differ by roughly that factor.
3. **Sport-specific tuning** (general industry practice, not one single documented constant):
   hiking/mountaineering tracks (slow speed, genuinely large vertical excursions, often poor sky
   view under canopy) tolerate/need a coarser threshold (5-10 m) to avoid tree-canopy multipath
   noise inflating totals; cycling on paved routes (faster, smoother real elevation profile, better
   sky view) can use a tighter threshold (2-5 m) without under-counting real climbs, especially
   once barometer/DEM correction is applied.
4. Kalman-filtered altitude (§2) is effectively a continuous, adaptive alternative to a fixed
   smoothing window + hysteresis pair — it should replace, not stack with, both once implemented
   (running deltas off KF-smoothed altitude with only a *small* residual hysteresis, e.g. 1-2 m,
   as a final noise floor sanity check).

**Reusable OSS reference implementations found**:
- `gpxpy` — `calculate_uphill_downhill` (weighted moving average, no threshold), see algorithm
  above; Python, MIT-ish (BSD-like) license, easy to port the 5-line algorithm to Kotlin directly
  rather than depending on the library.
- OpenTracks — `PressureSensorUtils` / `AggregatorBarometer` (exponential smoothing + 3 m
  hysteresis, barometer-only), Apache-2.0, `sensors/` package,
  [OpenTracksApp/OpenTracks](https://codeberg.org/OpenTracksApp/OpenTracks) (moved from GitHub to
  Codeberg; GitHub mirror is archived but its `contents` API still serves the historical source,
  used to retrieve these files for this research).

## 5. Vertical accuracy weighting

`Location.hasVerticalAccuracy()` / `Location.getVerticalAccuracyMeters()` — API 26+, "estimated
altitude accuracy... at the 68th percentile confidence level" (i.e. 1-sigma-equivalent, assuming
Gaussian error): if `altitude=150` and `verticalAccuracyMeters=20`, there's ~68% confidence the
true altitude is in [130,170]. Directly usable as the per-sample measurement-noise variance
(`R = verticalAccuracyMeters^2`) in a Kalman filter, or as an inverse-variance weight in a simple
weighted-average fusion; **fall back to a conservative fixed estimate (e.g. 15-20 m) when
`hasVerticalAccuracy()` is false**, since minSdk 29 devices/providers may not always populate it
(availability floor is API 26 but chipset/provider support of the field is not universal).

---

# Ranked recommendations

| # | Recommendation | Expected gain | Complexity | Offline | Risk | Sources |
|---|---|---|---|---|---|---|
| 1 | **Apply a France/Europe geoid offset (EGM96/2008) to convert stored `Location.altitude` (WGS84 ellipsoid) into MSL before displaying/exporting.** Bundle a small pre-computed regional undulation grid (bilinear-sampled, reusing the DEM sampling code) rather than a full spherical-harmonic model. | Removes a **constant ~45-50 m bias** immediately — the single highest-leverage, lowest-effort fix; today every altitude and every GPX export is off by this amount vs what users see on Strava/Garmin/IGN maps. | Low (a small bundled lookup table + bilinear interpolation, code you're about to write anyway for DEM sampling) | Yes, fully offline, no new dependency | Low — this is a pure, well-understood constant-per-location correction | §1: [jwhitham.org](https://www.jwhitham.org/2025/07/gps-elevation.html), [NGS EGM96](https://www.ngs.noaa.gov/PUBS_LIB/egm96.html) |
| 2 | **DEM-correct every stored point's altitude (Terrarium tiles you already download) via bilinear sampling, with a barometer/large-disagreement guard against bridges/canopy.** Use as the app's primary absolute elevation-profile source when the point falls inside a downloaded offline area; fall back to raw GPS altitude (geoid-corrected, #1) outside coverage. | Cuts per-point vertical error from GPS's tens-of-meters noise to DEM's **~3-6 m RMSE** — this is the single biggest quality jump for the elevation *profile*, matching what Strava/Komoot/gpx-studio-class tools do for GPS-only recordings. | Medium (Terrarium decode + bilinear sampling logic is new but small and testable in isolation; edge cases: bridges, canopy, tile-not-downloaded) | Yes — only for areas the user has already downloaded (matches existing offline-area model, zero new network calls) | Medium — wrong on bridges/viaducts and under dense canopy; needs the barometer or a disagreement-threshold guard (#3) to avoid silently "fixing" a bridge crossing into a valley-floor dip | §3: [Strava elevation help](https://support.strava.com/hc/en-us/articles/216919447-Elevation-for-Your-Activity), Terrarium format ([mapzen/terrarium](https://github.com/mapzen/terrarium)) |
| 3 | **Add barometer-based relative altitude tracking (`Sensor.TYPE_PRESSURE`), following OpenTracks' proven pattern: 5 s sampling, exponential smoothing (α≈0.3), 3 m hysteresis with clamped acceptance, accumulated separately for gain/loss — used to drive the *shape* of ascent/descent, slowly re-anchored to DEM (#2) for absolute level.** Gracefully degrade to DEM/GPS-only where no barometer exists. | Biggest lever specifically for **ascent/descent totals** (not just the profile) — barometer noise floor is roughly 5x lower than GPS-derived noise floor (Strava's own 2 m vs 10 m threshold choice reflects this), matching what Garmin/Strava/Komoot/OpenTracks all do when a barometer is present. | Medium-high (new sensor pipeline, smoothing/hysteresis logic, drift recalibration against DEM, weather-drift handling, pocket/HVAC spike rejection) | Yes, fully on-device | Medium — barometer coverage on Android phones is inconsistent (older/budget devices often lack `TYPE_PRESSURE`); must be additive, never a hard requirement, and validated against pockets/car-window artifacts | §2: OpenTracks source (`PressureSensorUtils.java`, `AggregatorBarometer.java`, `BarometerInternal.java`), [Garmin auto-cal](https://support.garmin.com/en-US/?faq=FhOYuggxmV6Atph276U4h8) |
| 4 | **Weight per-point altitude fusion by `Location.verticalAccuracyMeters` (API 26+) when available, conservative fixed fallback otherwise.** | Modest, incremental — improves fusion quality mainly in already-poor-signal conditions (canopy, urban canyon) where GPS vertical error spikes and the app should lean harder on DEM/barometer. | Low (a few lines wherever GPS samples are ingested/weighted) | Yes | Low | §5: [Location API vertical accuracy](https://learn.microsoft.com/en-us/dotnet/api/android.locations.location.verticalaccuracymeters) |
| 5 | **Adopt gpxpy-style 3-point (or adaptive) smoothing + a hysteresis threshold sized to the active source (≈2 m if DEM/barometer-corrected, ≈8-10 m if raw-GPS-only) for the final ascent/descent summation**, replacing any naive point-to-point delta sum. | Directly targets the "total ascent inflation" symptom named in the brief; without this, #1-#3 still leave noise-inflated totals on any residual jitter. | Low (a small, well-tested pure function — natural fit for the existing `stats/` pure-engine package) | Yes | Low | §4: gpxpy `geo.py` (`calculate_uphill_downhill`), Strava threshold documentation |
| 6 | **Opportunistically read Android 14+'s `getMslAltitudeMeters()` where available as a free cross-check / alternative geoid source, but never depend on it** (minSdk 29, and even on API 34+ devices it's been observed unavailable). | Low-to-none as a primary mechanism; small validation/cross-check value only. | Low (a guarded, best-effort read) | Yes | Low, but low value — do not architect around it | §1: AOSP `AltitudeConverter`/`AltitudeConverterCompat` docs, [jwhitham.org](https://www.jwhitham.org/2025/07/gps-elevation.html) |
| 7 (not recommended) | Full EGM2008 spherical-harmonic library (e.g. `barbeau/earth-gravitational-model`) or a full Kalman filter with accelerometer-driven vertical-velocity state (`AltitudeKF`-style) for absolute altitude. | Marginal accuracy gain over the simpler alternatives (#1's lookup table already gets <0.5 m on the geoid; a complementary filter already gets most of the KF's benefit for a non-dead-reckoning recorder). | High, and for #7a adds an **LGPL dependency** that needs a license-policy check | Yes technically, but not worth the complexity/dependency cost here | Medium — over-engineering relative to what a single-user hiking/cycling tracker needs; OpenTracks itself (a comparable, mature open-source app) does **not** do full KF fusion | §1, §2 |

---

# Recommended elevation pipeline (pseudocode)

Combines #1 (geoid), #2 (DEM), #3 (barometer), #4 (accuracy weighting), #5 (smoothing/hysteresis).
Two outputs: **per-point altitude** (for the elevation profile / GPX export) and **cumulative
ascent/descent** (for stats).

```
// ---- per-point altitude, computed as each GPS fix arrives ----
fun correctedAltitude(fix: Location, demTile: TerrariumTile?): Double {
    val rawEllipsoidAlt = fix.altitude                       // WGS84, from FusedLocationProvider
    val geoidOffset = geoidLookup.bilinearSample(fix.lat, fix.lon)   // EGM96/2008 regional grid, small bundled resource
    val gpsAltMsl = rawEllipsoidAlt - geoidOffset

    if (demTile != null) {
        val demAltMsl = demTile.bilinearSample(fix.lat, fix.lon)     // Terrarium decode + bilinear, §3
        // trust DEM strongly unless GPS/barometer disagree a lot (bridge/canopy guard)
        return if (abs(demAltMsl - gpsAltMsl) > BRIDGE_CANOPY_GUARD_M)  gpsAltMsl  // large gap: likely a
                                                                                     // bridge/tunnel/canopy edge case,
                                                                                     // fall back to GPS rather than
                                                                                     // silently snapping to ground
               else demAltMsl
    }
    return gpsAltMsl   // outside downloaded coverage: geoid-corrected GPS altitude only
}

// ---- barometer-driven relative track, running alongside, for gain/loss shape ----
class BarometerTrack {
    var lastAcceptedPressure = ...
    var lastSeenPressure = ...
    val ALPHA = 0.3f                 // OpenTracks constant
    val HYSTERESIS_M = 3.0f          // OpenTracks constant; consider source-dependent threshold (see below)
    var relativeAlt = 0.0            // free-running, only deltas matter
    var gain = 0.0; var loss = 0.0

    fun onPressureSample(pHpa: Float) {
        val smoothed = ALPHA * pHpa + (1 - ALPHA) * lastSeenPressure
        lastSeenPressure = smoothed
        val delta = altitude(p0, smoothed) - altitude(p0, lastAcceptedPressure)
        if (abs(delta) < HYSTERESIS_M) return                 // dead-band: reject as noise
        val clamped = sign(delta) * HYSTERESIS_M
        relativeAlt += clamped
        if (clamped > 0) gain += clamped else loss += -clamped
        lastAcceptedPressure = pressureFromAltitude(p0, altitude(p0,lastAcceptedPressure) + clamped)
    }

    // slow re-anchoring: every N seconds (or every M meters traveled), nudge p0 toward the
    // DEM/geoid-corrected absolute altitude to bound weather-drift error, without letting single
    // noisy fixes jerk the barometric baseline
    fun recalibrate(demOrGpsAltMsl: Double, weight: Double = 0.05) {
        val currentEstimate = altitude(p0, lastAcceptedPressure)
        val corrected = currentEstimate + weight * (demOrGpsAltMsl - currentEstimate)
        lastAcceptedPressure = pressureFromAltitude(p0, corrected)
    }
}

// ---- final ascent/descent summation over the stored, corrected altitude series ----
fun cumulativeGainLoss(altitudes: List<Double>, hasBarometer: Boolean): Pair<Double, Double> {
    // smoothing window scaled to sample density; 3-point weighted average as a floor (gpxpy-style)
    val smoothed = weightedMovingAverage(altitudes, weights = listOf(0.3, 0.4, 0.3))
    val threshold = if (hasBarometer) 2.0 else 8.0   // Strava-style: tighter when barometer/DEM-backed
    var gain = 0.0; var loss = 0.0
    var lastAccepted = smoothed[0]
    for (alt in smoothed.drop(1)) {
        val delta = alt - lastAccepted
        if (abs(delta) < threshold) continue
        if (delta > 0) gain += delta else loss += -delta
        lastAccepted = alt
    }
    return gain to loss
}
```

Notes on the pseudocode:
- `geoidLookup` and `demTile.bilinearSample` share the same bilinear-interpolation primitive —
  implement it once, reuse for both (already partially exists for the DEM hillshade renderer).
- `BRIDGE_CANOPY_GUARD_M` needs empirical tuning (start around 20-25 m, given 30 m DEM resolution
  and typical bridge/valley depth differences); this is the one parameter in the whole pipeline
  that benefits from field-testing against a few known bridge crossings and forested trails.
- The barometer path and the DEM/geoid path are **complementary, not mutually exclusive**: DEM/geoid
  gives an unbiased absolute reference with no drift; barometer gives high-resolution short-term
  shape. Slow recalibration (`weight` ≈ 0.05, i.e. a ~20-sample/100-second time constant) prevents
  either one from dominating on its own failure mode (DEM's 30 m blind spots vs barometer's weather
  drift).
- Where no barometer exists (very common on budget/older phones — `TYPE_PRESSURE` availability is
  not universal), the pipeline degrades gracefully to DEM/geoid-corrected-GPS + the wider,
  GPS-appropriate hysteresis threshold — still matches or exceeds current raw-GPS-only accuracy.
