# Changelog

All notable changes to this project are documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/).
Versions track this app's own `versionCode`/`versionName` (see `app/build.gradle.kts`),
bumped together by `scripts/bump.sh`.

## [Unreleased]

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
