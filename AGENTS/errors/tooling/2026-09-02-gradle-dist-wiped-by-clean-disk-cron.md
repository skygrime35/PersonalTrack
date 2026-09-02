---
symptom: "package org.gradle.api does not exist while compiling LibrariesForLibs.java, or 'Could not determine the dependencies of task' mid-build; ~/.gradle/wrapper/dists empty afterwards"
domain: tooling
status: worked-around
first_seen: 2026-09-02
last_seen: 2026-09-02
---
# Gradle distribution and caches wiped mid-build by the host disk-cleaning cron

## Symptom

A Gradle run that was progressing normally fails with
`GeneratedClassCompilationException: Unable to compile generated sources ... package org.gradle.api does not exist`
(version-catalog accessors), or later tasks fail to resolve dependencies that resolved a minute
earlier. After the failure `~/.gradle/wrapper/dists/` and `~/.gradle/caches/` are empty, and the
next `./gradlew` re-downloads the whole distribution.

## Location

Host, not the repository: `/home/ubuntu/clean_disk.sh`, run by the `ubuntu` crontab every 30
minutes (`*/30 * * * *`). Step 2 of that script runs
`rm -rf /home/ubuntu/.gradle/caches /home/ubuntu/.gradle/wrapper/dists` unconditionally. The
script's own guard only spares Docker cleanup when a GitHub runner job or a fresh `preprod`
container is detected; it never checks for a running Gradle daemon.

## Why it matters

Any Gradle invocation that straddles a `:00` or `:30` boundary can lose its distribution jars and
dependency caches while running. Lint, unit tests and `assembleRelease`/`assemblePreprod` each take
several minutes on this frugal host, so `scripts/deploy.sh` and the promotion checklist are
exposed. The failure looks like a code or toolchain problem and is easy to misdiagnose.

## Attempts

- 2026-09-02: first run of `./gradlew ktlintCheck lintDebug testDebugUnitTest` failed at the
  version-catalog step after 5 min; the daemon was still holding paths under
  `~/.gradle/wrapper/dists/gradle-8.11.1-bin/...` that no longer existed. Stopping the daemon and
  re-running fixed the catalog error but the second run crossed the next half-hour and lost the
  caches again.

## Fix

Work-around only: start Gradle right after a `:00`/`:30` tick and keep single invocations short
(split `ktlintCheck lintDebug testDebugUnitTest` in two runs if needed), and treat this signature
as "cron struck" rather than a code bug. The real fix is on the host and is the owner's call:
exclude `~/.gradle/wrapper/dists` (130 MB, harmless) from `clean_disk.sh`, or make its step 2
skip when a `GradleDaemon` process is alive.

## Recurrences

None yet.

## Links

- `AGENTS/DEPLOYMENT.md` § Host
- `TODO.md` §5 Tooling
