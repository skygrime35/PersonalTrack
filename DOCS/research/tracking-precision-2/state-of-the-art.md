# State of the art: most accurate GPS trace achievable on-device, no correction streams (2026)

> Agent research snapshot, 2026-09-23 -- not maintained documentation. Source for the 0.20.0 revert recorded in AGENTS/adr/0005-tracking-precision-pipeline.md ("Superseded in part (0.20.0)"); on divergence, the code and AGENTS/ win.

Constraints assumed throughout: 100% on-device, only network calls are map tiles, no NTRIP/RTK/PPP
correction stream, no cloud processing. This rules out RTK against a base station, PPP with
downloaded precise orbit/clock products, and Galileo HAS corrections delivered over the internet.
It does NOT rule out information broadcast for free inside the GNSS signal itself (broadcast
ephemeris, and in principle Galileo HAS-over-E6 signal-in-space — see caveat in Q2).

---

## 1. Research frontier 2022-2026 (Google Smartphone Decimeter Challenge / ION GNSS+)

**Confidence: high for the competition facts and standings, medium for exact ablation numbers
without corrections (few papers isolate this cleanly).**

- GSDC is run on real driving datasets (2021, 2022, 2023-24) with **no base station and no
  precise orbit/clock products** — Google's own baseline and nearly all competitors use
  **broadcast ephemeris only**. This makes GSDC the closest public benchmark to "no corrections,"
  though most winning solutions are offline batch processing on a PC (MATLAB/Python/C++), not an
  on-phone real-time pipeline. [github.com/chadloh/GoogleDecimeterChallenge]
- **Baseline vs winners (2021-2022 challenge, from public writeups):** Google's baseline WLS
  ≈ 9.24 m (mean/CEP-style score); a plain Kalman filter ≈ 3.46 m; an "advanced" Kalman filter
  ≈ 2.70 m; strong leaderboard entries around 2.8 m at rank ~26; the winning factor-graph
  optimization (FGO) solutions pushed below that. [gpsworld.com "Smart ways to improve smartphone
  location accuracy"; chadloh/GoogleDecimeterChallenge]
- **Winning method lineage:**
  - 2021 and 2022: **factor graph optimization (FGO)** won 1st place both years — "Global
    Optimization of Position and Velocity by Factor Graph Optimization" (2021) and its 2022
    successor, using pseudorange + Doppler + robust loss (sliding-window FGO tolerates outliers
    better than a point-in-time WLS/EKF). [researchgate.net/publication/355235860]
  - 2023-24: an **EKF-smoother-based system won 1st place** (Mitsubishi Electric team), the first
    time GSDC accuracy dropped under ~1 m; FGO (gtsam_gnss, open source) took **2nd place**; a
    "two-step accurate velocity estimation" method took 3rd. [mitsubishielectric.com/our-stories;
    researchgate.net/publication/384954568; researchgate.net/publication/384953170]
  - Common thread across all placements: **carrier-phase-derived velocity (TDCP: time-differenced
    carrier phase) and Doppler are what move the needle**, not just more sophisticated position
    filtering. The 1st-place 2022 paper title is literally "Two-Step Optimization of Velocity and
    Position Using Smartphone's Carrier Phase Observations."
    [researchgate.net/publication/364602532]
- **Which ingredients survive with NO base station / NO precise products** (i.e., what these
  methods actually rely on that a fully offline phone app can reproduce):
  - **Doppler-derived velocity** — always available, low noise, immune to atmospheric/orbit
    errors that dominate absolute pseudorange error; used everywhere as a cheap, correction-free
    accuracy source.
  - **TDCP (time-differenced carrier phase) velocity** — needs *continuous* ADR (accumulated
    delta range) between epochs, i.e., "Force Full GNSS Measurements" (duty-cycling off); an
    ablation in one GSDC-adjacent paper found TDCP-based velocity correction gave a **31-68%
    accuracy improvement** over Doppler-only in the tested scenarios (exact baseline/method
    dependent, treat as an order-of-magnitude figure, not a universal constant).
    [ouci.dntb.gov.ua "Reliable velocity determination through GNSS TDCP/Doppler combination"]
  - **Robust loss functions** (Huber, Cauchy, switchable pseudorange, "solution separation") to
    down-weight multipath/NLOS pseudoranges instead of hard-rejecting them — used by essentially
    every top-placing GSDC solution; this survives perfectly without any external correction
    because it only touches how the phone's own measurements are weighted.
  - **Forward-backward (RTS) smoothing** — free accuracy from having the whole trip available
    post-hoc; does not require corrections, only that raw measurements (or even just the fixes)
    were logged.
  - What does **not** survive without a base station/precise products: **absolute** sub-meter
    accuracy from ambiguity-resolved carrier-phase RTK; atmospheric delay cancellation; that is
    reserved for the correction-stream methods this app explicitly excludes.
- **Open implementations:**
  - `gnss_lib_py` (Stanford NavLab) — Python library to parse/process GSDC and Android
    `GnssMeasurement`/GNSSLogger data, includes WLS baseline, recommended raw-measurement filters,
    fault detection/exclusion (greedy EDM FDE). Desktop/Python, not Android on-device.
    [github.com/Stanford-NavLab/gnss_lib_py; arxiv.org/pdf/2404.08854]
  - RTKLIB **demo5** fork — widely used for smartphone raw GNSS post-processing (SPP, RTK, PPK);
    "Single" (SPP) mode is the no-correction case. C, runs on PC or could in principle be
    cross-compiled, but no maintained Android on-device build is in common use.
    [ncbi.nlm.nih.gov/pmc/articles/PMC9144685]
  - `taroz/gsdc2023` — GSDC 2023 solution, **FGO via GTSAM** ("gtsam-gnss"), MATLAB wrapper,
    scored 0.789 m public / 0.928 m private on the Kaggle leaderboard (2nd place overall).
    Desktop/MATLAB. [github.com/taroz/gsdc2023]
  - `gtsam_gnss` / "Open-Source Factor Graph Optimization Package for GNSS" (arXiv 2502.08158) —
    generalizes the above into a reusable GTSAM-based package: pseudorange, Doppler, TDCP, IMU
    factors, robust error models; explicitly built for standalone/broadcast-ephemeris use (no
    correction stream required); supports post-processing and, per the paper, is structured to
    allow real-time use, but no confirmed shipped Android app.
  - GTSAM 4.3 itself added first-class GNSS factors (pseudorange, differential pseudorange,
    carrier phase, RTK double-difference, PPP-style, Doppler/range-rate) — the building blocks for
    all of the above are now in mainline GTSAM, not just competition-specific forks.
    [github.com/borglab/gtsam/releases/tag/4.3.0]
  - **`GNSS Compare`** (TU Delft-adjacent, TheGalfins) — the one implementation that actually runs
    **on-device, real-time, on Android**, using raw `GnssMeasurement`s with WLS and EKF estimators;
    open source, Play-Store-distributed research app. This is the closest existing proof that
    phone-side WLS/EKF on raw measurements is practical as a background Android service.
    [github.com/TheGalfins/GNSS_Compare; insidegnss.com/compare]
- **Bottom line for Q1:** the frontier's winning recipe without corrections is: pseudorange (robust
  weighting) + Doppler + TDCP-when-available, fused in an FGO or EKF/RTS-smoother, achieving
  **roughly 1-3 m class accuracy on good/average urban driving** (sub-1 m in the best 2023-24
  entries, which is still using only broadcast ephemeris) versus **~9 m for Android's naive
  chipset baseline**. This is a 3-9x error reduction achievable in principle without any
  correction stream — but note these are competition-optimized offline solutions tuned to
  specific datasets, not out-of-the-box guarantees for arbitrary walking/cycling/car trips on
  arbitrary phones.

---

## 2. What raw GNSS measurements buy an app on-device, offline

**Confidence: high on the mechanics, medium-high on the accuracy-gain estimate, high on the
verdict.**

- Android exposes `GnssMeasurement` (pseudorange via `receivedSvTimeNanos`/clock state,
  pseudorange rate via `pseudorangeRateMetersPerSecond`, and accumulated delta range/ADR for
  carrier phase) since Android 7, broadly available since ~Android 9-12.
  [developer.android.com/develop/sensors-and-location/sensors/gnss]
- **>90% of Android phones expose raw measurements** at all, but individual fields — especially
  **ADR/carrier phase — are optional and chipset-dependent**; must be runtime-detected per device.
- **Duty cycling is the practical blocker for carrier phase.** By default the chipset duty-cycles
  the RF front end to save power, which resets/breaks ADR continuity every cycle. The Android 9+
  developer option **"Force Full GNSS Measurements"** disables duty cycling, at a real battery
  cost, and is required for continuous ADR / usable TDCP. Since Android 12 this is also exposed as
  an in-app-settable flag, meaning an app *can* request it without asking the user to dig into
  Developer Options — but battery drain becomes the app's responsibility to manage (e.g., only
  during active recording, not idle background tracking).
  [barbeau.medium.com/gnss-interrupted; groups.google.com/g/gpstest_android]
- **Which phones deliver continuous ADR:** mainly recent flagship phones — Pixel devices and other
  non-Qualcomm-baseband flagships are frequently cited as reliable; broad Qualcomm-chipset support
  varies by firmware/OEM and is not guaranteed. No authoritative, current (2026) compatibility list
  was found; practical answer is **runtime capability detection is mandatory**, there is no static
  allowlist an app can trust.
- **Realistic gain of a phone-side WLS/EKF over the chipset's own fusion location:**
  - The chipset's fused `Location` output (what `FusedLocationProviderClient`/`LocationManager`
    normally returns) already includes vendor-tuned Kalman/particle filtering, often blending
    GNSS with IMU/barometer and even proprietary map-matching-like heuristics on some OEMs. A
    naive phone-side WLS on raw pseudoranges **without corrections is not guaranteed to beat
    this** — several papers note smartphone raw measurements are noisier than dedicated
    receivers (higher CN0 floor, half-cycle ambiguities, frequent cycle slips), and a plain
    least-squares fix can be *worse* than the vendor fix in weak-signal conditions.
    [ncbi.nlm.nih.gov/pmc/articles/PMC9788430 "Inherent Limitations of Smartphone GNSS
    Positioning"]
  - The gain shows up specifically from **Doppler-derived velocity/heading** (nearly free, low
    noise, no corrections needed) and, if ADR is continuous, **TDCP velocity** — these are
    genuinely hard to get from the plain `Location` API (`speed`/`bearing` fields exist but are
    themselves chipset-fused and of unknown internal quality), so a raw-measurement pipeline adds
    real, independently-derived velocity information a pure `Location`-fix post-processor cannot
    fabricate.
  - Absolute position accuracy gain from a phone-side WLS/EKF alone (no corrections) over the
    stock fix is credibly in the **"maybe 20-40% RMS in good sky view, unclear-to-negative in
    urban canyon"** range based on the literature reviewed — no source gave a clean, generalizable
    percentage for this specific comparison (stock fused fix vs. phone-side raw-WLS, zero
    corrections); treat this figure as an informed estimate, not a citation.
- **Is it worth it for a single-developer app? Verdict: NO for full raw-measurement WLS/EKF
  pipeline; PARTIAL YES for the two cheapest ingredients.**
  - Building and validating a raw-pseudorange WLS/EKF fusion engine (ephemeris decode, ionosphere/
    troposphere models, cycle-slip detection, per-chipset quirks) is a multi-month effort that
    replicates GNSS-Compare/RTKLIB-class software, for a gain that is **not reliably better than
    the phone's own fused location** absent corrections, and adds real battery/engineering risk
    (Force Full GNSS Measurements drains battery, raw measurement quality varies wildly by
    device, requires per-device fallback logic).
  - The two ingredients worth taking: **(a)** read `Location.getSpeedAccuracyMetersPerSecond()`/
    `getBearingAccuracyDegrees()`/`getSpeed()`/`getBearing()` — already chipset-derived Doppler-
    quality velocity, free, no raw-measurement API needed at all — and use them as an extra
    measurement channel in a post-processing smoother (§3); **(b)** if ever revisited, a much
    narrower experiment would be logging raw `GnssMeasurement` **only to compute Doppler-based
    velocity** (skip carrier phase, ephemeris decoding, and position solving entirely) as a
    supplementary smoother input — far smaller scope than a full WLS/EKF position engine.
  - Recommendation: **do not build phone-side raw-measurement positioning.** Spend the complexity
    budget on post-processing the `Location` fixes already being recorded (§3), which captures
    most of the achievable gain (RTS smoothing, robust weighting, Doppler use) at a fraction of
    the engineering and battery cost, and does not depend on per-chipset raw-measurement quirks.

---

## 3. Post-processing a stored trip (Location fixes only)

**Confidence: high on technique names and general behavior, medium on quantified improvement
(few papers isolate "smoother on Location-fix-only data," most work with raw pseudoranges).**

- **RTS (Rauch-Tung-Striebel) smoother** as the core: run a forward Kalman/EKF pass with a motion
  model (constant-velocity or constant-turn-rate, see below), using `speed`/`bearing` as a direct
  velocity measurement (with `speedAccuracyMetersPerSecond`/`bearingAccuracyDegrees` as the
  measurement noise, when the device supplies them — not all do, needs a fallback), then a
  backward RTS pass. Standard, mature technique — "goes beyond causal filtering by using the
  whole trip," free accuracy since real-time is not required.
  [emergentmind.com/topics/rauch-tung-striebel-smoother]
- **Robust smoothing (Huber/Cauchy) instead of hard gates, inside the smoother:** an "Adaptive RTS
  Smoother" (ARTSS) using **Huber M-estimation** on the forward-pass innovations to modulate the
  backward smoothing gain — directly the pattern recommended here (down-weight, don't discard).
  Quantified result: **up to 48.05% 3D positioning-accuracy improvement for a land vehicle** and
  31.07% for a marine (shipborne) case vs. a standard ESKF, in a GNSS/INS integration context.
  Huber threshold set to the standard 1.345 (95% efficiency under Gaussian noise while resisting
  heavy-tailed outliers). [pmc.ncbi.nlm.nih.gov/articles/PMC13363949; doi.org/10.3390/s26134107]
  This is INS-aided, not GNSS-only-fix-based, so the exact percentage will not transfer 1:1 to a
  Location-fix-only smoother, but it's strong evidence for the *mechanism* (Huber-weighted
  smoothing beats hard-gated filtering) directly relevant to Q4.
- A closely related recent method: **"Trajectory Reconstruction through a Gaussian Adaptive
  Selective Outlier Rejecting Smoother"** — models measurement covariance adaptively (e.g. via a
  Gamma distribution on the noise scale) to suppress outliers *within* the smoother rather than a
  binary accept/reject gate — same philosophy, worth reading as a second robust-smoothing
  reference. [arxiv.org/pdf/2410.20411]
- **Variable-lag / fixed-lag smoothing:** literature on IMM (interacting multiple model) with
  fixed-lag smoothing shows lower RMSE than plain IMM filtering when latency constraints are
  relaxed — directly applicable since this app smooths a *finished* trip, i.e., unlimited lag
  (equivalent to full RTS) is available and strictly dominates any fixed-lag choice; fixed-lag is
  only relevant if you wanted a "live preview" smoothed track during recording.
  [mathworks.com trackingIMM smoothing doc; general IMM/fixed-lag literature]
- **Constant-velocity (CV) vs constant-turn-rate (CT) motion models:** a CV-only smoother
  under-fits cornering (introduces lag/overshoot at turns — the classic Kalman-filter "cutting the
  corner" artifact); a CT or IMM (mixture of CV + CT, switching per-segment) model tracks turns
  much better. For this app's three activity modes (walking, cycling, car), a pragmatic choice is
  an **IMM with 2 models (CV, CT)** or, more simply, a **CV model with a much lower process-noise
  ceiling for walking** (low max acceleration/turn-rate) and higher for car (higher speed, tighter
  turns at intersections) — full IMM is the "correct" academic answer but adds real implementation
  complexity for uncertain marginal gain at pedestrian speeds where turn dynamics are mild.
  [ncbi.nlm.nih.gov/pmc/articles/PMC4003991 "Constant Speed Changing Rate and Constant Turn Rate
  Model"]
- **Spline / Gaussian-process smoothing:** viable alternative or complement to RTS — a GP or
  penalized-spline fit through the fixes (weighted by accuracy) gives a smooth, twice-differentiable
  trajectory without an explicit motion model; less literature quantifying it specifically for
  GNSS traces was surfaced in this pass, treat as a lower-confidence but reasonable engineering
  option, mainly attractive if map-matching or curvature-based analytics (e.g. detecting turns)
  are also wanted downstream.
- **Map-matching (optional):** Newson & Krumm's HMM map-matcher (2009, the foundational method,
  still the reference baseline nearly all later work builds on) explicitly models GPS noise as
  Gaussian and finds the most likely road path; reported to work "perfectly" up to a 30 s sample
  period and "reasonably" up to 90 s. [dl.acm.org/doi/10.1145/1653771.1653818] For this app:
  strictly a **cycling/car-only, road-network-only** technique — inapplicable to walking off-road,
  hiking, or any off-network activity, so it must be optional/activity-conditional, never a
  default transform of the stored trace (it would silently snap off-road walking tracks onto
  nearby roads, a correctness bug for a tracker whose job is recording the *actual* path).
- **Quantified improvement vs raw fixes, where literature gives numbers:**
  - Huber-weighted adaptive RTS vs standard EKF/ESKF: **~30-48% 3D accuracy improvement**
    (GNSS/INS context, directionally transferable).
  - TDCP/Doppler-aided velocity correction inside a smoother: **~31-68%** improvement over
    Doppler-only baseline in the cited ablation (again, competition/GNSS-raw context, not a
    Location-fix-only number).
  - No source gives a clean number for "RTS-smooth Android `Location` fixes only, no raw
    measurements" — this is the actual shape of this app's post-processing problem, and it is
    under-studied in the literature relative to raw-GNSS smoothing. The expected gain has to be
    treated as an engineering estimate extrapolated from the adjacent, better-studied cases above,
    not a directly cited number. Recommend validating empirically once implemented, e.g., by
    walking/driving a route with known ground truth (a mapped road, a track with known geometry).

---

## 4. Record-time filtering: hard gates vs. store-everything-and-weight

**Confidence: medium — mechanism is well-established engineering consensus and directly supported
by the Huber-smoother literature above; no single source was found that quantifies "chord/lost
corner" artifacts specifically for consumer GPS tracking apps (this is largely tribal/product
knowledge in the fitness-tracking space, e.g., Strava/Garmin corner-cutting complaints, not a
peer-reviewed metric).**

- Mechanism, well supported by the literature reviewed:
  - A **hard accuracy/chi-square/min-displacement gate at record time is a one-shot, irreversible
    decision** made with only *past* information (causal filtering) — it cannot know that a later
    fix will resolve the ambiguity, and it permanently discards a data point.
  - The chi-square/innovation-gate literature explicitly documents the failure mode: **"the
    sensitivity of the residual chi-square test is poor when faults disappear"**, and in poor
    geometry (urban canyon, tree cover — exactly the conditions producing the worst fixes) **"the
    lack of redundant fault-free measurements poses a great challenge for detecting and isolating
    faulty measurements"** — i.e., gates are least reliable exactly when they are needed most,
    producing both false rejections of genuinely good-but-unusual fixes (a sharp real turn looks
    like an outlier) and false acceptances of bad ones.
    [doi.org/10.3390/rs15010099; general urban-canyon GNSS FDE literature]
  - When a fix is **dropped**, the app (or any downstream renderer/smoother) has no choice but to
    interpolate across the gap — a straight chord between the two surviving fixes. On a curve,
    switchback, or corner, this manifests as exactly the artifact described in the task: **lost
    corners, cut switchbacks, straightened curves** — the app is silently rewriting the geometry of
    the trip, not just adding noise.
  - When a fix is **kept and down-weighted** (large `accuracy` value → large measurement
    covariance in the smoother), the smoother still uses its bearing/speed/position *information
    content* — even a bad fix usually still points roughly the right direction — while
    contributing little pull on the final estimate. The Huber/adaptive-covariance results above
    (§3) are the direct, quantified evidence that this "downweight, don't discard" approach beats
    a threshold-based hard rejection by a wide margin (30-48%) in a comparable EKF/smoother
    setting.
  - Corollary: **min-displacement filters** (drop a fix if it didn't move more than N meters from
    the last kept one) are a *different* and generally *safer* class of gate — they discard
    redundant stationary noise, not directional information, and do not by themselves create
    chords on a moving trajectory. They are more defensible at record time than accuracy/chi-square
    gates, but still strictly worse than "keep everything, let the smoother's process-noise model
    handle near-stationary segments" if storage is not a real constraint (and for a GPS logger,
    storing a few hundred bytes per fix for a multi-hour trip is negligible).
- **Verdict for Q4:** the literature and the mechanism both point the same way — **prefer
  store-everything + weight-by-accuracy + smooth-later over hard record-time gates.** The one
  legitimate exception is a **sanity ceiling** (e.g., discard a fix only if `accuracy` is
  absurdly bad, on the order of hundreds of meters to kilometers — clearly a chipset glitch, not
  informative even down-weighted) — this is not really a "quality" gate, it's a data-corruption
  guard, and should use a very loose threshold so it essentially never fires on real GNSS noise.

---

## 5. Recommended pipeline, ranked by expected gain per unit of complexity

Ranking rationale: value = (accuracy/robustness gain) / (engineering + battery + maintenance
cost), given a single-developer, on-device-only, no-corrections constraint.

| Rank | Piece | Where | Expected gain | Complexity | Known failure modes |
|---|---|---|---|---|---|
| 1 | **Record everything; drop nothing except a loose sanity ceiling** (e.g. accuracy > ~500 m-1 km) | Record time | Prevents chord/corner-cutting artifacts entirely (§4); near-zero cost since storage is cheap | Very low — remove/relax existing hard gates if any exist | A too-tight sanity ceiling reintroduces the chord problem; verify no existing gate is stricter than this |
| 2 | **Store per-fix accuracy fields already available** (`accuracy`, `speedAccuracyMetersPerSecond`, `bearingAccuracyDegrees`) — this app already does per its own schema | Record time | Enables all downstream weighting; without it, robust smoothing is impossible | Very low (already in scope per the task's own field list) | Some devices report 0 or unrealistic accuracy values — must clamp/sanitize, not trust blindly |
| 3 | **RTS smoother, CV (or CV+CT) motion model, `speed`/`bearing` as extra measurements** | Post-processing | Core accuracy win; free (whole trip available); directly recovers Doppler-quality velocity without touching raw GNSS APIs | Medium — standard, well-documented algorithm, but needs careful tuning of process/measurement noise per activity mode (walk/bike/car) | Over-smoothing at low speed (walking) can wash out real small-scale path detail (e.g. a zigzag on a trail); under-tuned process noise causes lag on sharp turns |
| 4 | **Robust (Huber) weighting inside the RTS smoother instead of hard record-time gates** | Post-processing | The best-evidenced single lever in this report: ~30-48% accuracy improvement in comparable EKF/smoother settings (§3) | Medium — one extra weighting function on top of #3, well-documented (Huber threshold 1.345 standard) | Wrong threshold under- or over-trusts outliers; needs testing across activity modes since GNSS noise character differs a lot between open-sky cycling and dense-urban walking |
| 5 | **Activity-mode-aware process noise / optional CT or 2-model IMM** | Post-processing | Fixes corner-cutting/lag specifically on turns (car intersections, switchback trails) — a real but secondary artifact vs #3-4 | Medium-high — IMM adds real implementation and testing surface for a narrower benefit than #3-4 | If activity mode is misdetected, wrong dynamics model is applied and turns get worse, not better; consider starting with a single CV model with mode-dependent noise ceilings before building full IMM |
| 6 | **Optional map-matching for cycling/car only, applied as a separate derived/display layer, never overwriting the stored raw trace** | Post-processing, opt-in | Visually cleans up road-network trips; zero benefit and actively harmful (silently wrong) for walking/off-road | Medium (well-known HMM algorithm, Newson & Krumm is the standard reference) | Must never be applied unconditionally — snaps off-road walking onto nearby roads; needs offline road-network data (additional storage/维护), and needs to be clearly a "view," not a mutation of ground-truth fixes |
| 7 | **NOT recommended: on-device raw-`GnssMeasurement` WLS/EKF position engine (own pseudorange solver)** | Would be record+post-process | Not reliably better than the phone's already-fused `Location` fix without corrections (§2); real risk of being worse in weak signal | Very high — multi-month effort, per-chipset quirks, ephemeris decoding, cycle-slip handling | Battery cost of "Force Full GNSS Measurements"; wildly inconsistent raw-measurement quality/availability across the Android device fleet; best available open reference (GNSS Compare) is a research app, not production-hardened |
| 8 | **NOT recommended (out of scope by constraint): raw Doppler-only extraction as a smoother input, without full position solving** | Record time (narrow) | Marginal extra velocity-quality gain over already-available `speed`/`speedAccuracy` fields, for real added complexity | High relative to its narrow benefit | Given `Location.speed`/`speedAccuracy` are already chipset-Doppler-derived on most devices, the marginal gain of hand-rolling this from raw measurements is likely small and hard to verify without a receiver-grade ground truth; only worth revisiting if #3-4 prove insufficient in real trips |

**Overall recommended pipeline for this app:**
1. Keep recording every fix (already the case if no hard accuracy gate exists — verify).
2. Post-process each finished trip with an **RTS smoother** using position + speed/bearing (with
   their accuracy fields as measurement noise) and a simple **CV model with activity-mode-tuned
   process noise** (start here, defer full IMM).
3. Add **Huber-weighted robust smoothing** on top — this is the single highest-evidence lever
   found in this research and is a relatively small addition once the RTS smoother exists.
4. Treat **map-matching as a separate, opt-in, cycling/car-only display transform**, never a
   mutation of the stored trace.
5. **Do not build a raw-GNSS position engine.** The evidence does not support it being worth the
   cost without a correction stream, which this app explicitly forgoes.

---

## Sources (consolidated)

- ION GNSS+ / Smartphone Decimeter Competition overview: https://www.ion.org/gnss/googlecompetition.cfm
- 1st place 2021/2022 (FGO): https://www.researchgate.net/publication/355235860 ,
  https://www.researchgate.net/publication/364602532
- 2nd place 2023-24 (gtsam_gnss FGO): https://www.researchgate.net/publication/384954568 ,
  https://arxiv.org/pdf/2502.08158 , https://github.com/taroz/gsdc2023
- 1st place 2023-24 (EKF smoother, sub-1m): https://www.mitsubishielectric.com/our-stories/articles/news-50/
- 3rd place 2023-24: https://www.researchgate.net/publication/384953170
- Baseline/KF/AKF scores: https://www.gpsworld.com/smart-ways-to-improve-smartphone-location-accuracy/ ,
  https://github.com/chadloh/GoogleDecimeterChallenge
- gnss_lib_py: https://github.com/Stanford-NavLab/gnss_lib_py , https://arxiv.org/pdf/2404.08854 ,
  https://gnss-lib-py.readthedocs.io/en/latest/tutorials/parsers/tutorials_google_decimeter_notebook.html
- RTKLIB demo5 / smartphone SPP accuracy: https://www.ncbi.nlm.nih.gov/pmc/articles/PMC9144685/
- GTSAM GNSS factors: https://github.com/borglab/gtsam/releases/tag/4.3.0 ,
  https://github.com/weisongwen/GraphGNSSLib , https://github.com/inuex35/tightly-coupled-gnss-imu-fgo
- Android raw measurements / duty cycling: https://developer.android.com/develop/sensors-and-location/sensors/gnss ,
  https://barbeau.medium.com/gnss-interrupted-the-hidden-android-setting-you-need-to-know-d812d28a3821 ,
  https://groups.google.com/g/gpstest_android/c/UDVDd1ctX1Q
- Smartphone GNSS inherent limitations: https://www.ncbi.nlm.nih.gov/pmc/articles/PMC9788430/
- GNSS Compare (on-device Android WLS/EKF): https://github.com/TheGalfins/GNSS_Compare ,
  https://insidegnss.com/compare/
- Adaptive Huber RTS smoother (ARTSS): https://pmc.ncbi.nlm.nih.gov/articles/PMC13363949/ ,
  https://doi.org/10.3390/s26134107
- Gaussian adaptive selective outlier-rejecting smoother: https://arxiv.org/pdf/2410.20411
- TDCP/Doppler velocity ablation: https://ouci.dntb.gov.ua/en/works/7BYyoZJ9/ ,
  https://pmc.ncbi.nlm.nih.gov/articles/PMC9655395/
- IMM / fixed-lag / constant turn-rate models: https://www.mathworks.com/help/fusion/ug/smooth-trajectory-estimation-of-trackingIMM-filter.html ,
  https://www.ncbi.nlm.nih.gov/pmc/articles/PMC4003991/
- Map matching (Newson & Krumm): https://dl.acm.org/doi/10.1145/1653771.1653818 ,
  https://www.microsoft.com/en-us/research/wp-content/uploads/2016/12/map-matching-ACM-GIS-camera-ready.pdf
- Chi-square gate limitations in urban canyon: https://doi.org/10.3390/rs15010099 ,
  https://doi.org/10.3390/rs14184641
- Galileo HAS (context/caveat, not usable under this app's constraints as an internet-delivered
  correction, and E6 signal-in-space decoding is not standard on consumer Android chipsets):
  https://galileognss.eu/how-to-access-raw-gnss-measurements-on-smartphones/ ,
  https://www.mdpi.com/2673-4591/54/1/16
