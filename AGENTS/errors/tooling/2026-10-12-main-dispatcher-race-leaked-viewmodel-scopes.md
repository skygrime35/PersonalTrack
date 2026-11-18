---
symptom: "IllegalStateException: Dispatchers.Main is used concurrently with setting it (resetMain/setMain, isDispatchNeeded, scheduleResumeAfterDelay); then UninitializedPropertyAccessException: lateinit property db has not been initialized; or UncaughtExceptionsBeforeTest (connection pool has been closed)"
domain: tooling
status: fixed
first_seen: 2026-10-12
last_seen: 2026-10-15
---
# Leaked ViewModel scopes race `Dispatchers.setMain`/`resetMain` in the unit-test suite

## Symptom

The full `./gradlew testDebugUnitTest` failed intermittently under host load (at least 4 times
between 2026-10-12 and 2026-10-15), each failing class passing when run alone. Failing classes:
`StatsViewModelTest`, `GlobalMapHudSummaryTest`, `HistoryViewModelTest`, earlier
`SettingsViewModelTest` and `BackupManagerTest`. Traces:

- `IllegalStateException: Dispatchers.Main is used concurrently with setting it` thrown from
  `TestMainDispatcher.resetDispatcher` (`Dispatchers.resetMain()` in a `tearDown`) or `setMain` (a
  `setUp`), or from `isDispatchNeeded`/`scheduleResumeAfterDelay` inside a coroutine still running;
- followed by `UninitializedPropertyAccessException: lateinit property db/collectorScope has not been
  initialized` in `tearDown` (the `setUp` had died at its first line, `setMain`);
- or `kotlinx.coroutines.test.UncaughtExceptionsBeforeTest` at the start of an unrelated `runTest`
  test, the collected exception being `IllegalStateException: Cannot perform this operation because
  the connection pool has been closed` from `GlobalMapViewModel.loadHistorical` of an earlier test.

## Location

`app/src/test/kotlin/com/personaltrack/ui/**/*ViewModelTest.kt`, `GlobalMapHudSummaryTest`,
`SettingsRepositoryTest`; `AppContainer.liveTrack`'s sharing scope.

## Why it matters

Root cause: every test class runs in one Robolectric JVM fork (no `forkEvery`, `maxParallelForks`
1), and `Dispatchers.Main` is one process-wide `TestMainDispatcher` whose delegate `setMain`/
`resetMain` swaps, refusing to do so while another thread reads it. No test ever cleared its
ViewModels: their `viewModelScope` (`Dispatchers.Main.immediate`) outlived the test. A Room
invalidation re-query (`arch_disk_io_*`) or a `withContext(Dispatchers.Default/IO)` still in flight
when the test ended resumed onto Main from that background thread (an `UnconfinedTestDispatcher`
runs it in place), touching `Dispatchers.Main` while the test thread ran `resetMain` or the next
test's `setMain`. Same race for collectors launched in `GlobalScope` or ad-hoc scopes that were
cancelled but never awaited (their `WhileSubscribed` stop timer is a `delay` on Main). When the
late query hit the database the test had just closed, its exception was uncaught and reported by
the next `runTest`. Host load only widens the window, hence "flaky".

Evidence (2026-10-15): a probe that, after each test's cleanup, installed a logging dispatcher as
Main for 300 ms recorded 245 Main accesses from other threads after 81 tests of the seven classes
(StatsViewModelTest 168, RecordViewModelTest 40, GlobalMapViewModelTest 36, HistoryViewModelTest 1),
stacks ending in `DispatchedCoroutine.afterResume` / `ScopeCoroutine.afterCompletion` on
`DefaultDispatcher-worker-*` and `arch_disk_io_*`, and `StartedWhileSubscribed.command` delays; the
same run failed `SettingsViewModelTest` with `UncaughtExceptionsBeforeTest`. After the fix, the same
probe recorded 0.

## Attempts

- 2026-08-30 (e36ff36): `RecordViewModelTest` ends the recording before `tearDown` so the
  `currentTripName` Room observer unregisters first. Narrowed one path; the ViewModel still leaked.
- 2026-08-31 (b3497ba): `GlobalMapViewModel.historical` reverted to its own Room subscription so
  construction under `UnconfinedTestDispatcher` does not pull the IO load eagerly. Same: one path
  closed, the scope still leaked.
- 2026-10-15: instrumentation above confirmed the leak, then the fix below. First full-suite runs with
  it: 2 green, the third failed on the unrelated `RecordViewModelTest` race described under Fix.

## Fix

`app/src/test/kotlin/com/personaltrack/testing/MainDispatcherRule.kt`, one JUnit rule used by every
test that sets Main: it sets Main before the test and, after it, clears each `register`ed ViewModel
through a `ViewModelStore` (`onCleared`, scope cancelled), cancels each rule `scope`, waits until
all those jobs are really completed (running the test scheduler's current tasks; fails the test
after 10 s with the stuck children instead of leaking them), then runs the `closeAtEnd` actions
(Room databases) and only then `resetMain`. It runs even after a failed `@Before`, and only tears
down what was registered, so no `lateinit` is read uninitialized. `GlobalScope` and ad-hoc
collector scopes became rule scopes. Production change, behaviour identical: `AppContainer` takes an
optional `liveTrackScope` (default the former `SupervisorJob() + Dispatchers.Main.immediate`) so
`RecordViewModelTest` can stop the shared live-track feed with the test. Never fixed by retries or
`@Ignore`.

Separate race found by the verification runs (third full run, 2026-10-15), not a dispatcher leak:
`RecordViewModelTest` "lastCompletedTrip mirrors the newest entry of resumableTrips" failed
`expected:<2> but was:<1>`: it awaited `resumableTrips` then read `lastCompletedTrip`, a second
`stateIn` hop updated on the Room thread just after. It now awaits `lastCompletedTrip` itself.

## Recurrences

(none)

## Links

Rule: `AGENTS.md` § Conventions (tests that use `Dispatchers.Main`).
