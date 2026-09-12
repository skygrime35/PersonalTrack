# Changelog

All notable changes to this project are documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/).
Versions track this app's own `versionCode`/`versionName` (see `app/build.gradle.kts`),
bumped together by `scripts/bump.sh`.

## [Unreleased]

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
