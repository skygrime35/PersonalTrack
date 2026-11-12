---
symptom: "preprod 0.27.2: app crashes (exit reason crash, code 4) three times in 30 s while a trip records; recording lost"
domain: recording
status: fixed
first_seen: 2026-11-12
last_seen: 2026-11-12
---
# Crash loop while recording, 0.27.2 preprod, no stack trace

## Symptom
Owner's phone (Android 16, SDK 36), preprod 0.27.2 (`2cd4d49`), trip 19 recording for 7.5 h, auto-paused since its last
stored point (6 min earlier), ultra-precision on, 7 s interval. `fieldlog/exits.ndjson` holds three `crash` exits (code 4:
an uncaught Java/Kotlin exception, not native, not ANR) at T, T+26 s and T+30 s, importance 100, 100 and 125 (the last
one with only the foreground service, PSS 483 MB, RSS 622 MB as last sampled). The trip's field log stops 20 s before T
(30 s write buffer lost) and holds no record of the later processes. Owner's report: "when I try to show the map, or
to open the last trip, the app crashes". A fourth process ran normally: it exported the field logs and, from the trip
detail (the only GPX export path), trip 19's GPX: the stored trip opens.

## Location
`ui/map/GlobalMapViewModel.kt` (`loadHistorical`/`snapshotFrom` up to 0.27.3): Java heap exhaustion, not a recording
bug. The 0.27.3 capture (`CrashCapture`, owner's field logs of 2026-11-12 10:15, two `crash` records) retraced with the
build's R8 mapping: `java.lang.OutOfMemoryError: Failed to allocate a 32 byte allocation ... target footprint 268435456,
growth limit 268435456; <1% of heap free after GC` on the main thread in
`androidx.compose.runtime.snapshots.SnapshotIdSet.clear` < `takeNewGlobalSnapshot` < `advanceGlobalSnapshot` <
`Recomposer.runRecomposeAndApplyChanges` < `AndroidUiDispatcher.performFrameDispatch` (a Compose frame: the victim, not
the culprit), the second record directly in `Choreographer.onVsync`. Both as the owner opened the Map tab ("all
periods").

## Why it matters
A crash loop while recording kills the recording (the service restarts sticky and dies again) and, being blind, cannot be
fixed. Trip 19 itself is intact: the 6,925 stored points equal, point by point, the recorder replayed from its field log
(the trip was paused at the crash, nothing was being inserted), and the orphan recovery finalized it.

## Cause
The global map's "all periods" reload read every stored point of the display filter at once (`getAllPoints`), then held
three copies of it side by side until the end of `snapshotFrom`: the Room entities (232 bytes a point: an object, five
boxed numbers and a provider string each), their sea-level copies, the smoothed copies, plus `TripSmoothingCache` and the
grouped `TrackPoint` lists. Measured on the JVM over the owner's 11 GPX exports (241 637 points, `GlobalMapMemoryProbeTest`):
125 MB live at the peak (about 520 bytes a point), 18 MB kept afterwards. The phone holds more than the exports, and the
ViewModel of a tab left through the bottom bar stays alive (saved back stack): Stats keeps every entity
(`StatsViewModel.completedPoints`, 232 bytes a point, 56 MB), so with the map's peak, MapLibre's Java side and Compose,
the 256 MB growth limit was crossed once the history passed about a quarter of a million points of long 1 Hz (ultra)
trips. No code change triggered it: the data grew (0.27.x's read-time additions, `StillStops`, `CoarseFixes`,
`StartJumps`, add no per-point state). The 0.27.2 crashes left no stack, but match: uncaught Java exceptions (code 4),
"when I try to show the map, or to open the last trip, the app crashes", while the map had been open during a long
recording; attributed to the same exhaustion, not proven.

## Attempts
- 2026-11-12: JVM, every read-time path over all 11 preprod GPX exports (241,637 points): `RobustTrackSmoother.smooth`,
  `SmoothedTotals`, `TrackPresenter.present`/`presentByTrip`, `TrackCurves.densify`/`between`, `RenderedLine`,
  `tripFeaturesOf` (dashes), speed and altitude segments, `TrackDownsampler`, `TripSmoothingCache`, `LiveSmoothedTotals`
  (reset and per-point append), `LiveTrackPresenter` (incremental and cold), `smoothTail(points, 0)`; smoothing of about 300
  suffixes and 300 prefixes of every trip (period filters cut trips). No exception, no NaN in any output.
- 2026-11-12: recorder replays (`OwnerTripReplayTest`) of trip 19's log and of the five trip archives (trips 14-18): no
  exception (trip 19: all 18,506 fates identical to the phone's).
- 2026-11-12: trip 19's state continued past its log: 108 departures from the five logs grafted on its end through a
  sticky restart (`seed`, `resumeAfterRestart`) with the live presenter, each of the 12 random-settings combinations
  switched at its end, and 60 seeded random fix streams (null, coarse and refused accuracies, zero and negative time
  steps, jumps, auto-pause switches). No exception.
- 2026-11-12, lead (unverified): the second and third processes were most likely sticky restarts of the recording
  service (the third died at foreground-service importance within 4 s; the fourth, which no longer recorded, ran
  fine). No earlier field log on this phone shows a sticky restart (every `start` record of trips 14-19 reads
  `sticky:false`), so that path is untried on Android 16, where a location foreground service started from the
  background can be refused at `startForeground` (`ForegroundServiceStartNotAllowedException` or `SecurityException`,
  uncaught in `RecordingService.publishAdopted`, which only runs after the whole trip is re-smoothed). That would explain
  the loop, not the first crash.
- 2026-11-12: an emulator run of the deployed APK (for the stack) was not done: no system image is installed on the host
  and downloading one was not authorised in that session.

## Fix
Diagnostics first (ADR 0007 addendum 2026-11-12): `fieldlab/CrashCapture.kt` records the stack trace of a crash in
`fieldlog/exits.ndjson` and flushes the recording's field log first; it caught the `OutOfMemoryError` above.

Then (2026-11-12, `fix/global-map-oom`): the global map streams its history one trip at a time
(`ui/map/GlobalMapLoader.kt`, `TripDao.getTripSpans*` then `getPointsOfTripBetween`), cancellable between trips, and
keeps per trip only packed geometry (`TripLevels`: primitive arrays, `PackedLine`, `PackedPositions`) in a
least-recently-used cache bounded to 24 MB (`TripLevelsCache`), with levels of detail by zoom and viewport
(`LevelOfDetail`, owner's design). Owner exports: 4 MB kept instead of 18, 34 MB peak (the largest 60 000-point trip
being built) instead of 125; five times the data: 15 MB kept. HUD totals and 2 m lines identical, HALO points within
1 cm. The Stats tab reads one completed trip at a time and keeps slim points (`StatsPoints`: 23 MB instead of 56;
still linear, `TODO.md` §4).
`GlobalMapLoaderTest` bounds the structures for 20 trips of 60 000 points.

Lesson: a reload that reads "all points" scales with the owner's whole history; on Android the 256 MB Java heap is
the real budget, and a ViewModel of a bottom-bar tab outlives its screen. Load per trip, keep packed results, bound the
cache.

## Recurrences

## Links
`TODO.md` §3 (crash loop while recording, 0.27.2, closed); ADR 0007 addendum 2026-11-12;
`recording/2026-10-20-orphan-recovery-races-sticky-restart.md` (sticky restart and orphan recovery).
