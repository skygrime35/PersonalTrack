---
symptom: "Trip marked COMPLETED (end time, distance, moving time frozen; no recording shown in the app) while the notification keeps recording points into it, after the system restarted the recording service"
domain: recording
status: fixed
first_seen: 2026-10-19
last_seen: 2026-10-21
---
# Orphan recovery races a sticky service restart

## Symptom
Owner's 2026-10-19 trip went on recording after a probable process death and `START_STICKY` restart of
`RecordingService`. By the code, such a restart could leave a `COMPLETED` trip receiving points (its stored
totals and `endTs` frozen at the restart, the Record screen idle while the notification records), or, the
other way round, a trip finalized just before the service read it. Not reproduced on a device; established
from the code and reproduced by a deterministic JVM test.

## Location
`recording/RecordingControllerImpl.kt` (`recoverOrphanTripIfAny`, launched from `init`, i.e. from
`AppContainer` in `PersonalTrackApp.onCreate`), `recording/RecordingService.kt` (`beginRecording`,
`enqueueInsert`), `data/db/Daos.kt`.

## Why it matters
A sticky restart creates a new process: `Application.onCreate` runs first (Android guarantees it before any
component's `onCreate`) and launches the recovery on `Dispatchers.IO`; the service's `onStartCommand` follows
on main and launches `beginRecording`. Nothing ordered the two afterwards. Interleavings:
1. Recovery reads the trip, service reads it (still `RECORDING`), recovery marks it `COMPLETED`, service
   inserts every later fix into the `COMPLETED` trip (`insertPoint` never checked the state). The defect.
2. Service reads, then recovery finalizes: same outcome.
3. Recovery finalizes, then service reads: no active trip, service stops. Safe, session ended.
Root cause: two actors decided "is this trip owned?" from Room alone, where a dead process's trip and a live
one look the same (`RECORDING`); the liveness that distinguishes them is process memory. Secondary: a user
stop during the restart could let the seeding service publish a RECORDING snapshot after the stop reset it.

## Attempts
- 2026-10-20: a Room owner/heartbeat column rejected: needs a migration and a staleness threshold, while
  "a service is alive in this process" is exact and free (it dies with the process).
- 2026-10-20: running the recovery synchronously in `Application.onCreate` rejected: deterministic, but it
  ends every sticky-restarted session, against `START_STICKY`'s purpose and `FixPipeline.resumeAfterRestart`.
- 2026-10-20: posting the recovery behind the service's start messages rejected: since Android 14 services
  start in `finishAttachApplication`, after `Application.onCreate` returns; no ordering to rely on.

- 2026-10-21: remaining edge, the auto-pause cleanup (`RecordingService.cleanUpStationaryJitter`) deleted
  points without checking the trip state, so a cleanup running as the user stops (or as recovery finishes
  the trip) could delete points from a just-finalized trip whose totals were already computed. Fixed with
  the same pattern, see Fix. Second edge examined and left as is: a late insert from an old service
  instance after a stop followed by an immediate resume of the same trip is accepted (the trip is
  `RECORDING` again). A guard would need a session marker (schema change) and is not needed: the old
  service's `lifecycleScope` is cancelled in `onDestroy` and stop joins `PendingWrites.lastInsert` first,
  so such an insert is at worst a genuine fix of that same trip, which the next finalization recomputes
  from the stored points anyway.

## Fix
`ActiveTripLock` (`recording/`): `serviceAlive` set in the service's `onCreate`, cleared in `onDestroy`; the
recovery checks it and finalizes under one mutex, the service reads its trip under the same mutex
(`adoptActiveTrip`). The recovery waits a 10 s grace so the service normally comes first (resume), runs
once per process (a start or resume in the grace runs it inline, so it cannot later finalize their new
trip). `TripDao.insertPointIfRecording` and `TripDao.completeRecordingTrip` make the per-fix insert and the
finalization conditional on `RECORDING` in one transaction each; a refused insert stops the service
(`stopForEndedTrip`). `stopInternal` finalizes under the lock and the service publishes its adoption only
while the trip is still `RECORDING` (`runIfStillRecording`). A service alive without location permission
ends the trip through `stop()`, since the recovery skipped it. Tests: `OrphanRecoveryRaceTest` (both
orders, the recovery held mid-finalization by a gated DAO while the service is created, a genuine orphan,
a user stop during the restart, a start inside the grace); the mid-finalization test fails with the
service's read outside the lock.
Follow-up 2026-10-21: `TripDao.purgePointsAfterIfRecording` makes the auto-pause purge conditional on
`RECORDING` in one transaction; `cleanUpStationaryJitter` skips the purge and the processor re-seed when it
is refused. Tests: `OrphanRecoveryRaceTest` (purge while recording, purge refused after completion).

## Recurrences
(none)

## Links
`TODO.md` §3 (closed), `AGENTS/ARCHITECTURE.md` § Process-death model,
`recording/2026-10-15-false-autopause-resume-indoors.md` (the restart seeding, `resumeAfterRestart`).
