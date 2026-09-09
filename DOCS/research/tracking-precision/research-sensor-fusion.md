# Sensor fusion research for PersonalTrack GPS recording

> Agent research snapshot, 2026-09-09 -- not maintained documentation. Source for AGENTS/adr/0005-tracking-precision-pipeline.md; on divergence, the code and AGENTS/ win. See README.md in this folder for the synthesis.


Baseline established by reading the repo (do not re-derive): `recording/` currently uses only
FusedLocationProviderClient fixes (lat/lon/accuracy/speed/bearing) at 1 Hz. `AutoPauseDetector`
already does accuracy-adaptive drift radius + Doppler-speed median gating (no position averaging,
no Kalman filter). No `SensorManager` registration, no Activity Recognition, anywhere in the code.
Any IMU-based item below is a net-new subsystem, not a tweak.

---

## 1. What FusedLocationProvider (FLP) already does

- FLP's advertised inputs are GPS, Wi-Fi, cell — Google's own positioning-API page frames it as a
  fusion of *those* radio/satellite sources for battery-efficient location, not an IMU-aided INS.
  [Fused Location Provider API](https://developers.google.com/location-context/fused-location-provider)
- FLP does **not** run a general-purpose GNSS+IMU dead-reckoning filter that a third-party app can
  piggyback on. The one shipped IMU-aided correction is narrower and different in kind:
  **3D-mapping-aided corrections** (Play services module, on-device, ~20 MB/city of cached 3D
  building tiles): reduces "wrong side of the street" multipath error by re-scoring GPS pseudorange
  candidates against known building geometry. Confirmed on-device (tiles cached locally, correction
  applied on-device, "a system API then provides this information to the GPS chip"), gated by
  Activity Recognition detecting **pedestrian** activity, live in 3850+ cities, requires Android 8+,
  and — critically — **automatic through FLP, no extra API call needed**. Currently pedestrian-only;
  driving support was announced as "coming" in the Dec-2020 post but there is no public confirmation
  it ever shipped broadly.
  [Android Developers Blog, Dec 2020](https://android-developers.googleblog.com/2020/12/improving-urban-gps-accuracy-for-your.html),
  [Inside GNSS write-up](https://insidegnss.com/3d-mapping-aided-corrections-in-android-address-last-great-unsolved-gps-problem/)
- Separately, Android's raw-GNSS layer improved independently of FLP: dual-frequency L1+L5 on
  supported chipsets, `GnssAntennaInfo` (API 30+) for antenna phase-center corrections that apps can
  apply to raw measurements themselves. This is a different, lower-level track from FLP fusion.
  [Raw GNSS Measurements](https://developer.android.com/develop/sensors-and-location/sensors/gnss)
- Net for this app: **FLP gives you 3D-mapping-aided corrections for free while walking, with zero
  code** — nothing to build there. FLP does **not** give you IMU-bridged dead reckoning through GPS
  dropouts (tunnels, urban canyon total loss) or vehicle-grade DR. That gap is exactly where an
  app-level PDR/DR layer has real marginal value — confirmed by the complete absence of any public
  Google claim that FLP dead-reckons through multi-second GPS outages for third-party apps.
- A related but Play-services-only, not-FLP feature: "Fused Orientation" API announced ~2024, fuses
  gyro+accel+magnetometer for **device orientation** (not position) — relevant only if the app later
  wants a smoother device-heading source than raw rotation-vector.
  [InfoQ, Android Fused Orientation API](https://www.infoq.com/news/2024/03/android-fused-orientation-api/)

**Marginal gain assessment**: real for GPS-dropout bridging and for jitter rejection while
stationary/walking; essentially zero for the multipath/urban-canyon correction Google already ships
via 3D-mapping (don't duplicate it).

---

## 2. Pedestrian dead reckoning (PDR)

**Pipeline** (standard, consistent across all sources found): step detection → step-length
estimate → heading estimate → fuse step vector with GPS via Kalman/particle filter.

- **Step detection**: `Sensor.TYPE_STEP_DETECTOR` (event per step, hardware/SensorHub-backed on
  most devices, very low power) preferred over `TYPE_STEP_COUNTER` (cumulative, coarser latency) for
  real-time PDR. Peak-valley detection on accelerometer magnitude is the fallback when step sensors
  are unavailable/unreliable (older or budget devices).
- **Step length**: Weinberg model, `stepLength = K * (a_max - a_min)^0.25` calibrated per user
  (K from height/stride). Cited as still the dominant baseline in current literature (2024-2026
  papers), but its **fixed coefficient degrades under changing gait/phone-carry mode** — recent work
  proposes adaptive/biomechanical-aware Weinberg variants (height + acceleration variance + step
  frequency) and motion-state-aware step length for exactly this reason.
  [Motion-State-Aware Adaptive Step-Length PDR, 2026](https://pmc.ncbi.nlm.nih.gov/articles/PMC13468752/)
- **Heading**: `TYPE_ROTATION_VECTOR` (accel+gyro+mag fused by the platform, absolute, drifts slowly
  with magnetic disturbance) or `TYPE_GAME_ROTATION_VECTOR` (accel+gyro only, relative, no magnetic
  jumps but yaw drifts unbounded without magnetometer). Research favors gyro+magnetometer fusion in
  Kalman/complementary form over either sensor alone; phone-attitude-unconstrained models (phone not
  fixed in hand) are an active, only partially solved research problem — "Axes Mapping and Sensor
  Fusion for Attitude-Unconstrained PDR" reports orientation drift as low as ~14.7° even with
  dynamic axis remapping, i.e. **heading error stays material** for a phone in a pocket/swinging arm.
  [MDPI Sensors 2026](https://doi.org/10.3390/s26061968)
- **GPS+PDR fusion**: Kalman filter (EKF/UKF) or factor-graph optimization (FGO) fusing PDR
  displacement vectors with GPS fixes; recent smartphone-specific work reports meaningful gains in
  GPS-denied stretches (tunnels, dense canyon) versus GPS-only, at the cost of a much more complex
  filter and per-user calibration.
  [An Effective GNSS/PDR Fusion Positioning Algorithm, PMC](https://www.ncbi.nlm.nih.gov/pmc/articles/PMC10935304/),
  [FGO-based GNSS-PPK+PDR fusion, MDPI](https://www.mdpi.com/2072-666X/15/9/1141)

**Open-source Android reference implementations**:
- **mad-location-manager** (maddevsio) — MIT licensed, Java, Kalman filter fusing GPS position with
  `TYPE_ROTATION_VECTOR`-rotated `TYPE_LINEAR_ACCELERATION` (or raw accelerometer + high-pass
  filter as fallback). This is **general dead reckoning**, not step-based PDR (no step
  detector/Weinberg — it double-integrates acceleration directly, which is the more drift-prone
  approach). State: [x, y, vx, vy], F/H/B/Q/R matrices documented on the wiki. **Caveats stated by
  the authors themselves**: integration error grows badly once GPS drops below ~0.5 Hz, accelerometer
  bias (~0.002 m/s²) causes real drift even at rest, Q/R are empirically tuned (not principled), and
  the repo is effectively **unmaintained** (README points to a successor repo
  `mad-location-manager-lib` with no further detail found). Not step-based, so it inherits classic
  double-integration drift for slow/pedestrian speeds — best suited to vehicle-speed regimes, not
  walking.
  [GitHub](https://github.com/maddevsio/mad-location-manager),
  [Theory wiki](https://github.com/maddevsio/mad-location-manager/wiki/Theory)
- **OpenPDR** (wuzhiguocarter) — device/sensor-independent step-based PDR reference, license not
  confirmed by this research pass, worth checking before reuse.
- **Dead-Reckoning-Pro** (SaturnXIII), **PDR** (aureliencousin), **DeadReckoning** (Aymdi) — smaller,
  student/hobby-grade Android PDR apps; treat as algorithmic reference/inspiration only, not
  production dependencies (no evidence of maintenance, testing, or license rigor).
  [GitHub topic listing](https://github.com/topics/pedestrian-dead-reckoning)
- **IndoorAtlas**: confirmed not relevant — cloud/venue-fingerprinting product, violates the
  100%-on-device/no-network guardrail outright; excluded.

**Practical accuracy**: literature consistently reports PDR alone drifting several percent of
distance traveled per unfused minute (heading error dominates: a few degrees of heading error over
a 500 m tunnel walk is tens of meters of lateral error) — it is a **bridge for short-to-medium GPS
gaps**, not a GPS replacement. Useful for walking/running/hiking only; not applicable to cycling
(irregular arm/torso motion, no clean step signal) or car (no steps at all).

---

## 3. Vehicle dead reckoning without OBD

- Gyro-integrated heading and accelerometer-integrated speed **drift fast** without wheel-tick /
  OBD ground truth: professional automotive dead-reckoning (u-blox ADR, Teltonika, Furuno) all rely
  on **wheel-speed/odometer pulses via OBD-II or a hardwired tap**, explicitly because phone-only
  IMU integration is not accurate enough for sustained vehicle DR (tunnel-length, minutes-long
  outages). No credible source found claiming phone-only (no OBD) vehicle DR holds sub-50 m accuracy
  beyond roughly a few tens of seconds of GPS outage; specific "meters per minute" figures for
  phone-only automotive DR were **not found in the literature** searched — treat this as an
  unresolved research-grade gap, not a solvable engineering problem for a single-developer app.
  [u-blox Automotive Dead Reckoning](https://www.u-blox.com/en/technologies/automotive-dead-reckoning-technology),
  [Teltonika dead reckoning explainer](https://www.teltonika-gps.com/dead-reckoning)
- No public Android API exposes vehicle-grade DR to third-party apps (u-blox/Teltonika DR is
  proprietary GNSS-receiver firmware, unrelated to phone SDKs).
- **Doppler speed is unambiguously the better source** vs. differencing consecutive GPS positions:
  Doppler-derived velocity is cm/s-accurate (independent of position/pseudorange error) vs. m/s-level
  for position-differencing, which inherits full position noise. Time-Differenced Carrier Phase
  (TDCP) is even better (mm/s) but needs raw GNSS measurement access and is not a snapshot technique
  (lower availability). Android already exposes Doppler speed via `Location.getSpeed()` /
  `hasSpeedAccuracy()` on the FLP fix — **the app already consumes this** in `AutoPauseDetector`.
  [GPS World, Doppler-Aided Positioning](https://www.gpsworld.com/gnss-systemalgorithms-methodsinnovation-doppler-aided-positioning-11601/),
  [TDCP for Android velocity, PMC](https://www.ncbi.nlm.nih.gov/pmc/articles/PMC9655395/)
- Bearing: `Location.getBearing()` from FLP is itself typically GNSS-course-derived (Doppler/track
  angle) at driving speeds and is materially more reliable than magnetometer heading in a moving
  vehicle (magnetometer suffers from car-body magnetic interference); no need for phone
  magnetometer fusion for automotive heading.

**Recommendation implication**: for cars, don't attempt inertial DR at all — it is not achievable
reliably phone-only. Instead: (a) trust GNSS Doppler speed/bearing as the best available signal,
(b) use activity-recognition-gated Kalman **prediction using last known speed+bearing with rapidly
growing uncertainty** (a straight-line coast, not a driven inertial model) through short tunnels,
and (c) accept and clearly signal a dashed/uncertain track segment for anything longer — matching
what Google Maps/Waze visibly do (straight-line snap-back after a tunnel).

---

## 4. Activity Recognition

- `ActivityRecognitionClient` (Google Play services) — **on-device**: "periodically monitors local
  sensor data on the device in short bursts", explicitly contrasted with high-power means "like web
  services or GPS" in Google's own description. No evidence found of any network call being part of
  activity classification itself (distinguish from Play services' general connectivity — the
  classifier inference itself is on-device, low-power sensor bursts).
  [ActivityRecognitionClient reference](https://developers.google.com/android/reference/com/google/android/gms/location/ActivityRecognitionClient)
- Permission: `android.permission.ACTIVITY_RECOGNITION` (Android 10/API 29+ runtime permission,
  API < 29 just needs the manifest declaration, no runtime prompt). This is a **new permission
  surface** for the app (currently not requested anywhere in the codebase found).
- Two relevant sub-APIs: **Transition API** (event-driven, e.g. "entered WALKING", "exited
  IN_VEHICLE" — cheaper, better fit for gating filter parameters and auto-pause than polling) and
  **Sampling API** (periodic snapshots, more power).
- Detected classes: `STILL, WALKING, RUNNING, ON_BICYCLE, IN_VEHICLE, ON_FOOT (parent of
  WALKING/RUNNING), TILTING, UNKNOWN`, each with 0-100 confidence; ≥75 treated as usable per
  common guidance. Known weaknesses directly relevant to this app's activity set: WALKING vs RUNNING
  ambiguous at boundary paces; ON_BICYCLE has the weakest classifier of the set in field reports;
  BUS/TRAIN (subset of IN_VEHICLE intent) sometimes misclassified as ON_FOOT/STILL; "cold start" lag
  of several seconds coming out of STILL. A large fall-detection study using this API reported 73%
  sensitivity / >99.9% specificity for its own binary STILL-adjacent task, giving a rough sense of
  real-world reliability, not a number specific to this app's five-way classification.
  [Activity Recognition API](https://developers.google.com/location-context/activity-recognition),
  [DetectedActivity reference](https://developers.google.com/android/reference/com/google/android/gms/location/DetectedActivity)

**Fit for this app**: matches the existing five-mode use case (walk/run/bike/car/hike) closely
enough to gate filter parameters (PDR only for WALKING/RUNNING/ON_FOOT; suppress inertial DR
entirely for IN_VEHICLE per §3; use STILL/Transition-exit-WALKING as a second, independent signal
alongside the existing Doppler+drift auto-pause heuristic — not a replacement, since AR confidence
and latency are each individually unreliable enough that neither should be sole authority).

---

## 5. Stillness detection / ZUPT

- `TYPE_SIGNIFICANT_MOTION` (one-shot, very low power, triggers once on "significant" motion after
  registration — good as a wake trigger, not a continuous stillness signal).
- `TYPE_STATIONARY_DETECT` / `TYPE_MOTION_DETECT` — **API 24+, but these are AOSP "wake-up trigger"
  types that in practice ship on very few devices**; `TYPE_STATIONARY_DETECT` fires 5-10 s after the
  device becomes still (5 s minimum + up to 5 s max reporting latency), `TYPE_MOTION_DETECT` is the
  complementary one-shot "started moving" trigger. Both are one-shot (re-register after each event),
  extremely low power (hub-backed), but **hardware availability is inconsistent across OEMs** —
  must have a runtime fallback.
  [Motion sensors, Android Developers](https://developer.android.com/develop/sensors-and-location/sensors/sensors_motion)
- Practical ZUPT fallback used across the PDR literature and directly implementable: rolling-window
  variance of raw/linear accelerometer magnitude below an empirical threshold ⇒ zero-velocity
  hypothesis, feed as a Kalman measurement update pinning velocity to 0 (this is exactly the role
  Weinberg-model PDR papers use ZUPT for — bounding the double-integration drift). Regular
  accelerometer polling for a variance check is far cheaper than TYPE_STATIONARY_DETECT is scarce:
  "the accelerometer uses about 10x less power than the other motion sensors" per Android's own
  sensor guidance, so a low-rate (a few Hz) accelerometer variance check is cheap even continuously.
  [Sensors overview, Android Developers](https://developer.android.com/develop/sensors-and-location/sensors/sensors_overview)
- Direct fit for this app: **this is the one place accelerometer-only ZUPT would add real,
  cheap value even without full PDR** — it can reinforce `AutoPauseDetector`'s existing
  drift/Doppler stationary decision with an independent IMU-based confirmation, tightening the
  pause-trigger without needing step detection, heading fusion, or a Kalman position filter at all.

---

## 6. Heading / bearing sources

- GNSS-derived course/bearing (`Location.getBearing()`, Doppler/track-angle based) is **the
  strongest heading source at cycling/driving speed** but **degrades and becomes unusable near
  standstill** — a moving receiver's Doppler course is meaningless below a few km/h and GNSS course
  should not be trusted once speed drops near the AutoPauseDetector's own Doppler-stationary
  threshold.
  [ArduSimple, GNSS+IMU heading fusion note](https://www.ardusimple.com/gnss-heading-imu-sensor-fusion-in-challenging-environment/)
- Magnetometer heading: usable at any speed including standstill, but degraded by magnetic
  interference (vehicles, indoor steel/rebar, electronics) — "a steady magnetic environment... is
  hard to obtain" indoors/pedestrian context per the pedestrian-heading literature; not trustworthy
  alone in a car (body magnetism).
  [Enhancing real-time heading estimation, Nature Sci Reports 2025](https://www.nature.com/articles/s41598-025-13390-9)
- Gyro-integrated heading: excellent short-term (no magnetic noise, no speed floor) but drifts
  unbounded without a periodic absolute reference (magnetometer or GNSS course) to re-anchor it —
  standard complementary/Kalman fusion of gyro (fast, drift) + mag/GNSS (slow, absolute) is the
  consistent recommendation across every source found, never one sensor alone.
- **Bearing-consistency outlier rejection**: directly transferable pattern from vehicle-tracking
  Kalman literature — Mahalanobis/chi-squared gating per sensor channel (heading gate example cited
  at χ²(1)=10.83), reported achieving heading RMS error of ~0.5-0.6° in dual-antenna GNSS/INS rigs
  (not phone-comparable directly, but the *gating technique* — reject a GPS fix whose implied
  bearing sharply disagrees with the current gyro/GNSS-course heading estimate — is a cheap,
  well-established outlier filter independent of a full Kalman rewrite).
  [Adaptive KF for vehicle heading, PMC](https://www.ncbi.nlm.nih.gov/pmc/articles/PMC10857156/)

**Fit for this app**: a lightweight version — reject/down-weight a GPS fix when its
implied point-to-point bearing deviates sharply from `Location.getBearing()`'s own recent trend (at
speeds where GNSS course is trustworthy) — is implementable as a pure function without any new
sensor at all, since bearing already comes from FLP.

---

## 7. Battery cost of continuous IMU sampling

- CPU overhead of 100 Hz vs. normal-rate IMU sampling measured at **+2% (Pixel) / +3.4% (Nexus 5X)**
  in one cited comparison (screen-rotation-detection context, not a foreground-GPS-recording
  context, but same sensor rate order of magnitude).
- One field measurement in a navigation-foreground-service scenario: continuous 100 Hz background
  IMU sampling added **~49.6 mA vs. 767.1 mA for the navigation/screen/GPS load itself — roughly
  6.5% extra current draw** on top of an already GPS+screen-heavy baseline. Cutting sample rate from
  100 Hz to 16 Hz "considerably reduced energy overhead without significantly impacting application
  performance" in the same source family.
  [general search synthesis, no single authoritative Google source found — treat as directional, not
  precise]
- `SensorManager.registerListener(listener, sensor, samplingPeriodUs, maxReportLatencyUs)` batching:
  events queue in hardware FIFO and are delivered in a batch once `maxReportLatencyUs` elapses (or
  the FIFO fills), letting the AP sleep between batches instead of waking on every sample —
  official guidance is explicit that a positive `maxReportLatencyUs` is the correct lever to cut
  interrupt-driven power draw, especially for wake-up sensors.
  [Batching, AOSP source docs](https://source.android.com/docs/core/interaction/sensors/batching)
- Practical number for this app: **step detector alone (event-per-step, hardware-backed on most
  post-2019 devices) is far cheaper than raw accelerometer/gyro streaming** — if PDR is ever built,
  prefer `TYPE_STEP_DETECTOR` + on-demand short bursts of rotation-vector (only while walking, gated
  by Activity Recognition) over continuous 50-100 Hz raw IMU capture for the life of the recording.

---

## Ranked recommendations for this app

Ordered by (expected precision gain × feasibility) for a single-developer, on-device, five-activity
GPS tracker. "Complexity" and "battery cost" are relative to the current GPS-only baseline.

### Tier 1 — do this, high value / low risk

1. **Accelerometer-variance ZUPT to reinforce `AutoPauseDetector`.**
   Gain: tightens stationary-lock, reduces the position "random walk" during a stop before the
   existing 120 s pause timer fires — directly attacks GPS jitter accumulation while stopped, which
   is one of the two things Waze/Strava visibly do worse (drifting a stationary dot). Complexity:
   low — one new pure class (rolling-variance over low-rate accelerometer samples), same style as
   `AutoPauseDetector`. Battery: negligible (accelerometer is Android's cheapest continuous sensor;
   sample at a few Hz, not 50-100 Hz). Risk: low — purely advisory input alongside the existing
   Doppler/drift signals, easy to unit-test in isolation like the rest of `recording/`.
   Sources: §5.

2. **GNSS-bearing-consistency outlier gate on stored fixes.**
   Gain: rejects/downweights individual GPS fixes whose implied bearing sharply diverges from the
   fix's own reported `Location.getBearing()` trend — a cheap, no-new-sensor filter against
   multipath spikes at cycling/driving speed (the classic "point teleports sideways then back"
   artifact). Complexity: low — pure function over already-available `Location` fields, fits
   `TrackPointProcessor`'s existing filtering role. Battery: zero (no new sensor). Risk: low, but
   only effective above the speed floor where GNSS course is meaningful (§6) — must not fire near
   walking speed/standstill, coordinate with the existing Doppler-stationary threshold.
   Sources: §6.

3. **Activity Recognition (Transition API) to gate/tune existing thresholds.**
   Gain: lets `AutoPauseDetector`/`TrackPointProcessor` use activity-appropriate parameters (e.g.
   don't apply the vehicle bearing-gate at walking speed, don't attempt inertial coasting for
   IN_VEHICLE per §3, flag ON_BICYCLE/IN_VEHICLE transitions independently of Doppler-only signals).
   Complexity: medium — new Play-services dependency + new runtime permission
   (`ACTIVITY_RECOGNITION`, API 29+) + a foreground-service-compatible registration lifecycle to
   design and test; must be treated as an *advisory second signal*, never sole authority, given the
   confirmed confusion rates (§4). Battery: low (Google explicitly designed it as low-power,
   burst-sampled). Risk: medium — new permission to justify to the user/README, on-device-only per
   research but worth a one-line explicit verification against Play services network policy before
   shipping, given the app's "no network except map tiles" guardrail.
   Sources: §4.

### Tier 2 — real value, meaningfully more engineering

4. **Straight-line/coasting GPS-outage bridge using last Doppler speed+bearing with growing
   uncertainty (not a full inertial vehicle DR model).**
   Gain: closes the "point vanishes/snaps" UX gap during a short tunnel or brief urban-canyon total
   loss, matching what Google Maps/Waze visibly do (dead-reckon a short straight coast, then
   snap/interpolate on reacquisition), for car/bike where inertial DR itself is not viable (§3).
   Complexity: medium (needs an explicit "how long to coast before giving up and just leaving a
   gap" policy, and must render as visually distinct/uncertain track). Battery: zero (uses existing
   FLP fields only). Risk: medium — a wrong coast is worse than an honest gap; must be
   conservative (few seconds cap) and never silently presented as a confirmed fix.
   Sources: §3.

5. **Step-detector-based PDR bridge for walking/running/hiking only, gated by Activity
   Recognition, with Weinberg-family step length and gyro+GNSS-course-anchored heading, fused via a
   small Kalman filter.**
   Gain: the one item with genuine "better than Strava/Waze" upside specifically for the app's
   walking/hiking use case through short GPS-denied stretches (tree canopy, narrow street canyon,
   brief tunnel/underpass on foot) — literature consistently shows PDR bridges these better than
   GPS-outage coasting for pedestrian speeds. Complexity: **high** — full pipeline (step
   detection → step length → heading fusion → Kalman position fusion) is a multi-week, well-tested
   subsystem, the single biggest lift here; `mad-location-manager`'s MIT-licensed Kalman skeleton is
   a usable structural reference but is not step-based and is effectively unmaintained — expect to
   write the step/heading/Weinberg parts from scratch, informed by the cited papers, and to give it
   the same "pure engine, heavily unit-tested" treatment as the rest of `recording/`/`stats/`.
   Battery: low if step-detector-driven (event-based, hardware-backed) rather than raw 50-100 Hz
   IMU streaming (§7) — this is a hard design constraint, not optional. Risk: medium-high —
   heading drift (~15° even in dedicated research) means real lateral error on longer bridges;
   scope it explicitly to "seconds-to-low-minutes of GPS denial," not general indoor PDR.
   Sources: §2, §7.

### Tier 3 — research-grade, not recommended for this app

6. **Vehicle inertial dead reckoning (gyro heading + accelerometer speed integration) without
   OBD/wheel-tick.** No credible source supports phone-only automotive DR holding useful accuracy
   beyond short outages; professional automotive DR products all require a wheel-speed tap. Building
   this would consume significant effort for accuracy worse than the simple coasting approach in
   item 4. **Do not build**; rely on item 4 instead. Sources: §3.

7. **Particle-filter or FGO-based GNSS/PDR fusion, camera-aided heading, or any indoor-positioning
   technique (WiFi/BLE fingerprinting, magnetic-field matching).** All are active research topics
   with no mature, license-clean, offline Android reference implementation found; disproportionate
   effort for a personal single-developer app, and several (WiFi/BLE fingerprinting-as-a-service)
   would violate the "100% on-device, no network beyond map tiles" guardrail outright if done via a
   cloud SDK (IndoorAtlas explicitly excluded on this basis). Skip.

8. **Duplicating Google's 3D-mapping-aided multipath correction.** Already shipped for free inside
   FLP for pedestrian use on Android 8+ (§1) — building an app-level equivalent (3D building-aware
   multipath rejection) would be redundant, research-grade effort for zero net gain over what FLP
   already provides automatically. Skip; verify only that the app's own `LocationRequest` priority
   doesn't inadvertently disable it (no evidence found that it can be disabled by request
   parameters — treat as always-on when eligible).
