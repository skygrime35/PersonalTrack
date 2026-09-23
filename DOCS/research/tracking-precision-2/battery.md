# Battery regression research: new "ultra" recording mode vs previous version

> Agent research snapshot, 2026-09-23 -- not maintained documentation. Source for the 0.20.0 revert recorded in AGENTS/adr/0005-tracking-precision-pipeline.md ("Superseded in part (0.20.0)"); on divergence, the code and AGENTS/ win.

Context: previous version = FLP `PRIORITY_HIGH_ACCURACY` at 3/7/12s (default 7s), no other
sensors, partial wake lock. New version (ultra) = 1s FLP-or-raw-GPS updates, `GnssStatus`
callback, accelerometer at `SENSOR_DELAY_UI` (~16 Hz, `maxReportLatency` 1s) **in every mode**,
pressure sensor at 5s in ultra, per-fix Kalman filter, and a full-trip Kalman+RTS smoother
recomputed on every emission while the recording screen is open.

Confidence tags: **High** = official Android docs / vendor datasheet. **Medium** = consistent
secondary sources (dev blogs, academic papers) without a primary spec for this exact chipset.
**Low/estimate** = reasoned inference, no direct measurement found for this configuration.

---

## 1. GNSS power: 1s vs 3-12s interval, FLP vs raw GPS_PROVIDER

- **Duty cycling exists in modern GNSS front-ends (Broadcom BCM4775x, and equivalents in
  Qualcomm/Exynos/MediaTek/Tensor modems) and is explicitly controlled by Android.** The chip can
  power the RF/correlator down between fixes and wake briefly to reacquire. Android 12+ exposes
  this via `GnssRequest`/"force full GNSS measurements", which explicitly *disables* duty cycling
  to keep the chip in continuous full-tracking mode — documented as increasing power draw.
  **Confidence: High** (Broadcom product briefs, Android `gpstest` community docs, GPS World /
  Sean Barbeau writeups on BCM47755).
- **At the previous version's cadence (7s, range 3-12s), duty-cycling headroom is smaller than
  intuition suggests.** A commonly cited measurement for phone GNSS receivers at a 5-15s update
  interval is **~125-145 mA average draw** — i.e. close to continuous-tracking power, not a
  small fraction of it. The reacquisition/correlation cost of waking from a cold-ish sleep state
  every few seconds eats into the savings duty cycling could otherwise provide. **Confidence:
  Medium** (secondary aggregation, no single primary source pinned this to a specific chipset;
  treat the mA figure as a ballpark, not a spec).
- **At 1s, the chip has essentially no time to sleep and reacquire economically**, so Android's
  location stack effectively forces (or the chipset self-selects) continuous full-tracking mode —
  the same power state duty-cycling exists to avoid. Net effect: **the marginal power cost of
  going from 7s to 1s is real but almost certainly smaller in relative terms than the "7x more
  frequent" framing implies**, because 7s was already running the GNSS engine close to
  continuously most of the time. The bigger discontinuity is between "GNSS mostly parked" (e.g.
  balanced/low-power priority, tens of seconds+) and "GNSS engine running" (any priority/interval
  under a few seconds) — both the old 7s config and the new 1s config are on the "engine running"
  side of that line. **Confidence: Low/estimate** — no primary source gives per-interval mA
  curves for a specific modern chipset; this is inference from the duty-cycling mechanics plus
  the 5-15s data point above.
- **FLP `PRIORITY_HIGH_ACCURACY` vs raw `GPS_PROVIDER` (`LocationManager`):** Official Android
  docs state FLP "intelligently combines" GPS/Wi-Fi/cell/sensors and is described by Google as
  imposing "a lighter battery burden than the framework location APIs" (raw
  `LocationManager`/`GPS_PROVIDER`). FLP can also opportunistically satisfy some fixes from
  cache/Wi-Fi/cell without waking the GNSS engine at all, an optimization raw `GPS_PROVIDER`
  cannot do. If ultra mode's "raw GPS_PROVIDER" path is taken instead of FLP, expect it to be
  **strictly worse** than FLP at the same interval. **Confidence: Medium** (Android developer
  docs are explicit about FLP being battery-favorable in general terms; no quantified delta for
  GPS_PROVIDER vs FLP found).
- Source: developer.android.com `/develop/sensors-and-location/location/battery` and
  `/battery/scenarios` (fetched directly): `PRIORITY_HIGH_ACCURACY` "may cause significant
  battery drain"; recommends reserving few-second intervals for **foreground-only** use (matches
  this app's use case, so not itself a smoking gun) and using the **largest interval possible**
  otherwise.

## 2. GnssStatus callback, accelerometer batching, pressure sensor, wake lock

- **`GnssStatus.Callback`**: official docs only describe the API surface (per-satellite CN0,
  elevation, azimuth reported once per epoch); no Google-published power figure. Registering it
  forces the modem to compute and report full per-SV telemetry each epoch rather than just a
  fix, and adds one Binder IPC callback per epoch to the app. At 1 Hz this is a small, bounded
  per-second cost (not a continuous drain multiplier), but it is pure overhead added on top of
  the fix itself with no accuracy benefit unless it's used for e.g. quality-based fix rejection.
  **Confidence: Low/estimate** — no primary source quantifies this; treat as minor relative to
  the GNSS interval question above.
- **Accelerometer at ~16 Hz, `maxReportLatency` = 1s, held for the *entire* recording (both
  normal and ultra modes) — this is a change vs. the previous version, which used no other
  sensors at all.**
  - AOSP's own batching guidance (`source.android.com/docs/core/interaction/sensors/batching`)
    states the power-saving mechanism is: defer delivery so the **AP can suspend** while the
    sensor buffers into hardware FIFO, and recommends `maxReportLatency` of **30 seconds or
    more** to meaningfully cut CPU interrupts/wakeups. **Confidence: High** (AOSP source docs,
    fetched).
  - **Critical finding: this app already holds a partial wake lock for the whole recording, in
    both the old and new versions.** A partial wake lock prevents the AP from suspending at all.
    That means the AP-suspend benefit `maxReportLatency` exists for **does not apply here** —
    the CPU is being kept awake by the wake lock regardless of sensor batching. The 1s
    `maxReportLatency` therefore only reduces the number of *callback dispatches* from 16/s to
    1/s (useful: fewer JNI/Binder hops, less GC churn from allocated `SensorEvent` batches) but
    does **not** unlock the "let the AP sleep" savings the AOSP guidance is built around, and 1s
    is well below AOSP's own 30s-plus recommendation for a real payoff even where suspend is
    possible. **Confidence: Medium** — this is a correct mechanical reading of AOSP's own
    documented model, not a measurement of this app specifically.
  - The accelerometer *silicon* itself sampling at 16 Hz is typically sub-mA on modern MEMS
    parts (no PersonalTrack-specific datasheet found; this class of sensor is not usually a
    battery headline item on its own).
- **Pressure sensor at 5s (ultra only):** barometer-class parts (BMP280-class as a proxy, no
  PersonalTrack hardware confirmed) draw roughly **0.4 mA during an active measurement burst for
  ~10-15 ms**, and near-zero in sleep between reads. At a 5s cadence this is a very light duty
  cycle — **not a meaningful contributor** on its own. **Confidence: Medium** (datasheet-class
  numbers for a representative low-power barometer, not the exact part in this device).
- **Partial wake lock**: held in *both* old and new versions per the prompt, so **not a
  differentiator** for the "consumes more than before" complaint, though it does explain why
  sensor-batching AP-suspend savings are moot (see above). Android's own wake-lock guidance
  correlates wake-lock duration with actual mAh drain far more strongly (r=0.92) than the OS's
  self-reported "battery usage %" (r=0.38) — i.e. anything that *extends* how long the lock is
  effectively needed (e.g. more CPU work per second, see §3) reads directly as more battery.
  **Confidence: High** for the correlation claim (Android Developers Blog, wake-lock vitals
  article, fetched via search).

## 3. CPU cost: per-fix Kalman filter vs. O(n) full-trip smoothing recomputed every emission

- **Per-fix Kalman filter** (constant-size state, run once per incoming fix): this is O(1) work
  per fix — a handful of small matrix operations. At 1 Hz this is negligible CPU time, well under
  a millisecond on any Android AP core class shipped in the last 5+ years. **Confidence: High**
  (algorithmic reasoning; Kalman filter complexity for a low-dimensional state is textbook O(1)
  per step, no source needed beyond the algorithm's known complexity).
- **Full-trip Kalman + RTS smoother recomputed on every emission while the screen is open**: this
  is the standout structural risk in the description. A forward-backward (RTS) smoother pass over
  the whole trip is O(n) in the number of points accumulated so far. Recomputing it **on every
  new emission** (i.e., once per second, per the 1s cadence) means the *total* work done over the
  course of a recording grows as the sum of an arithmetic-like series in n — effectively
  **O(n²) aggregate CPU work over the trip's lifetime**, even though the algorithm itself is
  O(n) per call. Concretely: at 1 fix/s, a 2-hour trip accumulates ~7,200 points; by the end,
  each per-second recompute is processing all 7,200 points, and this happens every second for the
  full 2 hours. This is qualitatively different from the old version, which had no equivalent
  recompute at all.
  - Side effects beyond the raw instruction count: sustained CPU-bound work each second is more
    likely to keep a mid/big core out of deep idle states and can trigger DVFS to raise clock
    frequency, both of which cost disproportionately more power per instruction than the same
    work spread out or done on a little core at low frequency. This compounds with the wake-lock
    correlation noted in §2.
  - This only runs "while the recording screen is open" per the prompt, so it does not explain
    drain while the screen is off/app backgrounded — but it is very plausible as the dominant
    explanation for drain *while actively viewing the recording screen*, which is presumably a
    non-trivial fraction of most recorded activities (checking pace, map, etc.).
  - **Confidence: High** on the algorithmic complexity argument (this is a direct consequence of
    the described design, not literature-dependent); **Low/estimate** on the exact battery-mAh
    impact, since that depends on this app's actual point count, device SoC, and implementation
    (e.g. whether it's optimized with incremental/windowed smoothing).

## 4. How Strava / Komoot / OsmAnd manage battery during recording

- **OsmAnd** (`osmand.net/docs/user/plugins/trip-recording/`, fetched): exposes a **user-facing
  logging interval**, 1s to 5 minutes, with **profile defaults of 2s (vehicle), 5s (bike), 10s
  (pedestrian)** — notably, no profile defaults to 1s. It also documents that for background
  recording with interval < 5 minutes on Android 5+, it **keeps GPS always on** rather than using
  `AlarmManager` wake-cycling, explicitly trading battery for reliability — and offers a
  **minimum-displacement/minimum-accuracy filter** to cut down on noisy/redundant points without
  changing the GPS request rate itself. **Confidence: High** (official OsmAnd docs).
- **Strava** (`support.strava.com`, fetched directly): its official Android battery-saving article
  does **not** mention any GPS sampling-rate or accuracy-priority setting at all — its levers are
  entirely: minimize screen-on time, disable radios (airplane mode / mobile data / Bluetooth /
  Wi-Fi / NFC), and disable features that need cellular data (Beacon, Live Segments, Audio
  Announcements). This is indirect but strong evidence that **Strava does not expose or recommend
  changing GPS fix rate as a battery lever** — implying their default GNSS/FLP configuration is
  considered "good enough" and the real battery levers they steer users toward are screen and
  radios, not location sampling. **Confidence: High** for what the article says; **Medium** for
  the inference about their internal GPS configuration (not confirmed from Strava's own
  engineering docs, which aren't public).
- **Komoot**: no official battery-tuning documentation was found in this pass (not fetched);
  treat as **unknown/gap**, flagged rather than guessed.

## 5. Ranked likely contributors, and cheapest fix keeping precision benefits

Ranked by estimated contribution to "consumes more than before," most to least likely:

1. **Full-trip Kalman+RTS smoother recomputed every second while the screen is open** (§3). This
   is a structural O(n) recompute done n times — the only genuinely new *algorithmic complexity
   class* introduced, not just "more sensor polling." Most likely single biggest contributor
   during screen-on time, and the easiest to fix without losing precision: switch to an
   **incremental/windowed smoother** (only re-smooth the last k points, or run the smoother
   lazily/on-demand instead of on every emission, e.g. throttled to every 5-10s or only when the
   user is actually looking at a value that depends on it).
2. **1s GNSS fix rate vs 7s, especially if via raw `GPS_PROVIDER` instead of FLP** (§1). Real but
   likely smaller in relative terms than "7x" because 7s was already close to continuous-tracking
   power on modern chipsets; the FLP-vs-raw-GPS choice matters more than the 1s-vs-7s delta by
   itself. Cheapest fix: keep FLP (not raw `GPS_PROVIDER`) even in ultra mode, and default ultra
   to something like 3s rather than 1s unless the user specifically wants 1s.
3. **Accelerometer at 16 Hz / 1s batching, running in every mode (including non-ultra)** (§2).
   This is a *regression scope* issue as much as a magnitude one: the previous version used no
   extra sensors at all, and the new version now always runs the accelerometer, even outside
   ultra. Its absolute power cost is likely modest (sub-mA silicon, batching cuts callback count),
   but because the partial wake lock already prevents AP suspend, the intended battery-saving
   mechanism of `maxReportLatency` doesn't apply, and any code path processing 16 Hz batches every
   second adds to the same CPU-bound pattern feeding into item 1. Cheapest fix: only run the
   accelerometer in ultra mode (matching pressure sensor's scoping), and/or raise
   `maxReportLatency` well past 1s (AOSP recommends 30s+) if the use case (stillness/motion
   detection) tolerates the added latency.
3. **GnssStatus callback** (§2): bounded, small, per-epoch IPC/telemetry cost with no accuracy
   payoff by itself; cheap to disable if not consumed for anything actionable (e.g. fix
   rejection), otherwise low priority to touch.
4. **Pressure sensor at 5s (ultra only)** (§2): datasheet-class evidence puts this as the least
   likely contributor — low duty cycle, low per-burst current, already scoped to ultra only.
5. **Partial wake lock**: unchanged between versions per the prompt, so not itself an explanation
   for "worse than before" — but it is the reason items 1 and 3's CPU/interrupt overhead convert
   directly into extra mAh instead of being partially hidden by CPU idle states, which is why
   items 1 and 3 matter more than their raw instruction counts alone would suggest.

**Cheapest configuration retaining ultra's precision benefits**, in priority order: (a) throttle
or windowize the full-trip smoother instead of full O(n) recompute per emission — this alone
likely recovers most of the regression with zero precision loss on the underlying track data; (b)
confirm ultra uses FLP not raw `GPS_PROVIDER`; (c) scope the accelerometer listener to ultra mode
only, or raise its `maxReportLatency`; (d) leave 1s GNSS and the pressure sensor as ultra-only
opt-ins, since evidence suggests they are not the dominant cost and are the features users
explicitly choose ultra for.

---

## Gaps / what would sharpen this further
- No datasheet for PersonalTrack's actual target chipsets (device-specific GNSS/accel/barometer
  parts) — all hardware-power numbers above are class-level estimates, not measurements on the
  owner's device(s).
- No public teardown/power-profiling article found that isolates GnssStatus-callback-only power
  cost.
- Komoot's battery-management approach was not researched in this pass.
- No direct A/B power measurement (e.g. via Android's Battery Historian / `dumpsys batterystats`)
  of this app's old vs new build was available to this research pass — recommend running one
  before committing to a fix, since §5's ranking is reasoned from mechanics/documentation, not a
  device measurement of this specific app.
