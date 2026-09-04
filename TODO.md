# TODO — PersonalTrack (debt register)

> **Convention**: a `TODO §N` marker in the code is a pointer to a section of this file — the
> only `TODO` form `scripts/check_no_todos.py` accepts. The `§N` numbers are **immutable**: never
> renumber, never reuse a retired number. A new item goes into the matching section; a new
> section takes the next free number.
>
> **This file is for debt**: known defects, deliberate shortcuts, missing pieces of an existing
> feature. Product ideas go to `DOCS/IDEAS.md`. Solved non-trivial errors go to `AGENTS/errors/`
> (an error record with status `open` links back to its entry here).
>
> **Format**: `- [ ]` open, `- [x]` done (kept with the date and what closed it — the history is
> the value). State the observed fact, the file, and what makes it non-trivial. No emoji.

## Index

| Domain | Section |
|---|---|
| App (Compose UI, navigation, view models) | §1 |
| Map (MapLibre, offline, DEM) | §2 |
| Recording (service, GPS, tile) | §3 |
| Data (Room, migrations, GPX, backup) | §4 |
| Tooling (Gradle, lint, tests, guardrails) | §5 |
| Deploy (scripts, host, pages) | §6 |
| Docs (agentic documentation) | §7 |

---

## §1 App

_(empty)_

## §2 Map

_(empty)_

## §3 Recording

_(empty)_

## §4 Data

_(empty)_

## §5 Tooling

- [ ] **Anti-monolith allowlist to drain** (introduced 2026-09-01 with the pre-commit gate):
  `scripts/check_file_size.py` enforces 400 LOC per file and 75 LOC per function.
  `scripts/monolith_allowlist.txt` grants a 600 LOC tolerance (warning beyond) and a full
  exemption from the function-LOC check to the **21 files already over threshold** when the gate
  landed, so it started green with zero refactor. Every entry there is debt, not an endorsement.
  Read the list — it records each file's measured LOC and its biggest function — before working
  in a listed file, and split it in the same commit whenever the change already touches its
  structure. Worst first (file LOC / biggest function): `ui/record/RecordScreen.kt` 1067 /
  `RecordingContent()` 584 · `ui/map/GlobalMapScreen.kt` 961 / `GlobalMapScreen()` 625 ·
  `ui/settings/SettingsScreen.kt` 648 · `ui/common/WaypointRelocate.kt` 617 /
  `RelocateContent()` 460 · `ui/common/WaypointDetailSheet.kt` 558 / `WaypointDetailSheet()` 386
  · `ui/history/TripDetailScreen.kt` 520 / `TripDetailScreen()` 369. Target: zero active entry.

- [x] **Host cron wipes Gradle mid-build** (found and fixed 2026-09-02): `/home/ubuntu/clean_disk.sh`
  now skips its Gradle purge while a Gradle/Kotlin daemon is alive and keeps `wrapper/dists`.
  Remaining host constraint, not fixable from this repo: RAM. R8 (`minify*WithR8`) dies when the
  host swaps heavily (other sessions' `tsc`/`eslint` fleets); run deploys when `free -m` shows
  more than about 2.5 GB available. Record:
  `AGENTS/errors/tooling/2026-09-02-gradle-dist-wiped-by-clean-disk-cron.md`.

## §6 Deploy

_(empty)_

## §7 Docs

_(empty)_
