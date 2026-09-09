# GPS filtering / smoothing / distance-accuracy research for PersonalTrack

> Agent research snapshot, 2026-09-09 -- not maintained documentation. Source for AGENTS/adr/0005-tracking-precision-pipeline.md; on divergence, the code and AGENTS/ win. See README.md in this folder for the synthesis.


Scope: 1 Hz FusedLocationProvider fixes, on-device only, activities walk/run/bike/car/hike.
Current pipeline: accuracy gate (50/35/20 m) -> speed-outlier gate (reject unless 2 consistent
consecutive outliers) -> min-displacement store gate (>= max(6 m, 0.7*accuracy)). No Kalman, no
smoothing, no sensor fusion.

---

## 1. Kalman filtering models

### 1a. 1D-per-axis "constant velocity" filter (Stochastically's StackOverflow answer)

Origin: stackoverflow.com/questions/1134579/smooth-gps-data (WebFetch blocked on stackoverflow.com
directly; reconstructed from mirrors/forks below, content consistent across all of them).

Widely forked as `KalmanLatLong.java`, e.g.:
- https://github.com/mizutori/AndroidLocationStarterKit/blob/master/app/src/main/java/com/goldrushcomputing/androidlocationstarterkit/KalmanLatLong.java (used in the "AndroidLocationStarterKit" project by Taka Mizutori, tied to his Medium series "Tracking Highly Accurate Location in Android")
- https://github.com/T-MAPY/T-Rex/blob/master/app/src/main/java/cz/tmapy/android/trex/service/KalmanLatLong.java
- https://github.com/appoly/ARCore-Location/blob/master/arcore-location/src/main/java/uk/co/appoly/arcorelocation/utils/KalmanLatLong.java
- Mapbox Unity SDK ships the same class: https://docs.mapbox.com/mapbox-unity-sdk/api/unity/Mapbox.Unity.Location.KalmanLatLong.html

State model: scalar per axis (lat treated independently from lng, both independently from
altitude in some forks) — this is *not* a real 2D CV model, it's two decoupled 1D
random-walk-with-noise filters using GPS-reported accuracy directly as measurement std-dev, and
a single tunable parameter `Q_metres_per_second` as process noise (models "how fast can true
position plausibly change per second", i.e. it implicitly bakes an assumed speed profile into a
single scalar).

Pseudocode (from the class structure recovered via WebFetch):

```
class KalmanLatLong:
    MinAccuracy = 1.0f            # floor accuracy so K never explodes
    Q_metres_per_second           # process noise, tuned per activity
    variance = -1                 # -1 = uninitialized

    fun setState(lat, lng, accuracy, timestampMs):
        this.lat = lat; this.lng = lng
        variance = accuracy * accuracy
        this.timestampMs = timestampMs

    fun process(latMeasurement, lngMeasurement, accuracy, timestampMs):
        accuracy = max(accuracy, MinAccuracy)
        if variance < 0:
            setState(latMeasurement, lngMeasurement, accuracy, timestampMs); return
        dtSeconds = (timestampMs - this.timestampMs) / 1000
        if dtSeconds > 0:
            variance += dtSeconds * Q_metres_per_second * Q_metres_per_second
            this.timestampMs = timestampMs
        K = variance / (variance + accuracy * accuracy)     # Kalman gain
        lat += K * (latMeasurement - lat)
        lng += K * (lngMeasurement - lng)
        variance = (1 - K) * variance
```

This is a genuinely 1D "constant position" filter (no explicit velocity state) whose *process
noise* is expressed in m/s to emulate a constant-velocity assumption without carrying a velocity
state — elegant, cheap (O(1) per axis, 2 scalars of state total), and the reason it's the most
copy-pasted GPS smoother on Android. Weakness: `Q_metres_per_second` is a single number for the
whole trace; it must be picked per-activity (a car doing 30 m/s and a stationary phone both go
through the same Q unless you swap Q dynamically), and it has no notion of heading/velocity so it
cannot use Doppler speed/bearing as an extra measurement, cannot do outlier gating (innovation
test), and produces no explicit speed estimate for distance integration.

### 1b. Proper 2D CV / CA Kalman filter — used by mad-location-manager

Repo: https://github.com/maddevsio/mad-location-manager (MIT license, Java, "Mad Devs" 2020;
fork with continued activity: https://github.com/GH8L/mad-location-manager).
Wiki (theory): https://github.com/maddevsio/mad-location-manager/wiki/Theory
Core filter class: https://github.com/maddevsio/mad-location-manager/blob/master/madlocationmanager/src/main/java/mad/location/manager/lib/Filters/KalmanFilter.java

State model: 4D state vector `[x, y, vx, vy]` (position + velocity, one filter instance per
2D local-tangent-plane projection), driven by:
- `F` (state transition): kinematic `x = x0 + v*dt`
- `B` (control matrix): incorporates **phone accelerometer** (`TYPE_LINEAR_ACCELERATION` fused
  with `TYPE_ROTATION_VECTOR` to rotate to Earth-frame East/North/Up) as a control input scaled by
  `dt²/2` (position) and `dt` (velocity) — i.e. genuine INS/GPS fusion, not GPS-only.
- `H` = identity 4x4 (GPS position+velocity are direct observations of the full state)
- `Q`: scaled by an "acceleration sigma" (`accSigma`), grows with `dt` — same idea as
  `Q_metres_per_second` but derived from expected accelerometer noise instead of a fixed constant.
- `R`: derived straight from `Location.getAccuracy()` (HDOP-equivalent).
- Class is generic (`KalmanFilter(stateDim, measureDim, controlDim)`, generic `predict()`/
  `update()` matrix ops) so it's reusable as a plain **position+velocity CV filter without
  accelerometer** by simply zeroing `B`/`Uk` — i.e. this codebase is a good adaptation base even
  if PersonalTrack decides to skip the accelerometer fusion.
- GPS assumed ~0.5-1 Hz in their design notes, accelerometer ~50 Hz; filter reset threshold: >=15
  s without a GPS fix triggers reinitialization (treat as a track gap / tunnel case, see 1d).
- Recommended geohash precision 7 (~150m cell) used internally for spatial indexing, not filter
  tuning — not directly relevant to PersonalTrack.

Blog write-up (marketing but has more prose than the wiki):
https://maddevs.io/blog/reduce-gps-data-error-on-android-with-kalman-filter-and-accelerometer/

### 1c. Doppler speed/bearing as extra Kalman measurements

Rationale (well established in GNSS literature, not Android-specific): Doppler-derived velocity
from the GNSS chip is computed from the carrier-frequency shift directly and does **not**
accumulate the differencing noise that position-diff speed has; multiple sources confirm Doppler
velocity is far more accurate than differencing two consecutive position fixes, at the cm/s to
few-cm/s level even on smartphones (raw-GNSS-capable ones). See:
- https://pmc.ncbi.nlm.nih.gov/articles/PMC9655395/ ("Time-Differenced Carrier Phase Technique for
  Precise Velocity Estimation on an Android Smartphone") — velocity-from-Doppler outlier-screened
  then integrated, position derived from TDCP (more accurate than plain Doppler, less available).
- https://www.gpsworld.com/gnss-systemalgorithms-methodsinnovation-doppler-aided-positioning-11601/

On Android, `Location.getSpeed()` (when `hasSpeedAccuracy()`/API 26+) is chip-computed, typically
Doppler-derived on modern GNSS basebands, with `getSpeedAccuracyMetersPerSecond()` giving a 68%-CI
uncertainty — this is a ready-made second measurement channel (speed, and optionally
`getBearing()`/`getBearingAccuracyDegrees()`) that a 4-state `[x,y,vx,vy]` Kalman filter can
ingest directly as an extra row in `H`/`Zk`/`R` alongside position, without needing the phone's
IMU at all. This is the highest-value, lowest-risk upgrade over 1a for this app: no new sensors,
purely consuming fields FusedLocationProvider already returns.

### 1d. Gap (tunnel) handling and reinitialization

Common practice across mad-location-manager and general Kalman-filter-for-tracking literature:
- If `dt` since the last accepted fix exceeds a threshold (mad-location-manager uses ~15 s), do
  not let `Q * dt` blow up the covariance quietly — instead **reset** the filter (drop
  accumulated velocity/covariance state, re-seed position/variance from the new fix's raw
  lat/lng/accuracy) rather than trying to "catch up" a stale velocity estimate through a tunnel.
- The first fix after a gap should not be speed-gated against the pre-gap position (a 5-minute
  tunnel at 50 km/h legitimately displaces the car ~4 km) — the existing implied-speed-outlier
  gate must special-case "first fix after long gap" or it will wrongly reject the reacquisition
  fix. This should compose with the existing "reject unless 2 consecutive consistent outliers"
  logic: after a long gap, treat the situation as "no prior anchor" rather than "outlier".

---

## 2. Online vs offline filtering — industry practice

**Consensus across every reviewed source: raw fixes should always be preserved; filtering/
smoothing for display and stats should be a separate, non-destructive derived layer — but *some*
gating must still happen online because a phone cannot afford to run heavy post-hoc trajectory
optimization while draining battery, and because live map/HUD feedback needs a smoothed
position immediately.**

- **Strava**: does upload-time re-smoothing distinct from what the recording device stored —
  "Strava re-smooths the GPS track and recalculates pace using a longer averaging window,
  typically 10-30s depending on source file" and separately "blend[s] the GPS and device
  distance together" when it detects bad GPS segments (device/accelerometer distance as a second
  channel, see Q3). Moving-time/auto-pause is also computed **server-side after upload**
  regardless of what auto-pause did live, using >15s-below-threshold windows.
  https://support.strava.com/hc/en-us/articles/115001188624-Why-Is-My-Activity-s-Distance-Different-Than-My-Friend-s
  https://support.strava.com/en-us/articles/15401804-moving-time-speed-and-pace-calculations
- **Garmin**: watches store raw GPS + separately compute an accelerometer/running-dynamics
  "device distance" (used indoors and blended outdoors); this is a fundamentally offline/parallel
  channel, not a smoothing of the same stream (see Q3).
- **OpenTracks**: explicitly does **not** smooth automatically; feature request for post-hoc
  smoothing/simplification has been open and unimplemented for years
  (https://github.com/OpenTracksApp/OpenTracks/issues/457, closed without a maintainer technical
  response). It instead documents user-side mitigation (device/AGPS hygiene, "clear view of sky")
  and offers a **manual plot editor** to delete/fix individual bad points post-recording:
  https://opentracks.app/en/article/improve-your-gps-geolocation-in-3-lessons — i.e. OpenTracks'
  position is "store raw, let the human fix outliers," no filter at all beyond basic accuracy
  gating. Apache-2.0, https://codeberg.org/OpenTracksApp/OpenTracks (moved off GitHub; GitHub UI
  and raw.githubusercontent.com both currently return unusable/garbled content through WebFetch —
  browse Codeberg directly for source, not confirmed line-by-line here).
- **Locus Map**: ships an explicit **live, online** "Location filter: light" option during
  recording ("catches GPS glitches") but *also* keeps the raw fixes and draws them as a dashed
  comparison line — i.e. online filtering for the stored/displayed track, non-destructive because
  raw is kept in parallel. https://help.locusmap.eu/topic/why-points-with-low-gps-accuracy-get-recorded-anyway
  Locus documents a cheap online "pseudo-Kalman" predictor-corrector filter for exactly this
  purpose (see Q1/Q4 below) and a separate `alpha-beta`-style variable filter keyed on speed:
  https://help.locusmap.eu/topic/simple-implementation-of-gps-position-filtering-cheap-pseudo-kalman
  Track *simplification* (Douglas-Peucker), by contrast, is explicitly **not implemented** in
  Locus (feature request open since 2013) and the maintainer flagged the real cost: "What about
  speed/altitude/sensor values in case of the simplified track? All these details will be lost
  for straight segments" — i.e. simplification is fine for the polyline you render, dangerous for
  anything computed from per-point sensor values. https://help.locusmap.eu/topic/track-simplification
- **mad-location-manager**: online — it's designed to run during recording, output goes straight
  into the stored track (Kalman as the recording pipeline itself, not a post-process).
- **movingpandas** (Python, not Android but a clean reference for the *offline* case since the
  whole trajectory is known): `KalmanSmootherCV`, https://github.com/movingpandas/movingpandas/blob/main/movingpandas/trajectory_smoother.py
  — a textbook forward-pass Kalman filter + **RTS backward smoothing pass**
  (`process_noise_std`, `measurement_noise_std`) applied only once the whole trajectory is known,
  i.e. exactly the finalization-time use case in Q7 below. Relies on the optional `Stone Soup`
  dependency; BSD-3-Clause project license (not independently re-verified here, check before
  copying code, only the algorithmic shape is being cited).

**Recommendation for PersonalTrack**: keep today's raw-fix storage as authoritative (already the
case — no Kalman today), add an online *lightweight* filter (1a/1c-style, O(1) per fix, cheap
enough for 1 Hz real-time) purely to drive the live map cursor / live stats HUD, while keeping
100% of raw accepted fixes in Room exactly as today. Then, at trip finalization (already an
existing hook per `AGENTS/ARCHITECTURE.md`'s `recording/` "finalization" step), run one
heavier offline pass (RTS smoother, Q7) over the whole trip to produce the *displayed/exported*
smoothed track and the *stats-engine* distance, without ever mutating the raw table. This mirrors
Strava/Garmin/Locus's shared pattern: raw store, live cheap filter, heavier deferred pass.

---

## 3. Distance estimation accuracy

### Why naive fix-to-fix summing over-estimates

Each stored fix has i.i.d.-ish position error of std-dev ~accuracy (call it sigma, meters).
Summing consecutive |P(n+1) - P(n)| is summing the magnitude of a 2D noise difference at every
step; even when the device is perfectly stationary, `E[|noise(n+1) - noise(n)|] ≈ sigma * sqrt(2)
* sqrt(pi/2) ≈ 1.25 * sigma` per step (Rayleigh-distributed magnitude of a zero-mean Gaussian
difference) — this is a classic **random-walk / "coastline paradox"** over-count: it never
cancels because distance is unsigned, so N stationary seconds of jitter add roughly
`N * 1.25 * sigma` meters of pure noise to total distance, monotonically, forever. This is exactly
what the existing min-displacement anchor threshold (`max(6, 0.7*accuracy)`) is designed to
suppress, and it is the mechanism, not a side effect — any change to filtering must not remove
that anchor-distance gate or the noise floor comes straight back.

### How the best apps actually compute distance

- **Strava**: primarily **device-reported distance** when available (wheel/foot sensor, watch's
  own algorithm) rather than re-deriving from raw lat/lng — "if Strava uses your device's distance
  stream, you should see a similar distance." Falls back to GPS position-summing with its own
  smoothing/outlier removal, and for segments it flags as bad GPS, **blends GPS distance with
  device (accelerometer-based) distance**.
  https://support.strava.com/hc/en-us/articles/115001188624-Why-Is-My-Activity-s-Distance-Different-Than-My-Friend-s
  https://www.gpxfix.eu/why-garmin-and-strava-distance-sometimes-differ
- **Garmin**: indoors/treadmill, distance comes from the **accelerometer** (stride length x
  frequency, refined by "Running Dynamics" chest strap/pod when present), independent of GPS;
  outdoors it's GPS-based but can blend. Foot pods are explicitly considered more accurate than
  the watch accelerometer alone for this purpose.
  https://www.dcrainmaker.com/2017/03/garmins-dynamics-everything.html
- PersonalTrack has **no equivalent second channel** (no wheel/foot sensor) — the closest
  equivalent achievable on-device without extra hardware is **Doppler-speed integration**: sum
  `speed(n) * dt` using the chip's `Location.getSpeed()`/Doppler-derived speed (when
  `hasSpeedAccuracy()` is true and `getSpeedAccuracyMetersPerSecond()` is small) instead of, or
  blended with, position differencing. Because Doppler speed doesn't carry position-diff noise,
  this integration is far less prone to the stationary random-walk error above — it naturally
  reads ~0 m/s when stationary (subject to its own small speed-accuracy floor) instead of
  jittering the position. This is the single most promising **distance-specific** upgrade for
  this app, independent of whether a Kalman position filter is added.

### Simplification before summing

Douglas-Peucker, applied *before* summing segment lengths, systematically **shortens** total
polyline length (it removes intermediate vertices, replacing a wiggly sub-path with its chord),
so it is a poor tool for distance and should never be used upstream of the reported distance
metric — general result confirmed by trajectory-compression literature: "distances between
original trajectories and their DP-simplified subsets increase linearly with compression ratio"
i.e. simplification strength trades directly against fidelity, and by construction the simplified
polyline is always <= true path length for a genuinely curved path. Locus Map's own maintainer
flagged the same failure mode when this was proposed there (loses per-point speed/altitude on
straight segments too). Use DP (or Visvalingam-Whyatt) only for **rendering** a lighter-weight
polyline on the map, never as the source for the distance/elevation stats pipeline — compute
distance from the (filtered/smoothed, not simplified) high-resolution point stream, simplify only
a display copy afterward.

### Quantified expected error, order of magnitude

- Naive raw-fix summing, no filtering, 1 Hz, accuracy ~10-20 m typical outdoor smartphone GPS,
  stationary: random-walk noise adds roughly `1.25 * sigma` per second, i.e. **tens of meters per
  minute stationary** if nothing gates it — this is why the anchor-distance threshold exists and
  is the dominant lever, more than any smoothing filter.
- Anchor-based min-displacement thresholding (current implementation, `max(6, 0.7*sigma)`):
  reduces stationary drift to near zero (no movement is registered below the threshold) at the
  cost of slightly under-counting genuine slow/sinuous movement (e.g., tight switchbacks smaller
  than the threshold get chorded) — a few-percent under-count typical for hiking-pace trails, not
  quantified precisely in any source reviewed here (no source gave a hard number for this specific
  design point; flagged as an estimate, not sourced).
  - **Any Doppler-speed-integration alternative should be validated against this existing anchor
    method on real recorded trips before replacing it**, since no source directly quantifies
    integrated-Doppler-vs-anchor-threshold error for a phone-grade chip.
- Kalman-filtered position-diff summing (1a/1b style): removes most of the random-walk term while
  moving (Kalman gain shrinks effective position noise by roughly
  `sqrt(processNoise / (processNoise + measurementNoise))`-type shrinkage per step), but does
  **not** eliminate it entirely, and if under-tuned (Q too high) reduces to ~raw summing; if
  over-tuned (Q too low) it lags real turns and *undercuts* distance on curvy paths — this is why
  Strava/Garmin prefer a second physical channel over pure position-Kalman-then-sum wherever one
  exists.

---

## 4. Outlier rejection beyond speed limits

- **Median / Hampel filter**: run a sliding window (e.g. 5-7 fixes) over position or over implied
  speed, replace/reject a fix whose deviation from the window median exceeds `k * MAD` (Hampel,
  typically k=3). Cheap, robust to a single spike, does not need a full Kalman state; good
  complement to (or partial replacement of) the "2 consecutive consistent outliers" rule, because
  a median test doesn't require waiting for the *second* outlier to confirm/refute the first — it
  can decide immediately once enough window context exists (small added latency = window length).
- **Accuracy-weighted moving average**: weight each fix by `1/accuracy^2` (inverse-variance
  weighting, the maximum-likelihood-optimal weighting for combining independent Gaussian
  measurements) in any smoothing average — this is effectively a special case of what the Kalman
  gain already computes, but usable standalone without adopting a full filter if the team wants a
  smaller change.
- **Chi-square / Mahalanobis innovation gating** (proper Kalman-filter-native outlier rejection):
  compute innovation `y = z - H*x_predicted`, innovation covariance `S = H*P*H' + R`, then
  Mahalanobis distance `d² = y' * S⁻¹ * y`; accept the measurement only if `d² <
  chi2inv(threshold, dof)`. For a 2D position measurement (dof=2), a 99% gate is
  `chi2inv(0.99, 2) ≈ 9.21`; sources cite 3-DOF thresholds around 16.27 for 99.9% in tracking
  contexts. https://arxiv.org/pdf/2512.18508 (general treatment of gated-Kalman-filter innovation
  statistics), plus general robotics/tracking literature consensus on Mahalanobis gating. This is
  strictly better than a flat "implied speed > max" gate because it accounts for the filter's
  *current* uncertainty (tight after a long stationary period => small tolerated jump; loose right
  after a tunnel => large tolerated jump) instead of one fixed global speed ceiling — and it
  naturally subsumes and can replace the "reject unless 2 consecutive consistent outliers"
  heuristic: an outlier that gets confirmed by two consistent fixes will, by construction, look
  like the filter's covariance was simply wrong (or the trip legitimately jumped after a gap), and
  a subsequent re-init/gate-widening handles that case explicitly rather than needing an ad hoc
  "two strikes" counter.
- **GPS drift while stationary detection**: two independent signals combine well —
  (a) accuracy-circle overlap: if the new fix's accuracy circle overlaps the anchor's, and implied
  speed is below a stationary threshold, treat as noise not movement (this is essentially what
  the min-displacement threshold already encodes implicitly via `0.7*accuracy`);
  (b) `speedAccuracyMetersPerSecond`-aware speed gating: only trust a low reported speed as "truly
  stationary" if `getSpeed() < k * getSpeedAccuracyMetersPerSecond()` — otherwise a "0.3 m/s"
  reading with 2 m/s speed accuracy is statistically indistinguishable from stationary *or* from
  slow walking, and should not, by itself, toggle stationary state;
  (c) IMU stillness: maintain accelerometer-magnitude variance over a short window (0.5-1 s);
  variance below a threshold => phone physically still => strong stationary evidence independent
  of GPS entirely. See ZUPT literature: "if computed variance is greater than a threshold, the
  mobile unit is 'moving,' ... smaller ... 'static'" — standard zero-velocity-update pattern from
  inertial navigation, stationary-accelerometer noise floor around 1e-2 m/s² std dev quoted in one
  review. No single Android-specific numeric threshold was found in sourced material; treat as a
  parameter to calibrate on real device data, not a literature-given constant.
- **"Snap" after reacquisition** (fix jumps back near the true position after a bad patch):
  handled by the same innovation-gating + reinit-after-gap logic in 1d — a fix arriving after
  either a long time gap or a run of rejected fixes should be evaluated as a *candidate new
  anchor* (compare against last **good** anchor, with covariance/tolerance widened for elapsed
  time) rather than against the last *raw* fix, which may itself have been a straggler from the
  bad patch.
- **Duplicate/non-monotonic timestamps**: reject or coalesce fixes with `dt <= 0` (identical or
  out-of-order timestamps) *before* they reach the speed/Kalman math — dividing implied distance
  by a zero or negative `dt` is undefined and, in code that doesn't explicitly guard it, either
  crashes, produces `Infinity`/`NaN` speed (which then defeats every speed-based gate downstream),
  or silently accepts a duplicate as a zero-distance "move." Traccar's `FilterHandler` treats this
  as its own explicit filter stage (`filterDuplicate()`, matching timestamp + attributes) rather
  than folding it into distance/speed checks — worth mirroring as a first, cheap, order-independent
  guard ahead of every other gate. https://github.com/traccar/traccar (FilterHandler class;
  exact GitHub source URL for the current file could not be directly rendered via WebFetch in this
  session — summary reconstructed from a successful WebFetch pass over that file earlier in this
  research, cross-checked against Traccar community docs: https://www.traccar.org/forums/topic/filter-distance-actual-scenario-how-does-it-work/).

---

## 5. Stationary detection and jitter zeroing

- **Accuracy-circle overlap + min-displacement anchor** (already implemented in PersonalTrack):
  matches the mechanism Traccar's distance filter and Locus's "required GPS accuracy" setting
  both lean on — "when device is stationary GPS can give slightly different coordinates every
  time (within ~10 m radius)... error accumulates" is exactly the Traccar community's stated
  rationale for their equivalent filter (default 50 m in Traccar's own config, much looser than
  PersonalTrack's already-tighter values). https://www.traccar.org/forums/topic/filter-distance-actual-scenario-how-does-it-work/
- **Speed threshold + speedAccuracy-aware gating**: as in Q4(b). Strava's engineering post
  ("Improving Auto-Pause for Everyone", medium.com/strava-engineering/improving-auto-pause-for-everyone-13f253c66f9e)
  could not be fetched directly in this session (HTTP 403 to WebFetch) — cited detail below is
  from Strava's own support docs instead, treat the ML/signal-fusion claim as **unverified,
  flagged for follow-up** if deeper Strava internals are needed:
  https://support.strava.com/hc/en-us/articles/216919277-Auto-Pause states Strava's Auto-Pause
  is **per-sport-channel**: cycling uses **GPS speed**, running uses the **phone accelerometer**
  (motion-based), not GPS — i.e. Strava deliberately does *not* rely on GPS speed for the
  activity type (running) where GPS speed is least reliable at low speed. Community sources give
  an approximate 1.5 km/h GPS engagement threshold and a >=10s-stationary confirmation window on
  the live client, with the **authoritative** moving-time recompute happening server-side after
  upload using a >15s-below-threshold rule (support.strava.com/en-us/articles/15401804).
- **Google Fit**: not independently researched beyond general knowledge in this session (no
  dedicated source fetched); Android's on-device Activity Recognition API is the typical basis
  (accelerometer + magnetometer + GPS fusion at the OS level), consistent with the general
  IMU-stillness pattern above, but no PersonalTrack-actionable detail beyond what's already
  covered by the ZUPT/accelerometer-variance pattern in Q4.
- **Recommendation**: PersonalTrack has no accelerometer input today. Since the app has walk/run
  on foot as core activities (where GPS speed is exactly the regime Strava distrusts most), adding
  a cheap accelerometer-variance stillness gate (window ~1 s, `TYPE_LINEAR_ACCELERATION` or
  high-pass-filtered `TYPE_ACCELEROMETER`, threshold calibrated empirically) as a second, cheap,
  independent stationary signal is the highest-leverage jitter fix specifically for walking/
  hiking, more valuable there than for car/bike where GPS speed is already reliable at the
  relevant speeds.

---

## 6. Open-source implementations to read/adapt

| Project | Language | License | Relevant file(s) | What to take from it |
|---|---|---|---|---|
| mad-location-manager | Java (Android) | MIT | `madlocationmanager/src/main/java/mad/location/manager/lib/Filters/KalmanFilter.java` (generic N-dim EKF-ish predict/update), Theory wiki: https://github.com/maddevsio/mad-location-manager/wiki/Theory | Full 2D CV Kalman with GPS+accelerometer fusion; adapt the position/velocity state model and gap-reinit threshold (~15s) even if PersonalTrack skips the accelerometer control input. Repo: https://github.com/maddevsio/mad-location-manager |
| KalmanLatLong (Stochastically/mizutori lineage) | Java (Android) | Repo-dependent (AndroidLocationStarterKit: check its own LICENSE; forks vary) | https://github.com/mizutori/AndroidLocationStarterKit/blob/master/app/src/main/java/com/goldrushcomputing/androidlocationstarterkit/KalmanLatLong.java | Simplest possible online filter (2 scalars of state, O(1)); good baseline / fallback if the team wants minimal-risk first step before a full 2D CV model. |
| Traccar | Java (server) | Apache-2.0 (Traccar's stated project license; not re-verified by file in this session) | `FilterHandler` class (`org.traccar.handler.FilterHandler`, exact current path not confirmed live) | Reference implementation of a **staged filter chain** (invalid -> zero -> outdated -> future/past -> accuracy -> duplicate -> static -> distance -> max-speed -> min-period) — good structural template for ordering PersonalTrack's own filter stages, in particular putting duplicate/non-monotonic-timestamp rejection first. https://github.com/traccar/traccar |
| Locus Map "pseudo-Kalman" | Documented algorithm, not a repo | N/A (help-desk article, not code) | https://help.locusmap.eu/topic/simple-implementation-of-gps-position-filtering-cheap-pseudo-kalman | Cheapest possible predictor-corrector smoother (`Filtered = (Measured + X*Predicted)/(X+1)`, `Predicted(n+1) = 2*Filtered(n) - Filtered(n-1)`) plus a speed-adaptive alpha-beta variant — useful if the team wants something even cheaper than a 2-state Kalman filter for the *live* HUD only. |
| OpenTracks | Java/Kotlin (Android) | Apache-2.0 | Repository moved to Codeberg: https://codeberg.org/OpenTracksApp/OpenTracks (GitHub mirror archived: https://github.com/OpenTracksApp/OpenTracks). **Could not render actual filter source files through WebFetch this session** (garbled/blocked responses from both GitHub and Codeberg raw views) — treat OpenTracks' *specific* class names/thresholds as unverified; what is verified is product behavior (no auto-smoothing, manual point-deletion editor instead) via its own blog post. |
| gpx-smoother (hauke96) | — (README-level review only) | GPL-3.0 | https://github.com/hauke96/gpx-smoother | Weighted-average post-processing smoother (`-w` weight exponent, `-s` window size); GPL-3.0 means **do not copy code directly** into PersonalTrack without a license-compatible rewrite — read for the algorithm shape only. |
| movingpandas | Python | BSD-3-Clause (project-level; verify per-file) | `movingpandas/trajectory_smoother.py`, class `KalmanSmootherCV` | Clean reference for the **offline finalize-time RTS smoother** (forward Kalman + backward RTS pass, `process_noise_std`/`measurement_noise_std`), depends on optional `Stone Soup` library — read for the algorithm, not directly portable (Python/Stone Soup), but the exact pattern to replicate in Kotlin at trip finalization. https://github.com/movingpandas/movingpandas/blob/main/movingpandas/trajectory_smoother.py |
| GPSLogger for Android (mendhak) | Java (Android) | Apache-2.0 | `gpslogger/src/main/java/com/mendhak/gpslogger/GpsLoggingService.java` | Simple accuracy+distance filter reference, similar spirit to PersonalTrack's current gates, lower sophistication than Traccar/mad-location-manager — useful mainly as a sanity check that PersonalTrack's current approach is already more advanced than this baseline. https://github.com/mendhak/gpslogger |
| LocoKit / ArcKit (Sobri Jahid) | Swift (iOS, not directly portable) | Check repo (not verified here) | https://github.com/sobri909/LocoKit/blob/master/LocationFilteringExamples.md | Confirms the **two-pass pattern** (Kalman pass to denoise, then a second dynamically-sized weighted moving average pass for a presentable line) as a real shipped design, with a stated real-world result of 5-10m stationary/moving discrimination even at 30-100m raw accuracy in an urban canyon — good qualitative benchmark for what a two-pass approach should achieve, though it's iOS/Swift so not directly adaptable code. |

**Note on verification gaps**: WebFetch failed outright on stackoverflow.com (blocked domain) and
on medium.com (403, both the Strava Engineering auto-pause post and the mizutori "better than
Nike+" post), and returned corrupted/unusable content for GitHub's OpenTracks tree view and the
Codeberg mirror. Everything attributed to those specific pages above is therefore reconstructed
from WebSearch snippets (secondary excerpts), not a verified full-text read — flagged individually
inline above; before writing code, re-attempt a direct fetch of at minimum the mizutori Medium
article and the actual OpenTracks filter source (Codeberg web UI, not raw WebFetch) since those
are the two most Android/Kotlin-relevant unverified sources.

---

## 7. Post-processing at finalization (whole trip available)

Now that the entire trip's raw fixes exist (PersonalTrack already has a finalization hook per
`recording/`), a **forward-backward (RTS) smoother** dominates a forward-only online filter for
the *stored/displayed* result, precisely because it can use future points to correct past
estimates — exactly the technique movingpandas' `KalmanSmootherCV` implements
(https://github.com/movingpandas/movingpandas/blob/main/movingpandas/trajectory_smoother.py) and
what GNSS-receiver research confirms gives "significant improvement in position precision and
accuracy" over EKF-only processing (https://www.researchgate.net/publication/261307656_Position_estimation_using_extended_Kalman_Filter_and_RTS-smoother_in_a_GPS_receiver).

Pseudocode for finalization-time RTS smoothing of a whole trip (2D CV model, position+velocity
state per axis-pair, i.e. state `[x, y, vx, vy]`):

```
# Forward pass (standard discrete Kalman filter), storing every intermediate x_f[k], P_f[k]
# and the *predicted* (pre-update) x_pred[k], P_pred[k] for the backward pass.
x, P = init_from_first_fix()
for k in 0..N-1:
    dt = t[k] - t[k-1]                      # guard dt <= 0 upstream (Q4)
    F = [[1,0,dt,0],[0,1,0,dt],[0,0,1,0],[0,0,0,1]]
    Q = processNoise(dt, activityType)      # tuned per activity, see below
    x_pred[k] = F @ x
    P_pred[k] = F @ P @ F.T + Q
    R = measurementNoiseFromAccuracy(fix[k].accuracy)   # + speed row if using Doppler speed
    innovation = z[k] - H @ x_pred[k]
    S = H @ P_pred[k] @ H.T + R
    if mahalanobis(innovation, S) > chi2Threshold:      # Q4 gating, still applies going forward
        x_f[k], P_f[k] = x_pred[k], P_pred[k]           # reject: propagate without updating
        continue
    K = P_pred[k] @ H.T @ inv(S)
    x_f[k] = x_pred[k] + K @ innovation
    P_f[k] = (I - K @ H) @ P_pred[k]
    x, P = x_f[k], P_f[k]

# Backward RTS pass
x_smooth[N-1], P_smooth[N-1] = x_f[N-1], P_f[N-1]
for k in N-2 downTo 0:
    F = stateTransitionUsedAtStep(k+1)
    C = P_f[k] @ F.T @ inv(P_pred[k+1])
    x_smooth[k] = x_f[k] + C @ (x_smooth[k+1] - x_pred[k+1])
    P_smooth[k] = P_f[k] + C @ (P_smooth[k+1] - P_pred[k+1]) @ C.T

# Distance from the smoothed track: sum |x_smooth[k+1] - x_smooth[k]|, or better, integrate
# the smoothed velocity vx/vy * dt (state already carries velocity — avoids re-differencing
# smoothed positions and re-introducing residual noise).
```

Process noise tuning per activity (starting points; no source gives Android-app-calibrated
numbers, these are order-of-magnitude engineering estimates to validate against real recorded
trips, not literature-sourced constants):
- **Walk/hike**: low max acceleration (~0.5-1 m/s²) => small `Q`; speed changes are gradual,
  favor heavier smoothing.
- **Bike**: moderate (~1-2 m/s²) => medium `Q`.
- **Car**: can brake/accelerate hard (~2-4 m/s², more in traffic) => larger `Q`, otherwise the
  smoother lags real deceleration into corners/stops and under/over-shoots distance around turns.

Effect on distance and elevation: smoothing (forward-only or RTS) suppresses the random-walk
over-count from position noise (Q3) but, if over-tuned (Q too small relative to true
accelerations), can also **cut corners** on real turns and *under*-count distance/elevation gain
on switchbacks — matches the general bias/variance tradeoff noted for the OpenTracks elevation
discrepancy report (2x elevation gain difference attributed to lack of smoothing,
https://github.com/OpenTracksApp/OpenTracks/issues/457) and the DP-simplification under-count
caveat in Q3. **Validate any smoother by comparing against a small set of hand-surveyed or
independently-measured reference trips (e.g. a known-length track/lap), not just visually.**
Savitzky-Golay and Gaussian smoothing were in-scope research questions but no source reviewed in
this session specifically compared them to Kalman/RTS for GPS tracks; general signal-processing
knowledge: both are simpler zero-lag *symmetric* smoothers (need future+past points, so
finalization-only, same constraint as RTS) but, unlike RTS, they don't carry an explicit noise
model per point (can't weight a low-accuracy fix less than a high-accuracy one without extra
work), which is a real disadvantage versus Kalman/RTS given PersonalTrack already has per-fix
accuracy values to exploit — **prefer RTS over Savitzky-Golay/Gaussian for this app specifically
because doing so lets per-fix accuracy drive the smoothing strength, which the simpler filters
cannot do out of the box.**

---

## Ranked recommendations

Ranked by (expected precision/distance gain) / (complexity + risk), highest first.

### R1 — Doppler-speed-integration as a second distance estimate, blended with position-based distance
- **Gain**: Directly targets the dominant error source (Q3's random-walk over-count) without
  touching the existing, already-reasonable stationary/anchor logic. Chip-Doppler speed doesn't
  carry position-diff noise, so `distance += speed*dt` while moving is far less prone to
  stationary jitter inflation than any position-differencing scheme, filtered or not.
- **Complexity**: Low. `Location.getSpeed()`/`hasSpeedAccuracy()`/`getSpeedAccuracyMetersPerSecond()`
  already exist in the FusedLocationProvider fixes PersonalTrack already consumes; no new sensors,
  no new dependency, no Kalman math required for a first version (can start as "distance += speed
  * dt when speedAccuracy is good and speed > stationary threshold" as a second parallel
  accumulator, compared/blended against the existing position-based total).
- **Risk**: Low — purely additive; keep the existing position-based distance as fallback whenever
  `hasSpeedAccuracy()` is false or speed accuracy is poor (older devices, or brief signal loss).
  Needs empirical validation against a few reference-length routes before trusting it over the
  current anchor-based method (no literature number quantifies this specific comparison on phone
  GNSS chips — flagged in Q3).
- **Sources**: Q1c, Q3 above; https://pmc.ncbi.nlm.nih.gov/articles/PMC9655395/,
  https://www.gpsworld.com/gnss-systemalgorithms-methodsinnovation-doppler-aided-positioning-11601/

### R2 — Chi-square/Mahalanobis innovation gating to replace the flat speed-outlier gate
- **Gain**: Strictly more accurate outlier rejection than a single global speed ceiling — adapts
  to current uncertainty (tight after being stationary, loose after a gap), and naturally handles
  the "2 consecutive consistent outliers" case as gate-widening/reinit rather than an ad hoc
  counter. Reduces both false rejections (legit fast movement after a gap) and false acceptances
  (a single spike within the flat speed ceiling but still statistically implausible given recent
  covariance).
- **Complexity**: Medium — requires adopting at least a minimal Kalman-style state (position +
  covariance; doesn't strictly need velocity if kept simple) to have an innovation covariance to
  gate against. Natural to implement together with R3 (they share the same state).
- **Risk**: Medium — mis-tuned process noise makes the gate too tight (rejects real fast starts)
  or too loose (defeats the point); needs the same real-trip validation as R1/R3.
- **Sources**: Q4 above; https://arxiv.org/pdf/2512.18508, Traccar's staged-filter-chain pattern
  (https://github.com/traccar/traccar).

### R3 — Online 2D constant-velocity Kalman filter (position+velocity, GPS-only, no accelerometer) driving the live HUD, raw fixes still stored unfiltered
- **Gain**: Smooths the live-displayed trace and live speed reading (visible jitter reduction
  while recording) and gives R2 its covariance/innovation for free (same state). Does **not** by
  itself fix distance accuracy (Q3 shows Kalman-then-sum still leaves residual noise) — this is a
  UX/live-feedback improvement more than a stats-accuracy improvement, and its main stats value is
  enabling R2, not distance directly.
- **Complexity**: Medium. mad-location-manager's `KalmanFilter.java` (MIT) is a directly adaptable
  generic predict/update implementation for exactly this state size if the team wants to fuse in
  the accelerometer later (B/Uk terms already designed in); can be run GPS-only first (zero the
  control input) for lower initial risk.
- **Risk**: Medium — must special-case gap/reinit (Q1d, >=~15s no-fix threshold) or the filter
  will either reject a legitimate post-tunnel jump or slowly "catch up" through it, both worse
  than the current flat behavior. Must not replace the stored raw fixes — only feed the live
  display and R2's gating, per Q2's online/offline separation.
- **Sources**: Q1a/Q1b, Q2 above; https://github.com/maddevsio/mad-location-manager (MIT).

### R4 — Finalization-time RTS smoother for the stored/exported/stats track (whole trip known)
- **Gain**: Best available offline accuracy improvement for distance/elevation/route shape,
  because it uses the entire trip (forward+backward) rather than only past points — matches the
  GNSS-receiver literature's "significant improvement" finding for RTS over EKF-only. Directly
  addresses the elevation-gain-discrepancy failure mode OpenTracks users reported (2x difference
  attributed to no smoothing).
- **Complexity**: Medium-high — needs the full forward Kalman pass + backward RTS pass (pseudocode
  in Q7), per-activity `Q` tuning, and integration into PersonalTrack's existing finalization step
  without disturbing raw storage. movingpandas' `KalmanSmootherCV` is a clean algorithmic
  reference (Python/Stone Soup, not directly portable, but the shape to replicate in Kotlin).
- **Risk**: Medium — over-tuned `Q` cuts corners and under-counts switchback distance/elevation
  (same corner-cutting risk noted for both over-aggressive smoothing and Douglas-Peucker
  simplification in Q3/Q7); must validate against reference trips per activity type before
  shipping, and must run entirely on the **derived/display/stats** track, never mutating the raw
  fix table (Q2's non-destructive-layering principle).
- **Sources**: Q7 above; https://github.com/movingpandas/movingpandas/blob/main/movingpandas/trajectory_smoother.py,
  https://www.researchgate.net/publication/261307656_Position_estimation_using_extended_Kalman_Filter_and_RTS-smoother_in_a_GPS_receiver

### R5 — IMU (accelerometer-variance) stillness gate, independent of GPS, for walk/hike stationary detection
- **Gain**: Targeted fix for exactly the activity types (walk/hike) where GPS speed is least
  reliable at low speed — mirrors Strava's own design choice to use accelerometer, not GPS, for
  running auto-pause. Adds a second, GPS-independent stationary signal that can catch "GPS drift
  while stationary" cases the accuracy-circle/anchor-threshold approach alone might occasionally
  miss (e.g., accuracy circles that don't overlap due to a genuinely noisy fix, but the phone is
  demonstrably still).
- **Complexity**: Medium — new sensor input (`TYPE_LINEAR_ACCELERATION` or high-pass-filtered
  `TYPE_ACCELEROMETER`), a rolling-variance window, and a threshold that needs empirical
  calibration (no literature number found that's directly Android-app-actionable; ZUPT literature
  gives only a rough order-of-magnitude accelerometer-noise floor, ~1e-2 m/s² std dev).
- **Risk**: Medium — adds continuous accelerometer sampling (battery cost to weigh against the
  app's on-device/battery-conscious posture) and a second failure mode to calibrate (false
  "moving" from phone handling while genuinely stationary, e.g. pulling it out of a pocket to
  check the map).
- **Sources**: Q4/Q5 above; Strava per-sport auto-pause channel choice
  (https://support.strava.com/hc/en-us/articles/216919277-Auto-Pause), general ZUPT/accelerometer-
  variance stillness-detection pattern (no single canonical Android-specific source found; general
  IMU-navigation literature consensus, treat thresholds as needing on-device calibration).

### R6 (not recommended as scoped) — Douglas-Peucker or similar simplification anywhere upstream of distance/stats
- Explicitly **not** recommended for the distance/stats pipeline (Q3: systematically shortens
  path length, loses per-point sensor values on straight segments per Locus Map's own maintainer
  objection). Fine only as an optional, clearly-separate **rendering-only** simplification of a
  display copy of the (already-filtered/smoothed) polyline, if map-rendering performance ever
  becomes a concern — no current evidence in this app's context that it is one, so treat as
  out-of-scope unless a rendering-performance problem is separately identified.

---

## Summary of unresolved / needs-follow-up items

- Direct full-text access to: the original StackOverflow "Smooth GPS data" answer (domain
  blocked), the Strava Engineering "Improving Auto-Pause for Everyone" post (403), the mizutori
  "better than Nike+" Medium article (403), and actual OpenTracks/Codeberg source files (garbled
  via WebFetch) — all reconstructed via WebSearch snippets/secondary sources instead; re-attempt
  with a different fetch method (e.g., `gh` CLI mirrors, Google cache, or a local browser) before
  finalizing any implementation decision that depends on exact code from those four sources.
- No source in this session gave literature-sourced, Android-app-calibrated numeric thresholds for:
  accelerometer-variance stillness threshold, `Q_metres_per_second`/process-noise values tuned to
  a specific phone-grade GNSS chip, or a quantified error comparison between the current anchor-
  threshold distance method and a Doppler-integration alternative. All numeric recommendations
  above involving these are order-of-magnitude engineering estimates requiring empirical
  validation on real PersonalTrack recordings before shipping, not values to hardcode from a
  citation.
