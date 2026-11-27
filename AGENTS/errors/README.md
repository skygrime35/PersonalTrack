# AGENTS/errors/ — Fixed-error registry

Capitalised debugging knowledge: every non-trivial error already solved becomes a readable
record, so an investigation is never replayed from scratch.

**Before fixing a bug**: `grep -ril "<symptom keyword>" AGENTS/errors/`, then read the index
below. Record found → restart from its `## Attempts` section, do not repeat what already
failed, dig on from what is known.

**After fixing**: create the record if it does not exist, otherwise extend `## Attempts` (new
try) or `## Recurrences` (the symptom came back), and update `last_seen`/`status` — in the
**same commit** as the fix.

**Threshold**: an error deserves a record when the investigation cost real effort (non-obvious
cause, more than one attempt, an environment or tooling trap). A typo or a trivial mistake does
not.

**Domains** — exactly 6 allowed subfolders, one per domain:

| Domain | Covers |
|---|---|
| `app` | Compose UI, navigation, view models, theme, permission UX |
| `map` | MapLibre, styles, offline areas, DEM/hillshade, renderers |
| `recording` | Foreground service, GPS/fused location, Quick Settings tile, process death |
| `data` | Room, migrations, DAOs, GPX, backup/restore, trip operations |
| `tooling` | Gradle, ktlint, Android Lint, unit tests, Robolectric, pre-commit, guardrail scripts |
| `deploy` | `scripts/deploy.sh`, `scripts/bump.sh`, nginx, docker compose, download pages |

**File name**: `<domain>/<YYYY-MM-DD>-<slug>.md`, date = first occurrence, slug in ASCII
short out-and-back-case without accents.

**Boundary with the neighbouring registers**: `AGENTS/errors/` = fixing knowledge (how it was
solved); `TODO.md` = **uncorrected** debt — a record with status `open` points to the matching
`TODO.md` entry; `AGENTS/adr/` = structural decisions, not incidents.

Mechanically checked by `scripts/check_errors_registry.py` (pre-commit hook
`check-errors-registry`): frontmatter keys, allowed domain, allowed status, section titles, and
presence in the index below.

## Record template

```markdown
---
symptom: "<exact error message or observed behaviour, greppable>"
domain: app|map|recording|data|tooling|deploy
status: fixed|worked-around|open|recurrent
first_seen: YYYY-MM-DD
last_seen: YYYY-MM-DD
---
# <Title>

## Symptom
(exact message, reproduction context, device or emulator, Android version)

## Location
(files, packages, paths)

## Why it matters
(impact, root cause)

## Attempts
(dated list: what was tried and the result — failures included)

## Fix
(what worked, commit)

## Recurrences
(dates + link to the attempt added)

## Links
(ADR, TODO.md entry, related records)
```

## Index

| Symptom | Domain | Status | Record |
|---|---|---|---|
| Gradle build fails mid-run (`package org.gradle.api does not exist`), `~/.gradle/wrapper/dists` empty after | tooling | fixed | [tooling/2026-09-02-gradle-dist-wiped-by-clean-disk-cron.md](tooling/2026-09-02-gradle-dist-wiped-by-clean-disk-cron.md) |
| `dl.google.com` 404 on every SDK URL, `sdkmanager` cannot fetch packages (IPv6 path) | tooling | worked-around | [tooling/2026-09-02-dl-google-com-404-over-ipv6.md](tooling/2026-09-02-dl-google-com-404-over-ipv6.md) |
| Frequent multi-second holes in recorded traces, straight lines across real movement, phantom segment breaks, small jumps while walking slowly | recording | fixed | [recording/2026-09-11-quality-gates-shred-trace-into-holes.md](recording/2026-09-11-quality-gates-shred-trace-into-holes.md) |
| Empty space between two parts of a trace although the recording was never stopped; trace restarts away from where an auto-pause ended | recording | fixed | [recording/2026-10-12-empty-space-between-trace-parts.md](recording/2026-10-12-empty-space-between-trace-parts.md) |
| Smoothed trace folds a roundabout into a spike, corners unrounded, raw view fine; bearing 0 / frozen / random with a speed (emulator `geo fix`) | recording | fixed | [recording/2026-10-12-wrong-bearing-folds-smoothed-trace.md](recording/2026-10-12-wrong-bearing-folds-smoothed-trace.md) |
| Dashed join not drawn: empty space where a long gap should be dashed; a `line-dasharray` layer draws nothing though `queryRenderedFeatures` finds it (emulator `swiftshader_indirect` only; also no icons, no labels) | map | fixed | [map/2026-10-12-dashed-join-not-drawn.md](map/2026-10-12-dashed-join-not-drawn.md) |
| Smoothed trace draws an out-and-back needle at a signal break, a stop of an old trip as a cloud of jumps, 1 s recordings shredded into raw fixes | recording | fixed | [recording/2026-10-12-needles-at-breaks.md](recording/2026-10-12-needles-at-breaks.md) |
| Emulator vanishes while switching the global map to or from Heatmap; no app crash, apport: `qemu-system-x86_64-headless` signal 11 (`-gpu swiftshader_indirect`) | tooling | worked-around | [tooling/2026-10-12-emulator-segfault-swiftshader-heatmap.md](tooling/2026-10-12-emulator-segfault-swiftshader-heatmap.md) |
| Trip detail cuts roundabouts and ramps on a long trip (over 3000 points), straight chords across a roundabout up to 29 m off the smoothed line | map | fixed | [map/2026-10-14-stride-thinning-cut-corners.md](map/2026-10-14-stride-thinning-cut-corners.md) |
| Live distance (notification, Record screen) creeps up during a long indoor stop and drops back at stop | recording | fixed | [recording/2026-10-14-live-distance-creeps-during-indoor-stop.md](recording/2026-10-14-live-distance-creeps-during-indoor-stop.md) |
| Auto-pause resumes indoors while the phone lies still: short segments of indoor scribble, distance and moving time counted at a stop (3 s, fused provider) | recording | fixed | [recording/2026-10-15-false-autopause-resume-indoors.md](recording/2026-10-15-false-autopause-resume-indoors.md) |
| Trip started indoors draws a scribble at its start: a first segment of a few dozen fixes around the stay point, distance and moving time counted, although auto-pause engaged | recording | fixed | [recording/2026-10-19-indoor-start-jitter-kept-by-purge.md](recording/2026-10-19-indoor-start-jitter-kept-by-purge.md) |
| Trip marked COMPLETED while the notification keeps recording points into it, after a system restart of the recording service (`START_STICKY`) | recording | fixed | [recording/2026-10-20-orphan-recovery-races-sticky-restart.md](recording/2026-10-20-orphan-recovery-races-sticky-restart.md) |
| Live trace takes 5 s or more to appear when coming back to the app during a recording; old part shown, recent part missing | map | fixed | [map/2026-10-21-live-trace-late-on-reopen.md](map/2026-10-21-live-trace-late-on-reopen.md) |
| `Dispatchers.Main is used concurrently with setting it` in a ViewModel test tearDown/setUp, then `lateinit property db has not been initialized`, or `UncaughtExceptionsBeforeTest` (connection pool closed); full suite only, under load | tooling | fixed | [tooling/2026-10-12-main-dispatcher-race-leaked-viewmodel-scopes.md](tooling/2026-10-12-main-dispatcher-race-leaked-viewmodel-scopes.md) |
| Trip moving time minutes above the Doppler references: pairs touching fixes without speed counted whole, short vehicle stops and 3 s / 7 s stops counted as moving | recording | fixed | [recording/2026-10-21-moving-time-over-doppler-references.md](recording/2026-10-21-moving-time-over-doppler-references.md) |
| Ultra-precision walk with 2-3 fixes a second drawn 10-18 m beside its own 3-4 m fixes (biased walking bearing) | recording | open | [recording/2026-10-21-sub-second-walk-drift.md](recording/2026-10-21-sub-second-walk-drift.md) |
| Indoor walk cut by the drawn line, stop parked 15-20 m off the fixes' cluster, Doppler about 0.1 m/s while the fixes walk | recording | fixed | [recording/2026-10-21-indoor-walk-cut-under-still-doppler.md](recording/2026-10-21-indoor-walk-cut-under-still-doppler.md) |
| Auto-pause switched off while paused stores the held stillness (phantom segments during a long indoor stay); switched on, pauses on the first fix against a stale anchor | recording | fixed | [recording/2026-11-08-autopause-switch-releases-held-fixes.md](recording/2026-11-08-autopause-switch-releases-held-fixes.md) |
| Field-log replay disagrees with the app at settings switches (`held>stored`, `interval_mismatches` > 0) | tooling | fixed | [tooling/2026-11-08-fieldlog-replay-diverges-at-settings-switch.md](tooling/2026-11-08-fieldlog-replay-diverges-at-settings-switch.md) |
| Auto-pause off: a phone lying still counts 160-230 m and 3-4 min per hour at 3-12 s, loops drawn, night jumps of 130-210 m followed | recording | fixed | [recording/2026-11-09-still-phone-counts-at-sparse-cadence.md](recording/2026-11-09-still-phone-counts-at-sparse-cadence.md) |
| Paused departure released late at 12 s (rel 1), the drive's start missing; a fix refused at the ceiling between two held fixes | recording | fixed | [recording/2026-11-10-departure-cut-at-refused-fix.md](recording/2026-11-10-departure-cut-at-refused-fix.md) |
| Auto-pause off, a stop on network fixes: a new segment every few minutes (13 dashed joins in 40 min) | recording | fixed | [recording/2026-11-10-segments-shredded-at-network-stop.md](recording/2026-11-10-segments-shredded-at-network-stop.md) |
| Driving at 12 s, 100 m network fixes without speed drawn 120-150 m off the line, a needle | recording | fixed | [recording/2026-11-10-network-fix-needle-while-driving.md](recording/2026-11-10-network-fix-needle-while-driving.md) |
| A car's 1 Hz departure drawn from the road 60 m off, the car-park exit missing; a 43 m step in 1 s under a 2.2 m/s reading after the start fixes | recording | fixed | [recording/2026-11-11-departure-start-dragged-to-road.md](recording/2026-11-11-departure-start-dragged-to-road.md) |
| Preprod 0.27.2/0.27.3 crashes (exit reason crash) opening the map or while recording: `OutOfMemoryError`, global map read the whole history at once | recording | fixed | [recording/2026-11-12-crash-loop-while-recording-0272.md](recording/2026-11-12-crash-loop-while-recording-0272.md) |
| Short real walks near a stay point (20 m out and back) drawn and credited 0 m, collapsed into a still stop under exact-zero readings | recording | worked-around | [recording/2026-11-15-short-walks-swallowed-by-asserted-stop.md](recording/2026-11-15-short-walks-swallowed-by-asserted-stop.md) |
| A car's 3 s departure drawn across a building, 47 m off; first moving readings at 5.5-6 m/s pointing east (90.3, 95.3 deg) while driving north | recording | fixed | [recording/2026-11-18-departure-drawn-across-building-placeholder-bearing.md](recording/2026-11-18-departure-drawn-across-building-placeholder-bearing.md) |
| A drive of kilometres credited 0 km: GPS position frozen for minutes (same point, exact-zero speed) between holes over 60 s, dashed joins counting nothing | recording | fixed | [recording/2026-11-18-moving-hole-credited-zero.md](recording/2026-11-18-moving-hole-credited-zero.md) |
