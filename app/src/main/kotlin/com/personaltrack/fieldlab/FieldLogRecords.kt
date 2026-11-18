package com.personaltrack.fieldlab

import com.personaltrack.data.settings.RecordingSettings

/**
 * The field-log record format (NDJSON, one object per line; read back by the owner-trip replay's `FieldLogTrip`).
 * Every record has `t` (its type) and `w` (wall clock when logged, epoch ms). Types and their fields:
 *
 * - `session`: a recording service session began on a trip: `trip`, `version`, `code` (versionCode), `sha`, `build`,
 *   `device`, `sdk`.
 * - `service`: lifecycle, `ev` = `create` | `start` (`sticky`: restarted by the system after a kill) | `destroy` |
 *   `permission_lost`.
 * - `location`: `ev` = `providers` (`enabled`: the device location switch) | `availability` (`available`: the fused
 *   provider's own report).
 * - `fix`: one delivered fix: `time`, `ern` (elapsedRealtimeNanos), `lat`, `lon`, `alt`, `acc`, `vacc`, `spd`, `sacc`,
 *   `brg`, `bacc`, `prov`, `mock` (each omitted when the fix has no such reading), `int` (the interval handed to the
 *   pipeline, ms), `res` ([FixFateTracker.Fate] code), `rel` (fixes held during the pause released with this one, when
 *   any).
 * - `pause`: auto-pause engaged; `anchor` (the detector's anchor time) unless it engaged by a restart.
 * - `resume`: the pause ended (`rel` as on the fix). A held fix never released keeps its `held` fate: those before a
 *   departure's start, and all of them when the pause ends because auto-pause was switched off (`rel` 0, since
 *   2026-11-08: the recording goes on from the current fix).
 * - `purge`: the jitter stored before a pause was deleted: every stored point after `after` (epoch ms), `n` of them.
 * - `settings`: the recording settings in force, `src` = `start` (at session start) | `user` | `random`
 *   ([RandomSettingsMode]): `interval` (s), `ultra`, `autopause`.
 * - `battery`: every 5 min: `pct`, `charging`, `saver`.
 * - `exit` (only in the global `exits.ndjson`, [ExitReasons.record]): a past process death the system reported at
 *   startup: `ts` (its time), `reason` (name) and `code` (`ApplicationExitInfo.REASON_*`), `status`, `importance`, `pss` and
 *   `rss` (KB), `desc`, `proc`. `w` is when it was read, not when it happened.
 * - `crash` (only in the global `exits.ndjson`, [CrashCapture.record]): an uncaught exception, written by the dying
 *   process itself: `thread`, `exc` (class), `msg` (first 512 chars), `version`, `code`, `sha`, `stack` (the stack trace
 *   with its causes, R8-obfuscated in preprod, first [CrashCapture.MAX_STACK_CHARS] chars) and `truncated` (true when
 *   cut). `w` is the time of the crash; the system's own `exit` record for that death follows at the next start.
 * - `cap`: the file reached its cap, fix records are dropped from here on ([FieldLogWriter]).
 */
object FieldLogRecords {
    fun session(
        w: Long,
        tripId: Long,
        build: BuildInfo,
    ): String =
        FieldLogJson.line(
            "t" to "session",
            "w" to w,
            "trip" to tripId,
            "version" to build.versionName,
            "code" to build.versionCode,
            "sha" to build.sha,
            "build" to build.buildType,
            "device" to build.device,
            "sdk" to build.sdk,
        )

    fun service(
        w: Long,
        event: String,
        sticky: Boolean? = null,
    ): String = FieldLogJson.line("t" to "service", "w" to w, "ev" to event, "sticky" to sticky)

    fun location(
        w: Long,
        event: String,
        on: Boolean,
    ): String =
        FieldLogJson.line(
            "t" to "location",
            "w" to w,
            "ev" to event,
            if (event == "providers") "enabled" to on else "available" to on,
        )

    fun fix(
        w: Long,
        fix: FieldFix,
        intervalMillis: Long,
        result: FixFateTracker.Result,
    ): String =
        FieldLogJson.line(
            "t" to "fix",
            "w" to w,
            "time" to fix.time,
            "ern" to fix.elapsedRealtimeNanos,
            "lat" to fix.lat,
            "lon" to fix.lon,
            "alt" to fix.altitude,
            "acc" to fix.accuracy,
            "vacc" to fix.verticalAccuracy,
            "spd" to fix.speed,
            "sacc" to fix.speedAccuracy,
            "brg" to fix.bearing,
            "bacc" to fix.bearingAccuracy,
            "prov" to fix.provider,
            "mock" to fix.isMock.takeIf { it },
            "int" to intervalMillis,
            "res" to result.fate.code,
            "rel" to result.released.takeIf { it > 0 },
        )

    fun pause(
        w: Long,
        anchorTs: Long?,
    ): String = FieldLogJson.line("t" to "pause", "w" to w, "anchor" to anchorTs)

    fun resume(
        w: Long,
        released: Int,
    ): String = FieldLogJson.line("t" to "resume", "w" to w, "rel" to released)

    fun purge(
        w: Long,
        afterTs: Long,
        count: Int,
    ): String = FieldLogJson.line("t" to "purge", "w" to w, "after" to afterTs, "n" to count)

    fun settings(
        w: Long,
        source: String,
        settings: RecordingSettings,
    ): String =
        FieldLogJson.line(
            "t" to "settings",
            "w" to w,
            "src" to source,
            "interval" to settings.intervalSeconds,
            "ultra" to settings.ultraPrecision,
            "autopause" to settings.autoPause,
        )

    fun battery(
        w: Long,
        percent: Int,
        charging: Boolean,
        saver: Boolean,
    ): String = FieldLogJson.line("t" to "battery", "w" to w, "pct" to percent, "charging" to charging, "saver" to saver)

    /** What a session record and the export manifest say about the build and the device. */
    data class BuildInfo(
        val versionName: String,
        val versionCode: Int,
        val sha: String,
        val buildType: String,
        val device: String,
        val sdk: Int,
        val androidRelease: String,
    )
}
