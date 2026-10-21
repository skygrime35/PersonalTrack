---
symptom: "Live trace takes 5 s or more to appear when coming back to the app during a recording (background, swipe-away, cold start); old part shown, recent part missing"
domain: map
status: fixed
first_seen: 2026-10-21
last_seen: 2026-10-21
---
# Live trace late when coming back to a running recording

## Symptom
Owner, preprod 0.25.7, real phone, 3 s cadence, auto-pause on, trips of several hours: after putting the app in
the background or closing it (swipe-away, the recording service keeps the process alive) and reopening it, the
trace "takes at least 5 s to appear". Reproduced on the emulator (API 34, release build signed with the debug
key, 3,600 points at 3 s and 28,800 points at 1 s injected into the RECORDING trip with `sqlite3` as root):
the screen first draws the track it had when it left, and the part recorded while away is drawn 4.5 to 4.8 s
later.

## Location
`map/LiveRenderGate.kt` (the 5 s upload throttle of `ui/record/RecordLiveRender.kt` and `LiveGradientGate`),
`data/trips/LiveTrackFeed.kt` and `stats/LiveTrackPresenter.kt` (the shared live feed behind
`AppContainer.liveTrack`, `stateIn(WhileSubscribed(5 s))`).

## Why it matters
Three costs added up on every return after more than 5 s (10 s from the background: the ViewModel's own 5 s
`WhileSubscribed` comes first), measured with logcat markers (activity start, feed start, feed update duration,
render decision, render done):
1. **The throttle held the catch-up back** (the dominant one): the returning screen first draws the cached
   `StateFlow` value, which arms the 5 s window; the catch-up arriving a moment later got
   `RenderAfter(4,5xx-4,8xx ms)`. Emulator, 3,600 points: complete trace 6.6 s after `onStart` from the
   background, 7.7 s after `onCreate` after closing the app (style ready at 2.4 s).
2. **The feed re-smoothed the whole trip**: each collection created its own `LiveTrackPresenter`, so a restart
   lost the frozen prefix. JVM (Robolectric Room): every (re)collection 1.0-1.2 s to its first emission
   (3,600 and 28,800 points); emulator: 163-378 ms (3,600), 467-1,391 ms (28,800), 1.7-2.4 s on a cold process.
3. **`sample(1 s)`** held even a collection's first value back for up to a second.

Not causes (measured): the MapLibre style or map recreation (the map survives a background trip; after a
swipe-away the new map's style load bounds the first frame either way), the EGM96 parse (14 ms JVM), the
`RenderedLine`/GeoJSON upload (20-190 ms for 28,800 points on the emulator). Still O(trip): Room's query of
every point on the restart (about 2 s for 28,800 points on the loaded emulator), `TODO.md` section 4.

## Attempts
- 2026-10-21: debug build on the emulator: unusable for timings (full smoothing of 3,600 points 3.5 s,
  a single appended point 0.5 s: debuggable ART). Switched to `assembleRelease` + `apksigner` with the debug key.
- 2026-10-21: JVM benchmark of the smoother (3,600 points 25 ms, 28,800 points 60-100 ms on the host JVM):
  smoothing alone cannot explain 5 s, which pointed at a structural delay.
- 2026-10-21: emulator before/after on the same session. Tooling traps on this host (load 10-19 on 6 cores):
  system_server soft-reboots (`FallbackHome` in focus, app process gone), the location service hangs
  (`dumpsys location` DUMP TIMEOUT, no fix reaches the app), System UI ANR dialogs, and the MapLibre GL surface
  restore stalls the main thread 1.5-2.5 s after `onStart` (`swangle_indirect`; not representative of a phone).
  Growth while away simulated by appending rows with `sqlite3` when no fix arrived.

## Fix
- `LiveRenderGate` throttles growth only (`reachMs`: the newest fix's time): a catch-up reaching a whole
  window of recording past the drawn track, and a re-presentation of the drawn span (smoothed twin of a
  preview, toggle, purge), draw at once.
- `LiveTrackFeed` owns one `LiveTrackPresenter` for its lifetime (guarded by its monitor): a restart
  re-smooths only the new points plus the unfrozen minute (JVM test: 240 points instead of 1,620).
- `throttleLatest` instead of `sample`: the first input of a collection goes through at once.
- `LiveTrackPresenter.preview`: from 2,000 points to re-smooth (first presentation, cold start), the straight
  track is emitted first.
- The EGM96 grid is parsed off the main thread when `MainActivity` starts.

Emulator after (complete trace): 3,600 points 1.7 s from the background, 3.0 s after closing (= style ready);
28,800 points 3.1-4.8 s and 3.1-5.4 s (before 6.3 s and 7.9 s), the rest being the Room query. Cold start
(process killed, service restarted) stays bounded by the cold Room query: first trace 5.7-8.5 s (raw) against
8.6 s before, on a host whose load varied run to run.

## Recurrences

## Links
- `AGENTS/ARCHITECTURE.md` § Tracking precision, "Coming back to a running recording".
- `TODO.md` section 4 (full re-query of the trip's points).
- Emulator material: `/home/ubuntu/tools/personaltrack-emu/runs/fast-reopen/` (`setup.sh`, `reopen.sh`,
  `grow.sh`, `log-B*` before, `log-A*`/`log-F*` after).
