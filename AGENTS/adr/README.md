# Architecture Decision Records (ADR)

Structural decisions of PersonalTrack, in [MADR](https://adr.github.io/madr/) format
(Markdown Architectural Decision Records), in English like the rest of the documentation.

## Convention

- **Format**: MADR — `## Context`, `## Decision`, `## Rationale` / `## Consequences`,
  `## Alternatives considered`. Header line: `Date: YYYY-MM-DD · Status: <status>`.
- **Immutable numbering**: a number, once assigned, never changes — not even when the ADR is
  superseded. A revised decision gets a new ADR that references the old one.
- **One ADR per structural decision**: architecture choice, blocking tooling convention,
  cross-cutting rule. A local implementation detail belongs in `AGENTS/ARCHITECTURE.md`, not
  here.
- **Statuses**: `proposed` → `accepted` → `superseded by ADR-XXXX` (or `obsolete` when there is
  no successor). An ADR whose feature was parked keeps its status and gains a note in the table
  below.
- **Updating**: an accepted ADR is not edited lightly. If the decision evolves, write a new ADR
  and set the old one's status to `superseded by ADR-XXXX`.

## ADR table

| No. | Title | Status |
|----|-------|--------|
| [0001](0001-offline-maps.md) | Offline maps: MapLibre `OfflineManager` + OpenFreeMap, not PMTiles | accepted |
| [0002](0002-dem-offline-store.md) | DEM offline store: standalone SQLite + app-scoped OkHttp downloader | accepted |
| [0003](0003-corridor-3d-chunks.md) | Corridor 3D prefetch: persistent chunk queue + two refcounted stores | accepted (feature parked in 0.4.1 — see `AGENTS/terrain3d-parked.md`) |
| [0004](0004-develop-main-preprod-flow.md) | `develop`/`main` flow with a side-by-side `preprod` build type | accepted (download pages superseded by 0008) |
| [0005](0005-tracking-precision-pipeline.md) | Tracking precision: raw-authoritative storage, read-time presentation, offline-only signal fusion | accepted, superseded in part (0.20.0: recording back to 0.18.0, elevation down to the geoid; 0.21.0: by ADR 0006) |
| [0006](0006-record-everything-robust-smoothing.md) | Record every fused fix, smooth robustly at read time, measure the smoothed geometry | accepted |
| [0007](0007-preprod-field-lab.md) | Preprod-only field instrumentation (random settings, field log, field export) behind `BuildConfig.FIELD_LAB` | accepted |
| [0008](0008-distribute-through-github-releases.md) | Distribute through GitHub Releases (supersedes the page part of 0004) | accepted |
