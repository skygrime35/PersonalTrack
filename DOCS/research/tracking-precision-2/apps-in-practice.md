# GPS track recording in practice, 2025-2026: what real apps actually do

> Agent research snapshot, 2026-09-23 -- not maintained documentation. Source for the 0.20.0 revert recorded in AGENTS/adr/0005-tracking-precision-pipeline.md ("Superseded in part (0.20.0)"); on divergence, the code and AGENTS/ win. Scratchpad paths it cites no longer exist.

Context: PersonalTrack switched from FusedLocationProviderClient (FLP, PRIORITY_HIGH_ACCURACY) to
raw `LocationManager.GPS_PROVIDER` plus a stack of app-side quality gates, and traces got worse
(jumpier, more battery-hungry). This report checks that decision against what shipped,
well-regarded Android track recorders actually do, in source code and official docs, not in
theory.

## Headline finding

**Every FOSS app that has the option uses FLP (Google Play services) by default and falls back to
raw `LocationManager` only when Google Play services is unavailable (F-Droid/de-Googled builds,
Huawei/HMS devices) — never because raw GPS is more accurate.** The apps that use raw
`LocationManager` unconditionally (OpenTracks, GPSLogger) do so for licensing/distribution
purity (F-Droid forbids proprietary Play-services dependencies), and both ship with materially
weaker fix-quality logic (a single static accuracy threshold, no jump/outlier gate) than
PersonalTrack already has — i.e. they are not counter-examples of "raw GPS done well", they are
apps that accepted a rawer, noisier signal as the price of their distribution constraint. This
directly explains why PersonalTrack's move to raw GPS_PROVIDER made things worse: it opted into
the F-Droid-app tradeoff without having the F-Droid apps' reason to make it, while adding
record-time rejection gates that fight the very jitter FLP would have suppressed for free.

---

## 1. App-by-app table

| App | Location API (preferred/default) | Fallback | Interval requested | Record-time filter | What's stored | Post-processing | Confidence |
|---|---|---|---|---|---|---|---|
| **Organic Maps** (2025) | `FusedLocationProviderClient`, `Priority.PRIORITY_HIGH_ACCURACY`, `setWaitForAccurateLocation(true)`, `Granularity.GRANULARITY_PERMISSION_LEVEL` | `AndroidNativeProvider`: queries **every** enabled native provider (`fused`\*, `network`, `gps`) in parallel, prefers AOSP `FUSED_PROVIDER` when present — only used when Play services unavailable | **100 ms** request interval for track recording (`INTERVAL_TRACK_RECORDING`); 100 ms while following on map, 3000 ms when not following | none visible at the location-provider layer in the reviewed files (accuracy handling is downstream) | not reviewed in this pass | not reviewed in this pass | VERIFIED-IN-SOURCE |
| **OsmAnd** (2025) | `GmsLocationServiceHelper`: `new LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 100).build()` — i.e. FLP, HIGH_ACCURACY, **100 ms** interval | `AndroidApiLocationServiceHelper` (raw `LocationManager.requestLocationUpdates(GPS_PROVIDER, 0, 0, listener)`) or `HMDLocationServiceHelper` (Huawei) — selected via a user-visible `LOCATION_SOURCE` setting, GMS the default path in the code's ordering | 100 ms (FLP path) / 0 ms i.e. as-fast-as-delivered (native path) | `SavingTrackHelper.shouldRecordLocation()`: static accuracy gate `SAVE_TRACK_PRECISION=50m`, time gate `SAVE_TRACK_INTERVAL=5000ms`, min-distance/min-speed gates disabled (0) by default | every fix passing the gate, at up to 1 fix/5s by default | MSL/geoid altitude correction (Android 14 `hasMslAltitude()` gated at ≤10m vertical accuracy, else bundled geoid grid); no position Kalman (the in-app "Kalman filter" smooths only compass heading) | VERIFIED-IN-SOURCE (this pass: `GmsLocationServiceHelper.java`, `AndroidApiLocationServiceHelper.java`, `OsmandApplication.java:446-451`; filter details reused from prior research pass on `OsmAndLocationProvider.java`/`SavingTrackHelper.java` already in this scratchpad) |
| **OpenTracks** (2025-2026, main branch) | **Raw `LocationManager.GPS_PROVIDER` only**, via `androidx.core.location.LocationManagerCompat`/`LocationRequestCompat`, `QUALITY_HIGH_ACCURACY`, `setMaxUpdateDelayMillis(0)` (no batching) — **no FLP code path exists in the app at all** | none (single path) | `PreferencesUtils.getMinSamplingInterval()` (user pref, default 0 = as fast as GPS_PROVIDER delivers, effectively chipset-rate ~1Hz) | `Position.fulfillsAccuracy()`: single static horizontal-accuracy threshold, default 50m (10-2000m selectable); no jump/speed gate anywhere in the app | every fix that clears the accuracy gate and the `recording_distance_interval` (default 10m) min-displacement gate | barometer-derived altitude gain/loss (independent of GPS altitude, 3m noise floor, 0.3 exponential smoothing); no Kalman/WLS on position | VERIFIED-IN-SOURCE (`GpsInternal.java`, `GpsHandler.java` fetched this pass; other constants reused from prior research pass, files still in scratchpad) |
| **GPSLogger for Android** (mendhak) | **Raw `LocationManager` only** (GPS/Network/Passive listeners run in parallel) | none — FLP support is an **open, unimplemented feature request** ([issue #1264](https://github.com/mendhak/gpslogger/issues/1264)), blocked specifically because FLP requires proprietary Play-services code, which conflicts with F-Droid distribution | duty-cycled: `MINIMUM_INTERVAL=60s` default, GPS radio started fresh each cycle, `ABSOLUTE_TIMEOUT=120s` | static accuracy threshold `MINIMUM_ACCURACY=40m`, hardcoded implausible-speed guard `357 m/s`, optional "retry/best-of-window" | best/first fix passing the gate within the retry window | none | VERIFIED-IN-SOURCE (prior research pass, files in scratchpad) + this pass confirms via issue #1264 that raw-`LocationManager`-only is a **distribution constraint, not an accuracy choice** |
| **Locus Map** (closed-source core, docs public) | **FLP by default**: "Google Services assisted location" setting, documented as "more stable and battery efficient... on some devices" | raw GPS ("GPS accuracy circle", "Min accuracy" cutoff) when Google services assistance is turned off | "GPS update interval" user-configurable, values >60s explicitly flagged as battery-saving (i.e. shorter is the accuracy-oriented default) | "Min accuracy" threshold (GPS deactivates below it); selectable altitude filter strength none→"ultra heavy" | not published | barometer-primary altitude with periodic (~hourly) GPS/SRTM recalibration; optional SRTM-replaces-GPS mode | DOCUMENTED (docs.locusmap.eu, help.locusmap.eu) |
| **Strava** (Android, closed) | Not independently confirmed in this pass (no APK teardown found); industry consensus and Strava's own "stuck point" language are consistent with FLP-class continuous fixes, not raw GPS | n/a | Segment-matching docs state the app "records every 3-4 seconds" | not published | not published (raw stream, since server-side "Correct Distance" re-derives from it) | **Server-side, post-upload**: GPS-based distance recomputed with **smoothing to remove outlier points** when no wheel-sensor "ground speed" distance stream exists; elevation from barometer where available, else matched against Strava's own **crowdsourced elevation basemap** (built from other users' barometric uploads) rather than raw GPS altitude | DOCUMENTED (support.strava.com articles: "How Distance is Calculated", "Why is my Activity's Distance Different"); interval figure is DOCUMENTED via a third-party segment-matching explainer, not a Strava engineering source — lower confidence |
| **Garmin Connect** (phone-recorded activities) | Not published | n/a | not published | not published | not published | Elevation gain/loss "filtered" server- and device-side to "get rid of junk data" (Garmin's own wording); `Auto`/`Altimeter Only`/`Barometer Only` mode on barometric devices; automatic server-side elevation correction for non-barometric devices | DOCUMENTED (Garmin support docs, prior research pass) |
| **Komoot** | Not published | n/a | not published | not published | not published | Explicitly states it "analyzes and processes GPS data by means of especially developed algorithms", named goals: remove "virtual inclines", handle "significant jumps in the GPS signal" (their own phrase — i.e. GPS jump correction is treated as a **display/analysis-time correction problem**, not solved by rejecting fixes at record time) | DOCUMENTED (support.komoot.com) |
| **Google Maps / Android platform itself** | FLP, always (it is the reference implementation) | n/a | not user-facing | n/a | n/a | **"3D mapping aided corrections"**: on-device (inside Play services), combines raw GPS measurements with cached 3D building-model tiles (~20MB/city, 3,850+ cities) and machine learning to resolve multipath/NLOS "wrong-side-of-the-street" error; v2 (Dec 2020, Pixel 5/4a 5G, then Android 8+ broadly) cut this error class by ~75%. **Fully automatic through FLP — no app code changes needed.** | VERIFIED-IN-SOURCE (android-developers.googleblog.com/2020/12/improving-urban-gps-accuracy-for-your.html, fetched and quoted directly) |

\* AOSP `LocationManager.FUSED_PROVIDER` (API 31+) is a *different* thing from Google's
FusedLocationProviderClient — it's the platform's own multi-provider blend, present without
Google Play services. Organic Maps explicitly prefers it over raw `gps`/`network` on the native
fallback path, but notes some LineageOS builds ship a broken stub that reports enabled but never
delivers fixes ([organicmaps#4158](https://github.com/organicmaps/organicmaps/issues/4158),
[Google issue tracker #215186921](https://issuetracker.google.com/issues/215186921#comment3)) —
VERIFIED-IN-SOURCE (code comment + cited issue, `AndroidNativeProvider.java`).

---

## 2. Why "switch to raw GPS_PROVIDER" is not what the reference apps mean by "raw GPS"

Two structurally important points fell out of reading the actual source, not just the docs:

1. **The FOSS map apps that support both paths (Organic Maps, OsmAnd) request FLP at a very short
   interval — 100 ms — and let the provider/chipset decide the real delivery rate**, rather than
   setting the request interval to the desired output cadence (PersonalTrack's current 3/7/12s
   design, or a 1Hz "corrected" design). This is a different mental model: interval in the
   `LocationRequest` is a *ceiling on how eagerly you want updates*, not *the cadence you'll
   receive* — FLP internally paces the GNSS chip and batches/dedupes according to its own
   duty-cycle logic, and asking for 100ms does not cost 100ms-rate battery, because FLP is doing
   the throttling, not the app. Source: `GoogleFusedLocationProvider.java` (Organic Maps),
   `GmsLocationServiceHelper.java` (OsmAnd) — VERIFIED-IN-SOURCE. This matches Google's own public
   guidance on `setFastestInterval()`/quality-of-service semantics (Android location-updates
   training docs, quoted above) — DOCUMENTED.
2. **The apps that use raw `LocationManager` exclusively (OpenTracks, GPSLogger) do so as a
   licensing/distribution decision, not an accuracy one.** GPSLogger's own open feature request
   for FLP support ([#1264](https://github.com/mendhak/gpslogger/issues/1264)) frames it as
   trading "more precise results, faster, and probably using less battery" against F-Droid's ban
   on proprietary Play-services dependencies — i.e. the GPSLogger maintainers' own framing puts
   FLP as *more* accurate, not less, and the raw-GPS choice as a compatibility cost they accept,
   not a quality target. DOCUMENTED (GitHub issue, direct read this pass).

## 3. A historical counter-example, correctly dated

`getodk/collect` did see FLP accuracy get capped at ~10m and reverted to raw `LocationManager` in
2018 ([issue #2008](https://github.com/getodk/collect/issues/2008)) — but the maintainers'
own follow-up traced it to **a real, acknowledged bug in that era's Google Play services release**
(https://issuetracker.google.com/u/0/issues/79189573#comment20), not a structural property of
FLP, and their stated worry was supply-chain risk ("that library is not open source and subject to
change at any moment"), not a claim that raw GPS is inherently more accurate. This is 2018-era
evidence, seven years before FLP's 3D-mapping-aided-corrections (2020) and subsequent ML/GNSS
improvements; treating it as current-state guidance would be an error. VERIFIED-IN-SOURCE (GitHub
issue comments, fetched directly this pass).

## 4. Android platform facts, 2024-2026

- **FLP's own docs position it as the recommended default**, not a beginner's API to graduate away
  from: "a location API in Google Play services that intelligently combines different signals...
  manages the underlying location technologies, such as GPS and Wi-Fi, and provides a simple API,"
  with a quality-of-service knob to "request the most accurate data available, or the best
  accuracy possible with no additional power consumption." VERIFIED-IN-SOURCE
  (developers.google.com/location-context/fused-location-provider, fetched directly).
- **Raw GNSS measurements** (`GnssMeasurementsEvent`, the API PersonalTrack's earlier research
  considered for a from-scratch WLS solver) are documented by Google as aimed at "OEMs, developers,
  and researchers" building or validating chipset algorithms and value-added apps that go *beyond*
  what FLP gives you — not as the default acquisition path for a track recorder. VERIFIED-IN-SOURCE
  (developer.android.com/develop/sensors-and-location/sensors/gnss, fetched directly).
- **3D-mapping-aided corrections** (see table row above) are the concrete, named mechanism by which
  FLP measurably beats a raw-GPS fix in cities — ~75% reduction in wrong-side-of-street error,
  computed on-device inside Play services from cached building-model tiles, zero app code required.
  This is exactly the class of correction that switching to `GPS_PROVIDER` throws away, and it is
  specifically an urban/pedestrian benefit (the failure mode — multipath/NLOS off buildings — is
  also what PersonalTrack's own guardrail doc and Strava's "GPS bounce" both name as a primary
  error source). VERIFIED-IN-SOURCE.
- **Dual-frequency GNSS** (L1+L5) is a chipset capability, not an API choice: it improves the fix
  *inside* whichever provider you use (both raw `GPS_PROVIDER` and FLP benefit automatically when
  the chipset tracks L5), so it is not an argument for either API — reused from prior research pass
  (`research-android-apis.md` §2, this scratchpad), DOCUMENTED there via
  developer.android.com/reference/android/location/GnssCapabilities and a named device-support
  survey (barbeau.medium.com).
- **GNSS duty-cycling** is the mechanism most likely to explain "raw GPS is jumpier": chipsets
  power-cycle the GNSS radio under low-frequency or `PRIORITY_BALANCED_POWER_ACCURACY` requests,
  breaking continuous carrier lock; FLP's own internal request pacing is tuned against this,
  whereas an app hand-rolling `LocationManager.requestLocationUpdates(GPS_PROVIDER, intervalMs, …)`
  at PersonalTrack's previous 3-12s intervals sits closer to the duty-cycled regime than the 100ms
  "ask eagerly" pattern both Organic Maps and OsmAnd use. Reused from prior research pass
  (`research-android-apis.md` §6), DOCUMENTED there (barbeau.medium.com, groups.google.com).

## 5. Synthesis: the consensus pattern, and where PersonalTrack's recent change deviates

**Consensus pattern actually observed in shipped, well-regarded apps:**

1. Use FLP (`FusedLocationProviderClient`, `PRIORITY_HIGH_ACCURACY`) by default. Every app in this
   survey that has a choice (Organic Maps, OsmAnd, Locus Map) defaults to it; the two that don't
   (OpenTracks, GPSLogger) are explicit about doing so for F-Droid/licensing reasons, and both ship
   visibly thinner record-time quality logic as a result (single static accuracy threshold, no
   jump gate) — evidence that FLP is normally doing enough of the quality-filtering job that these
   apps didn't need to build more of it themselves.
2. Request updates **eagerly** (100ms in both Organic Maps and OsmAnd) and let FLP/the chipset
   throttle to the real GNSS rate — do not hand-pick a slow app-level interval (3-12s) and expect
   that to be gentler; it more plausibly pushes the chipset toward duty-cycling, which is the
   documented cause of degraded, jumpier fixes.
3. Keep filtering at record time simple and static (a single accuracy-radius threshold, maybe a
   min-displacement gate) — none of the FOSS apps reviewed implement a Kalman filter or an
   RTS/backward smoother on the live position stream; where real smoothing exists, it is applied
   **after** recording, either on-device at finalization (OsmAnd's altitude MSL correction,
   OpenTracks' barometer-based ascent/descent) or server-side after upload (Strava's distance
   recomputation, Garmin's/Komoot's elevation correction). No reviewed app does record-time Kalman
   filtering of position.
4. Elevation is treated as the least trustworthy raw-GPS output industry-wide: every closed-source
   app surveyed prefers a barometer or a crowdsourced/DEM ground truth over raw GPS altitude, and
   the FOSS apps that touch altitude at all (OsmAnd, OpenTracks) do the same.

**Where PersonalTrack's raw-GPS-plus-gates design deviates from this consensus, specifically:**

- It adopted the *acquisition* choice of the two FOSS apps that made it for a reason PersonalTrack
  does not share (no Play-services dependency constraint — PersonalTrack already uses Google map
  tiles endpoints are unrelated, and nothing in `AGENTS.md`'s guardrails bans Play services; the
  no-network guardrail is about *data egress*, not about which on-device library computes a fix),
  while keeping none of their compensating simplicity (both OpenTracks and GPSLogger ship a single
  static threshold, not a multi-tier accuracy/speed/warmup gate stack).
- It combined raw `GPS_PROVIDER` with record-time rejection logic (implied-speed cap, tiered
  accuracy gates, presumably a Kalman step per the project's `TrackPointProcessor.kt` /
  `proto_gate.py`/`proto_rts.py` file names already in this scratchpad) — a combination not found
  in any app surveyed here. The closest analogue, mad-location-manager (from the prior research
  pass), fuses raw fixes with continuous accelerometer/gyro dead-reckoning through a Kalman filter
  specifically *because* it expects a noisier raw-GPS input; PersonalTrack's current design filters
  hard against a noisier input without adding the compensating sensor fusion that makes that
  tradeoff work elsewhere.
- It requests at a human-scale interval (3/7/12s in the FLP era, and unclear whether this carried
  over unchanged to the GPS_PROVIDER era) rather than the "ask every 100ms, let the provider pace
  it" pattern both Organic Maps and OsmAnd converge on — this is the most likely single mechanical
  cause of "more battery-hungry": a slow, fixed-interval raw-GPS request is closer to the
  duty-cycling regime FLP's own eager-request pattern is designed to avoid, so the app may be
  waking the GNSS radio from a colder state on every fix instead of keeping it warm.

**Bottom line for the immediate decision**: reverting to FLP `PRIORITY_HIGH_ACCURACY` is what
every comparable app in this survey that is free to choose does, for stated accuracy and battery
reasons (Organic Maps, OsmAnd, Locus Map, implicitly Google Maps itself), and the one concrete,
named mechanism by which it's *not* just "a Google black box" — 3D-mapping-aided corrections — is
specifically the urban/pedestrian error class most likely to explain "jumpier" traces. The
counter-examples (OpenTracks, GPSLogger) are not evidence that raw GPS is more accurate; they are
evidence that a project willing to accept a noisier signal for a distribution-purity reason still
ships thin filtering, not heavy filtering — the opposite combination of what PersonalTrack's recent
change did.

---

## Sources index (all fetched or grepped directly in this pass unless noted "prior pass")

- Organic Maps: `android/sdk/location/gms/google/.../GoogleFusedLocationProvider.java`,
  `android/sdk/src/.../AndroidNativeProvider.java`, `android/sdk/src/.../LocationHelper.java` —
  https://github.com/organicmaps/organicmaps (fetched via `gh api`, exact paths in table above).
- OsmAnd: `OsmAnd/src/net/osmand/plus/helpers/GmsLocationServiceHelper.java`,
  `AndroidApiLocationServiceHelper.java`, `OsmandApplication.java` —
  https://github.com/osmandapp/OsmAnd (fetched via `gh api`).
- OpenTracks: `src/main/java/de/dennisguse/opentracks/sensors/GpsHandler.java`,
  `sensors/driver/GpsInternal.java` — https://codeberg.org/OpenTracksApp/OpenTracks (fetched via
  `curl`/Codeberg API this pass); other constants (accuracy defaults, min-distance) reused from
  prior research pass, same files copied in this scratchpad's predecessor session.
- GPSLogger: https://github.com/mendhak/gpslogger/issues/1264 (fetched this pass);
  `GpsLoggingService.java` filter logic reused from prior research pass (file present in
  scratchpad).
- getodk/collect: https://github.com/getodk/collect/issues/2008 (comments fetched via `gh api`
  this pass).
- Locus Map: https://docs.locusmap.eu/doku.php?id=manual:user_guide:settings:gps,
  https://help.locusmap.eu (fetched this pass and prior pass).
- Strava: https://support.strava.com/hc/en-us/articles/216919487-How-Distance-is-Calculated,
  https://support.strava.com/en-us/articles/15401805 (prior pass); interval figure from a
  third-party segment-matching explainer (lower confidence, not a Strava primary source).
- Garmin, Komoot: support articles, prior research pass (support.komoot.com fetched again this
  pass, same content confirmed).
- Google/Android: https://android-developers.googleblog.com/2020/12/improving-urban-gps-accuracy-for-your.html,
  https://developers.google.com/location-context/fused-location-provider,
  https://developer.android.com/develop/sensors-and-location/sensors/gnss (all fetched directly
  this pass).
- Prior-pass scratchpad files reused for constants not re-verified in this pass:
  `research-android-apis.md`, `research-reference-apps.md`, `SYNTHESIS.md` (same scratchpad
  directory) — these were themselves sourced against primary code/docs in an earlier session; this
  report re-verified the single most load-bearing claim (FLP vs raw provider choice, and why) from
  primary sources directly.
