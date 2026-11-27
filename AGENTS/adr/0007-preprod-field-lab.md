# ADR 0007 — Preprod-only field instrumentation behind a build-type constant

Date: 2026-11-01 · Status: accepted

## Context

The tracking pipeline is tuned on the owner's own trips (`DOCS/research/tracking-precision-2/bench.md`, "Field trips"),
but a GPX export holds only the stored fixes: what the phone delivered and the recorder dropped (paused, past the
ceiling, refused as a teleport, purged) is gone, and the settings in force (interval, ultra-precision, auto-pause) have to
be inferred from the cadence. Field testing several settings also needs the owner to switch them by hand on the move.

The owner asked, for the preprod app only: a random settings mode (a new combination every 20 to 60 minutes), an
on-device log of every delivered fix with the recorder's decision, every settings change and auto-pause event and the
service lifecycle, and an export of a trip with its log, readable by the replay tooling. The production app must not
carry any of it.

## Decision

- **One compile-time constant, `BuildConfig.FIELD_LAB`**: `false` in `defaultConfig` (release, debug), `true` in the
  `preprod` build type. All the code lives in the main source set (`fieldlab/`, `ui/fieldlab/`,
  `recording/RecordingProbe.kt`), gated at its four entry points: `AppContainer.fieldLab` (null unless the flag),
  `RecordingProbe.create` (the service's hooks, `RecordingProbe.NONE` unless the flag), the Settings section and the trip
  detail action. The constant folds those branches away at compile time and R8 strips the unreferenced classes from the
  release APK.
- **Rejected: a `src/preprod/` implementation with no-op twins in `src/release/` and `src/debug/`.** It would hide the
  code from the debug unit-test run (`testDebugUnitTest` is the project's suite), triple the surface to keep in sync, and
  buy nothing the constant does not already give.
- **The recorder carries hooks, not logic.** `RecordingService` calls a `RecordingProbe` at nine points (create, start,
  trip adopted, each fix with its `FixPipeline.Outcome`, purge, location availability, permission loss, destroy); why a
  fix was not stored is read off the outcome (`FixFateTracker`), so `FixPipeline`, `AutoPauseDetector` and
  `TrackPointProcessor` are untouched, and the replay classifies its own decisions with the same class.
- **A file, not Room**: NDJSON per trip under `noBackupFilesDir/fieldlog/` (no schema change, nothing in the production
  database, outside Android's cloud auto-backup), buffered and flushed every 30 s and on pause and stop, capped at
  50 MB per trip and 500 MB in total.
- **Random settings applied through `SettingsRepository`** (one edit, `setRecordingSettings`), the user's path, so the
  recording service reacts exactly as to a user change. Scheduler: a coroutine in the app scope against a persisted due
  time, re-checked on every delivered fix; no AlarmManager (an exact alarm needs the `SCHEDULE_EXACT_ALARM` grant and a
  receiver in the shipped manifest, an inexact one drifts by many minutes in Doze, and the foreground service already
  keeps the process alive while recording).

## Consequences

- The release build keeps no field-lab behaviour; `FieldLabZipTest` asserts the flag per build type and is run under
  `testReleaseUnitTest` and `testPreprodUnitTest` as well as the debug suite. Checked on the first build: the release
  R8 mapping keeps no `fieldlab` class (`app/build/outputs/mapping/release/mapping.txt`; the preprod one keeps 16).
- The preprod app writes about 8.5 MB per 10 hours at 1 Hz (JVM measure, `FieldLogWriterTest`) and spends about 12 us
  per fix on it on the host; the battery sample every 5 minutes is one system call.
- The logs are private location data like the trips themselves: app-private storage, never uploaded, exported only by
  the owner's own save-as.
- A new field in the log is a format change for `FieldLogTrip` (test sources); the record format is documented in
  `fieldlab/FieldLogRecords.kt`.

## Addendum 2026-11-09 — process-exit reasons

Two owner recordings ended with no stop, no service `destroy` record and no sticky restart: the process was killed
without the service seeing it (a swipe from recents on HyperOS, or a system kill). The service log cannot say which, so
at process start `FieldLab` reads `ActivityManager.getHistoricalProcessExitReasons(packageName, 0, 16)` (API 30+; on
API 29, the minSdk, nothing is logged) and `ExitReasonCapture` appends one `exit` record per death newer than the last
one seen to a global `fieldlog/exits.ndjson`. The newest timestamp is persisted in the `field_lab` DataStore, so each
death is logged once. The file is capped at 1 MB (writing stops, tiny in practice), exempt from `FieldLogFiles.prune`, and
included in both export archives (`exits.ndjson` in a trip archive, `fieldlog/exits.ndjson` in the all-logs one) and in
their manifest. Same gate as the rest: it runs inside `FieldLab`, which exists only under `BuildConfig.FIELD_LAB`.
Rejected: tying each record to a trip id (the system reports a death after the fact, with no trip; the reader pairs
`ts` with a trip's session records); `subReason` (not public API).

## Addendum 2026-11-12 — crash capture

The 0.27.2 preprod app crashed three times in 30 s while recording (`exit` records `crash`, code 4, Java), and nothing
said where: `ApplicationExitInfo` keeps a trace only for ANRs and native crashes, the device logs are out of reach, and
the trip's field log had lost its last 20 s to the 30 s write buffer. So `FieldLab` now installs `CrashCapture` as the
process's default uncaught-exception handler at startup (same gate: `FieldLab` exists only under
`BuildConfig.FIELD_LAB`). On a crash it flushes the recording's field log (`FieldLab.activeLog`, set by
`FieldLogSession` while it writes one), appends one `crash` record (thread, exception class, message, stack trace with
its causes, cut at 8 KB, build sha) to `fieldlog/exits.ndjson` (same 1 MB cap, both exports), then hands the exception
to the handler it replaced, so the process dies exactly as before. Its own failures are swallowed. The stack is
R8-obfuscated: it is read with the `mapping.txt` of the build its `sha` names (`retrace`). Rejected: a separate
`crashes.ndjson` (one more file in both exports and the manifest for a record that belongs beside the `exit` it
explains); catching and surviving the exception (a crash must stay a crash: a hidden failure in the recorder would
corrupt a trip silently).
