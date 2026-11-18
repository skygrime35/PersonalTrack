package com.personaltrack.fieldlab

/**
 * One past process death as `ActivityManager.getHistoricalProcessExitReasons` reports it (API 30+), reduced to what the
 * field log keeps. [reason] is the raw `ApplicationExitInfo.REASON_*` int; [subReason] is not public API and is left out.
 */
data class ExitInfo(
    val timestamp: Long,
    val reason: Int,
    val status: Int,
    val importance: Int,
    val pssKb: Long,
    val rssKb: Long,
    val description: String?,
    val processName: String?,
)

/** Pure parts of the process-exit capture ([ExitReasonCapture]): reason names, new-entry filtering, record building. */
object ExitReasons {
    private val NAMES =
        mapOf(
            0 to "unknown",
            1 to "exit_self",
            2 to "signaled",
            3 to "low_memory",
            4 to "crash",
            5 to "crash_native",
            6 to "anr",
            7 to "initialization_failure",
            8 to "permission_change",
            9 to "excessive_resource_usage",
            10 to "user_requested",
            11 to "user_stopped",
            12 to "dependency_died",
            13 to "other",
            14 to "freezer",
            15 to "package_state_change",
            16 to "package_updated",
        )

    /** The `REASON_*` name of [code] in lower case, `unmapped` for a code this build does not know. */
    fun reasonName(code: Int): String = NAMES[code] ?: "unmapped"

    /** The entries strictly newer than [lastSeen] (all of them when null), oldest first. */
    fun newer(
        entries: List<ExitInfo>,
        lastSeen: Long?,
    ): List<ExitInfo> = entries.filter { lastSeen == null || it.timestamp > lastSeen }.sortedBy { it.timestamp }

    fun record(
        w: Long,
        info: ExitInfo,
    ): String =
        FieldLogJson.line(
            "t" to "exit",
            "w" to w,
            "ts" to info.timestamp,
            "reason" to reasonName(info.reason),
            "code" to info.reason,
            "status" to info.status,
            "importance" to info.importance,
            "pss" to info.pssKb,
            "rss" to info.rssKb,
            "desc" to info.description,
            "proc" to info.processName,
        )
}
