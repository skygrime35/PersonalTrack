# Changelog

All notable changes to this project are documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/).
Versions track this app's own `versionCode`/`versionName` (see `app/build.gradle.kts`),
bumped together by `scripts/bump.sh`.

## [Unreleased]

## [1.0.1] - 2026-11-27

### Changed
- Distribution moves to GitHub Releases: production is a normal release marked latest with the signed APK and its
  SHA-256, preproduction is a pre-release installing beside it. `scripts/deploy.sh` publishes with `gh release create`;
  `rollback` re-marks the previous release as latest. The download pages are retired (runbook in
  `AGENTS/DEPLOYMENT.md`) and `deploy/` is removed. See ADR 0008.
- The maps show their attribution again (MapLibre attribution button, text following the active style and map mode:
  OpenStreetMap/OpenFreeMap, Esri, IGN, Mapzen/Tilezen terrain); Settings > About still lists the credits.
- README: install instructions point to the Releases page; the download credentials are gone.

## [1.0.0] - 2026-11-18

### Changed
- Distance and moving time: when the GPS signal is lost in the middle of a move (a tunnel, a phone whose position froze
  while driving) for more than a minute, the straight line between the last point before the gap and the first point
  after it now counts as distance, and the gap's duration as moving time; the map still draws that stretch dashed (the
  path there is unknown, so the figure is a lower bound). A stop with a gap in it, an auto-pause, a resumed or merged trip
  and a restart of the recording still count nothing there. Trips already recorded keep their totals until edited.

## [0.29.2] - 2026-11-18

### Fixed
- Smoothed tracks: a departure whose first speed readings carry the phone's placeholder direction (east, while the phone
  does not know its heading yet) is no longer drawn along that direction. A car leaving a car park northward was drawn
  going east first, across a building, up to 47 m from its points; it now follows its points. Distance and moving time
  are unchanged but for a few seconds of a parked stretch no longer counted as moving.

## [0.29.1] - 2026-11-16

### Fixed
- Smoothed tracks: a short walk next to a stop is no longer swallowed by the stop when the phone reads its speed as exactly
  0 m/s with a poor speed accuracy, provided the phone's own velocity sees part of the walk (a walk out to the car and back
  under such readings was drawn and counted as nothing; now 50 m on the field trip). A walk wholly under such readings
  still rests: the positions alone look like the phone's indoor drift at night.

## [0.29.0] - 2026-11-15

### Added
- Recording: when the app process was killed mid-recording and the next launch finalizes the orphaned trip, a dialog now says so ("Recording interrupted": time of the last point, cause from the process exit history on Android 11+ - crash, app closed, stopped by the system, app updated, or generic - and a shortcut to the setup checklist when it can help). Nothing is shown for a normal stop.
- Settings: a "Make recording reliable" setup checklist at the top, so a new install records reliably in the
  background. It tracks precise location, location all the time, notifications (Android 13+) and the battery-optimization
  exemption automatically (re-read on return from a system screen), plus manual "Mark as done" steps that adapt to the
  phone brand (Build.MANUFACTURER, then Build.BRAND): Xiaomi/Redmi/POCO, Samsung, Huawei/Honor, OnePlus/OPPO/realme and
  vivo/iQOO each get their own lock-in-recents gesture, autostart / auto launch / app launch list and per-app battery
  screen (tutorial text with the real menu path, plus a best-effort shortcut to the unofficial OEM screen, falling back to
  the app details screen). Google, Motorola, Nokia, Sony, Nothing, Fairphone and ASUS get no manual step; unknown brands
  keep the generic lock tutorial. Once every step is done the card shrinks to an "All set" row that can be expanded again.

## [0.28.0] - 2026-11-12

### Added
- Settings > Recording: a "Restore recommended settings" button (with a confirmation) writes the recommended tracking
  settings (3 s, auto-pause on, ultra precision off), also during a recording. In the preprod field lab it switches the
  random settings mode off, so it does not overwrite them.
### Fixed
- The global map no longer runs the app out of memory: with the owner's 250 000 points of long 1 Hz trips it read
  every point of the display filter at once, three copies over (about 520 bytes a point), and the preprod app crashed
  with an `OutOfMemoryError` as soon as the Map tab opened (also the cause of 0.27.2's crashes while recording with the
  map open). It now loads one trip at a time and keeps 4 MB of geometry for the same history (24 MB at most, a bounded
  cache). HUD totals and lines are unchanged.
- The Stats tab reads the completed trips one at a time and keeps only what its figures use (23 MB instead of 56 MB
  for the same history, kept while the tab stays in the back stack); every figure is unchanged.
### Changed
- Tracking defaults of a fresh install are now the recommended settings: GPS interval 3 s (was 7 s), auto-pause on,
  ultra precision off. Stored values are not migrated: nothing changes until the button is pressed.
- The global map's lines follow the zoom: a coarse line (10 m) when zoomed out, the former 2 m line from zoom 12, and
  the trip detail's own line (0.5 m) from zoom 15, the finer lines only for the trips in view; they refine when the
  camera comes to rest.

## [0.27.3] - 2026-11-12
### Added
- Preprod field lab: an app crash now leaves its stack trace in `fieldlog/exits.ndjson` (a `crash` record, cut at
  8 KB, in both exports) and first writes out the recording's field log, whose last 30 s a crash used to lose. The
  process still dies as before. Triggered by three unexplained crashes of 0.27.2 while recording, which left no trace.

## [0.27.2] - 2026-11-11
### Fixed
- A paused departure is no longer cut short by a single poor-accuracy fix the recorder refuses: at 12 s such a fix
  between two held ones read as a hole in the signal and the release began after it (about 600 m of a drive's start lost
  on the owner's preprod trip); a refused fix now counts as a delivery, and the release stays one segment.
- With auto-pause off, a stop on network fixes (no speed reading) is no longer cut into a new trace part every few
  minutes: 13 dashed joins in 40 minutes at a destination on the owner's preprod trip.
- While driving at a long GPS interval, a coarse network position (100 m accuracy, no speed) between precise ones no
  longer pulls the drawn trace 100-150 m off the road nor draws a spike.
- A drive that starts from where the car was parked is no longer drawn from the road when the position jumps right after
  setting off: the start stays where the car stood and the way out of the car park is drawn (60 m off on the owner's
  preprod trip).
### Changed
- Owner-trip criterion (scripts only): a segment opened by switching auto-pause off is no phantom, and the moving-time
  reference ignores readings within their own speed accuracy (30 minutes of reference movement during a long indoor stay on one trip).

## [0.27.1] - 2026-11-09
### Added
- Preprod field lab: the log now records why earlier processes died (`exit` records from
  `ActivityManager.getHistoricalProcessExitReasons`, Android 11+) in `fieldlog/exits.ndjson`, included in both exports, to
  tell a swipe from recents from a system kill when a recording ends without a stop.

## [0.27.0] - 2026-11-09
### Fixed
- With auto-pause off, a phone lying still (on a table, overnight) no longer counts distance and moving time nor draws
  loops at any GPS interval: about 160-230 m and 3-4 min per hour during a long indoor stay at 3-12 s are now about 30 m and half a
  minute. The 130-210 m jumps of the position at night are no longer drawn or counted.
- Turning auto-pause off while the recording is paused records from that moment: it no longer stores the paused minutes
  after the fact (up to 70 min of stillness at each switch on the owner's preprod trips, segments during a long indoor stay that never
  moved). Turning it back on starts stop detection afresh: it no longer pauses at once against where the last pause began,
  hours earlier, nor in the middle of a walk, and never erases what was recorded before the switch.
### Changed
- Owner-trip tooling (test sources and scripts only): a field-log replay runs each delivered fix under the settings it
  ran under on the phone (a logged change reaches the recorder one or two fixes after its record), and the regression
  matrix replays each settings period of a field log under every other setting (`OWNER_PERIODS`).

## [0.26.0] - 2026-11-01
### Added
- Preprod only (`BuildConfig.FIELD_LAB`, ADR 0007; the release build carries none of it): Settings > "Field test
  (preprod)" with a random settings mode (a new combination of GPS interval, ultra-precision and auto-pause every 20 to
  60 min, the next change shown, "change now"), a field log of every recording (every delivered fix with why it was or
  was not stored, settings changes and their source, auto-pause events, service lifecycle, battery every 5 min; about
  8.5 MB per 10 h at 1 Hz, 50 MB cap per trip), a trip export with its field log as a ZIP (trip detail) and an export of
  every log. The owner-trip replay reads the ZIP: the recorder replays the delivered fixes under the logged settings and
  is compared fix by fix with what the app decided.
### Fixed
- A departure after an auto-pause is drawn from where the movement began, not from where the 30 s confirmation started: a car
  pulling out of its space (its first 15-40 m at 0.3-3.5 m/s) and the walk to the car before a wait of under 2 minutes are
  kept (owner's 9-day trip: a departure credited 0.42-0.49 of its distance -> 0.97).
- With auto-pause on, a walk indoors that the phone's speed misses (into an indoor venue, to the stop point) no longer lets the
  trip pause in the middle of it and erase its end: the pause comes 2 minutes after the walk ends (at 1-3 s intervals; at
  7 s and 12 s there are too few positions to see such a walk).

## [0.25.11] - 2026-11-01
### Fixed
- A phone lying still at night no longer records trips: speed bursts the phone reports indoors (1-4 m/s for up to 30 s, the
  positions moving with them 30-90 m at a 15-50 m accuracy) no longer end an auto-pause (owner's 9-day trip: two stationary nights,
  44 segments, 10.5 km and 130 minutes of moving time -> none). A departure from a pause is now confirmed over 30 s
  instead of 8 s (the trace keeps the whole departure); a move between two pauses that ends within 30 s and 30 m is no longer
  recorded.
- A speed reading the positions contradict for minutes (the phone reporting 1-1.3 m/s with high confidence while its
  position stays put) no longer draws loops nor counts distance and moving time (field trip: a 20-minute "walk" during a long indoor stay,
  1.2 km and 19 minutes, removed).
- A drive whose first seconds the phone still reports as standing (speed frozen near 0 while the positions move 15-25 m every
  3 s) is no longer cut at its start (field trip: 79 m missing at a car park).
- Positions thrown 60-180 m away and back at a signal loss, with speeds that match them, are no longer drawn as a spike nor
  counted.
- A gap of a few seconds in the fixes while parked no longer starts a new trace segment.

## [0.25.10] - 2026-10-22
### Fixed
- A walk indoors that the phone's speed reading misses (about 0.1 m/s while the positions walk on at a walking pace, as
  into an indoor venue) is now drawn and counted, and the stop that follows starts where the walk ended instead of 15-20 m
  away (field trips of 2026-10-13 and 2026-10-21; bench walk to a stop point: distance -19.5 -> +2.9 %). Indoor drift and
  sweeps the phone itself reports as standing still keep collapsing to a point.

## [0.25.9] - 2026-10-21
### Fixed
- Moving time no longer counts a vehicle's short stops (a light, a bus stop) or the pairs around the phone's fixes without
  speed: a stop whose positions confirm the Doppler's zeros counts no moving time at any recording interval, and a fix
  without speed no longer interrupts a stop (owner's day trip: 77.1 -> 72.7 min against a Doppler reference of 71.8 min,
  72.8 min counting the Doppler dips the positions crossed; ultra-precision trip of 2026-10-13: 44.6 -> 42.8 min). An
  indoor stop broken by network fixes no longer draws a scribble or counts distance (bench: +4.7 -> -0.2 %).
- A walk recorded in ultra-precision while the phone delivers 2-3 fixes a second no longer drifts beside its own fixes:
  the extra fixes' headings, biased the same way, no longer outweigh their positions (owner's day trip: 18.2 -> 12.9 m;
  bench walk with a 15 degree heading bias: 12.9 -> 5.1 m).

## [0.25.8] - 2026-10-21
### Fixed
- Coming back to the app during a recording (from the background or after closing it) shows the whole trace at
  once instead of after 5 s or more: the part recorded while away is no longer held back by the map's upload
  throttle, and the trip is no longer re-smoothed from its first point (emulator, 3 h at 3 s: 6.6 -> 1.7 s back
  from the background, 7.7 -> 3.0 s after closing the app, the map's own start). A long trip opened cold shows
  its raw trace first, then the smoothed one.

## [0.25.7] - 2026-10-21
### Fixed
- A recording started indoors no longer keeps the position jitter of its first minutes: when auto-pause engages
  and nothing since the first fix left the stop or read a confident speed, the stored jitter goes back to that
  first fix (field trip: 23 fixes, 27.5 m and 41 s of moving time removed; distance +2.1 -> +1.8 % against the
  Doppler, moving time back within its references).
- The smoothed trace no longer draws hooks at walking arrivals and departures where the phone reports a placeholder
  heading (exactly 90 degrees, east) right after a fix without speed: those headings are ignored, the speed is kept
  (field trip: hooks of 10.8, 7.0 and 3.2 m down to 6.8, 5.2 and 1.6 m).

## [0.25.6] - 2026-10-21
### Changed
- Waypoints are shown on the maps by default (Record and global map). An earlier "hidden" choice is reset
  once to shown; after that, the map toggle is respected as before.

## [0.25.5] - 2026-10-21
### Fixed
- Stopping a trip right as auto-pause cleaned up its stationary points can no longer delete points from the
  finished trip: the cleanup is skipped once the trip is no longer recording, so stored distance and moving
  time stay consistent with the track.

## [0.25.4] - 2026-10-21
### Fixed
- A recording restarted by the system after its process was killed keeps recording into its trip instead of
  racing the cold-start recovery: the trip could be marked finished (end time, distance and moving time frozen,
  no recording shown) while the notification went on recording points into it. A trip stopped by the user
  during the restart is no longer reopened or appended to.

## [0.25.3] - 2026-10-20
### Fixed
- Auto-pause no longer resumes indoors on a longer burst of false speed readings: once paused, a speed reading
  no larger than its own reported accuracy is not taken as movement (field trip at 3 s: four false resumes
  gone, 8 -> 4 segments, drawn length while still 171 -> 24 m, moving time +10.5 % -> within the Doppler
  references). A car pulling away or a walker leaving a building under a poor speed accuracy still resumes.
- A recording service restarted by the system at a stop (two minutes or more after the trip's last point)
  starts auto-paused instead of storing a short phantom segment of standstill points.

## [0.25.2] - 2026-10-15
### Fixed
- Default trip names (`yyyy-MM-dd HH:mm`) are formatted in the device's time zone instead of UTC; trips created from now on are named in local time, existing names are unchanged.
- Auto-pause no longer resumes indoors on a burst of false speed readings: once paused, movement must be
  confirmed for 8 seconds (field trip at 3 s: three false resumes during a long indoor stay, 116 m of indoor scribble and
  their segment breaks are gone; the real departures still start from the stop).
- Moving time no longer counts the whole interval at each start and stop of a drive: at 3 s or 7 s a
  drive's moving time read 1-2.5 % high on the bench, now within 0.4 %.

## [0.25.1] - 2026-10-15
### Added
- GPX export/import: per-point `pt:verticalAccuracy`, `pt:speedAccuracy` and `pt:provider`, when recorded.
### Changed
- UX polish: the waypoint edit sheet's media buttons match the mark-point sheet (same icons and labels);
  trip detail shows one Cancel while Split or Crop is open (the active toggle is disabled); the
  Resume-another-trip dialog shows "No trip to resume" when there is no completed trip.

## [0.25.0] - 2026-10-14
### Fixed
- Trip detail: a long trip (over 3000 points, e.g. a 1 Hz drive of 50 min or more) no longer cuts
  roundabouts and ramps on the map. The line was thinned to every Nth point before drawing (up to 29 m
  off on a real 28k-point trip); it is now simplified within half a metre of the full smoothed line,
  curves kept, and the split/crop preview follows the same line. The global map's lines above 200 000
  points and the SPEED/ALTITUDE colourings above 15 000 pairs are bounded the same way (no corner cut
  beyond 2 m and 0.5 m respectively) instead of a uniform stride.
- A stop of a minute or more reported by the Doppler is drawn as one point instead of a wandering cloud
  (field trip: 1,152 m of still drawn path became 194 m).
- Distance and moving time no longer count the drift of a stop: field trip distance 28.53 -> 27.48 km
  and moving time 46.9 -> 44.6 min.
- Indoor recordings at 1 Hz with 7 s drops are no longer cut into many GPX segments: a hole is a segment
  break only past max(3 x interval, 15 s) (field trip: 13 segments -> 5).
- The live distance (notification, Record screen) no longer creeps up during a long indoor stop; it
  stays within 0.2 % of the distance stored at stop (was up to +5 %).

## [0.24.0] - 2026-10-13
### Added
- GPX export writes the recorded speed (`gpxtpx:speed`, m/s) and course (`gpxtpx:course`, degrees) in
  the Garmin TrackPointExtension v2 and the horizontal accuracy in metres (`pt:accuracy`, PersonalTrack
  namespace) per trackpoint, when present. GPX import reads them back; files without them import as before.
### Fixed
- Top speed (trip summary, HUD, Stats records) is the peak of a 3-sample median instead of the maximum
  raw Doppler reading, so one glitched fix no longer sets the record; a peak lasting two fixes or more
  is kept. The live value while recording follows the same rule.
- Ascent and descent no longer inflate on dense recordings: altitudes are averaged over +-45 s before
  the 3 m hysteresis (synthetic 1 Hz hour with 5 m correlated noise: flat walk +1940 m -> 37 m, 175 m
  hilly walk +1960 m -> 176 m).

### Changed
- The global map re-smooths only the trips that changed on a reload (per-trip cache, bounded memory)
  instead of its whole history.
- Internal refactor of the Record, Global map and Trip detail screens into smaller files, no visible change.
- Internal: Settings, waypoint sheets, mark-point, history, offline maps, stats, navigation shell, TrackMap, OfflineAreaManager and DemTileStore split into focused files under the size limits; no behaviour change.
- With "Smoothed tracks" off, every map draws strictly straight lines between the recorded fixes; only
  the smoothed track draws curves.
- The speed and altitude colourings draw the same curves as the plain smoothed line instead of cutting
  its bends with straight segments.
- A bend is drawn as a curve across a signal break of up to 15 s too (a 1 s recording whose fixes
  paused a few seconds), instead of a straight cut (bench: corner 22 -> 10 m).
- Distance is measured along the curves the smoothed track draws, not the straight lines between its
  points: a tight urban drive at the default 7 s no longer measures about 5 % short (now 2 %).
- A stop indoors whose fixes wander tens of metres is drawn much stiller when the phone reports it is
  not moving (synthetic 20 min stop: 814 -> 340 m drawn on an old trip, 282 -> 88 m on a new one).
- A fix 50-100 m off, alone (or three together) between two gaps while the phone reports standing
  still, no longer draws a short needle. On the owner's history: needles 17 -> 10, length drawn at a
  standstill 55 -> 35 km.


## [0.23.0] - 2026-10-12
### Changed
- A trip's line is drawn dashed across a gap of more than a minute or more than 300 m (signal loss,
  auto-pause, resumed or merged trip), so an unknown stretch reads as such; shorter gaps stay a solid
  line and a trip still never shows empty space. Every map: recording, trip detail, global map, merge
  preview, speed and altitude colouring. Direction chevrons and the flow animation are not drawn along
  a dashed gap.

### Fixed
- Smoothed tracks no longer draw a long needle at a signal break: a fix alone between two gaps and far
  off its neighbours' line (out and back) is drawn on that line, and still stored and exported as
  recorded. On the owner's history no needle over 100 m is left (was 7, the longest about 700 m).
- Stops in trips recorded before 0.21 (a fix every 18-200 s while standing still) are drawn still
  instead of as a cloud of straight jumps (drawn length at standstill over the history 119 -> 55 km).
- Ultra-precision (1 s) recordings whose fixes kept pausing for a few seconds are smoothed across those
  pauses instead of drawing the isolated fixes raw (bench: distance error +17 % -> +1.6 % on such a
  walk). A stored trip keeps its distance and moving time until it is cropped, split or merged, which
  now measures its stops still and no longer counts a needle.

## [0.22.1] - 2026-10-12
### Fixed
- A device that reports a wrong bearing (stuck at 0 like the Android emulator, frozen, or random)
  no longer wrecks the smoothed track: when the positions contradict the bearing stream, the smoother
  keeps the speed and takes the direction from the positions. On a 7 s urban drive a roundabout no
  longer folds into a spike (offset p95 15-32 m -> 7.5 m). Real phones' traces are unchanged.

## [0.22.0] - 2026-10-12
### Changed
- Smoothed tracks draw bends as curves instead of straight lines between two fixes: at the default
  7 s interval a car's corners and ramps are no longer cut (bench: corner depth mean 6.2 -> 3.9 m,
  p95 12.5 -> 6.7 m on the tuning drives; held-out drives 7.2 -> 4.8 m). Display only; walking keeps
  straight segments, the stored fixes, distance and GPX export are unchanged.
- Ultra-precision (1 s) walks draw calmer: consecutive fixes are weighted as the correlated readings
  they are (bench: zigzag index -12 %, heading jitter -8 %, distance error 0.82 -> 0.59 %).
- Release flow: the promotion to `main` and the production deploy run from a dedicated release
  worktree, the main checkout never changes branch; `scripts/deploy.sh prod` refuses early when
  `keystore.properties` is missing instead of building an unsigned APK.
- Tooling: an allowlisted file over 600 LOC can no longer grow (its `max=N` ceiling in
  `scripts/monolith_allowlist.txt` is blocking); the no-emoji check also scans production Kotlin and
  Gradle scripts; the agent-type check script tracks dev-skills 1.3.0.
- Documentation: agentic docs synced (role-based agent ladder with Haiku as the default rung,
  verification and escalation rules, thin CLAUDE.md, corrected deployment facts). No change to the
  app itself.

## [0.21.1] - 2026-10-12
### Fixed
- A trip that was never stopped no longer shows empty space in its trace: every map (recording,
  trip detail, global map, merge preview, speed and altitude colouring) draws a trip as one
  continuous line, joined straight across a signal gap, a run of very poor fixes, an auto-pause,
  or the resume or merge of a trip.
- After an auto-pause the trace starts again where you actually set off, not where the app confirmed
  you were moving (about 100 m further for a car pulling away at the default interval), and that
  stretch now counts in the distance.

## [0.21.0] - 2026-09-23
### Changed
- Recording keeps every fix the fused location provider delivers (same request, intervals and
  sensors as 0.18.0, so no extra battery for the GPS). Only a fix worse than 100 m, a duplicate, or
  a lone jump of several hundred metres the next fix does not confirm is left out. The accuracy caps,
  the warm-up cap, the minimum-displacement gate and the stationary skip near an auto-pause are
  gone; auto-pause itself stays, and its clean-up never deletes stretches the smoothed trace shows
  moving.
- Traces are smoothed by a new robust smoother (Doppler speed and heading, a zero-velocity update at
  stops, outliers down-weighted instead of dropped), on every map and for the trip being recorded.
  With "Smoothed tracks" off, the map now shows every recorded fix, noise included.
- Distance and moving time come from the smoothed trace, live and at stop alike (the live figure ends
  within a fraction of a percent of the stored one): a stop shorter than the auto-pause delay is no
  longer moving time, and a short signal gap (up to a minute) keeps its straight-line distance while
  still drawn as a gap. Existing trips keep their figures unless split, cropped or merged.
- Stats charts spread each trip's own distance and moving time over the hours and days it covered,
  so they add up to the trip list.
### Fixed
- A slow walk in ultra precision is no longer cut into dozens of pieces.
- Driving with poor GPS accuracy no longer loses distance at every gap in the trace.
- The live position dot no longer freezes while GPS accuracy is poor.
### Added
- End-to-end replay of the new pipeline against 0.20.0:
  `DOCS/research/tracking-precision-2/pipeline-0.21-evaluation.md`; decision in ADR 0006.

## [0.20.0] - 2026-09-23
### Changed
- Recording is back to production 0.18.0's behaviour (field verdict on 0.19.x: more battery, less
  precise, small jumps). Removed: the location-source choice (raw GPS), the GNSS quality and
  bearing gates, the live Kalman filter and its innovation gate, Doppler distance, accelerometer
  stillness, the barometer, the notification diagnostics and 0.19.1's segment semantics; the
  ultra-precision accuracy caps are back and its description is 0.18.0's again. The live position
  dot is the raw fix again. Track points still store vertical accuracy, speed accuracy, bearing and
  provider (database stays at v7); pressure is no longer recorded.
- Elevation: the sea-level (geoid) correction stays, in both smoothing modes; the DEM correction,
  elevation smoothing and source-dependent thresholds are gone, ascent/descent is back to a 3 m
  hysteresis.
- Display: the trip being recorded is smoothed once for every live screen and incrementally —
  trace older than 60 s never moves again, only the recent tail is re-smoothed, at most every 5 s —
  and nothing is computed while no live screen is visible. Completed trips keep the "Smoothed
  tracks" switch as before.
- GPX export writes the recorded geometry (never the smoothed one) with sea-level elevations.
### Added
- Second research round and the 0.19.2 vs 0.18.0 regression audit under
  `DOCS/research/tracking-precision-2/`.

## [0.19.2] - 2026-09-12
### Fixed
- Recording: jumps at walking pace. Accelerometer stillness no longer vetoes the Doppler-based
  auto-pause resume, the stationary escape hatch never swallows a fix whose Doppler speed shows
  movement, skipped fixes advance the segment clock (no fabricated segment break after a stationary
  window), and the stillness detector is retuned (variance 0.02, peak-to-peak 0.65 m/s2, 5 s to
  assert) with a window that fills at any sensor rate.
- Recording notification: the diagnostics line shows a "still" counter (paused and escape-hatch
  skips) when non-zero.

## [0.19.1] - 2026-09-11
### Fixed
- Recording: runs of rejected fixes no longer cut the trace into segments (every examined fix now
  advances the segment clock; a 60 s no-accept gap is the second break criterion), the GNSS
  quality gate no longer rejects on missing satellite data and uses a 15 dB-Hz floor, the ultra
  mode's stricter accuracy caps are gone (ultra is 1 Hz plus barometer only), the bearing gate no
  longer feeds back on a frozen anchor, and a segment reduced to one point is drawn as a dot.
- Settings flows are de-duplicated so an unrelated preference write no longer restarts location
  updates mid-recording.
### Added
- Recording notification shows per-reason rejection counters (stored/seen, GNSS, cap, jump,
  longest gap) to diagnose trace holes in the field.

## [0.19.0] - 2026-09-09
### Added
- Tracking precision programme (ADR 0005). Recording: user-selectable location source
  (fused, default, or raw GPS chipset fix), GNSS quality gate (satellites used, mean C/N0),
  bearing-consistency gate, 2D constant-velocity Kalman filter with a chi-square innovation gate
  for outliers and a filtered live position on the HUD/map, Doppler-speed distance integration
  replacing noisy fix-to-fix summing, monotonic clock for gaps and speeds, accelerometer
  stillness reinforcing auto-pause, 15 s location retry when location is disabled. Ultra
  precision now samples at 1 Hz and records the barometer when the phone has one.
- Elevation: EGM96 geoid correction (ellipsoid to sea level, about 45-50 m in France), offline DEM
  correction from downloaded relief tiles, barometer-driven ascent/descent with source-dependent
  hysteresis (2 m barometer/DEM, 8 m GPS).
- Display: "Smoothed tracks" switch (Map section) applies a forward-backward Kalman smoother and
  the corrected elevation at read time to every stored track, GPX export included; raw fixes
  stay authoritative in the database and the switch is reversible at any time.
- Track points store vertical accuracy, speed accuracy, bearing, pressure and provider
  (database v7).
- Developer tool `scripts/gen_egm96_grid.py` (one-off geoid grid generator, output committed).
- Research notes behind the programme under `DOCS/research/tracking-precision/`.

## [0.18.0] - 2026-09-06
### Changed
- Recording indicator: the "Recording"/"Auto-paused" text is now accessibility-only
  (`contentDescription`); the colored dot alone carries the state visually, on both the Recording
  and Map tabs.
- Map tab: the HUD frame now shows the owner's chosen stats aggregated over every trip in the
  current display filter (distance, moving time, average/top speed, ascent/descent, altitude
  range, point count — all sum/max/min, never an average of averages), merged live with the
  currently recording trip when there is one, instead of the current recording session alone. The
  Recording tab's own HUD is unchanged.

## [0.17.5] - 2026-09-04
### Changed
- Release flow: `develop` deploys a side-by-side preprod app (`com.personaltrack.preprod`), `main`
  deploys production; `scripts/bump.sh` and `scripts/deploy.sh` replace the manual ritual, and
  production deploys tag `vX.Y.Z` (ADR 0004).
- Tooling: guardrail scripts (anti-TODO, anti-stub, anti-monolith, error registry, no emoji) run in
  pre-commit and CI; CI also runs on `develop`.
- Documentation: agentic docs rebuilt (AGENTS.md, deployment, commands, glossary, promotion
  checklist, error registry, knowledge graph). No change to the app itself.

## [0.17.4] - 2026-09-01
### Fixed
- Map: stop a stale-`Style` crash when switching map styles.
