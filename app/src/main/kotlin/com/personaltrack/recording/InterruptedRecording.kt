package com.personaltrack.recording

/** Why a recording ended without the user stopping it, as far as the process exit history tells. */
enum class InterruptionCause {
    CRASH,
    USER_CLOSED,
    SYSTEM,
    UPDATED,
    UNKNOWN,
    ;

    /** True when the setup checklist can help prevent a repeat (the system or a swipe killed the app). */
    val suggestsSetup: Boolean get() = this == SYSTEM || this == USER_CLOSED
}

/** A recording that orphan recovery finalized: [atTs] is the time of the trip's last stored point. */
data class InterruptedRecordingNotice(
    val tripId: Long,
    val atTs: Long,
    val cause: InterruptionCause,
) {
    fun encode(): String = "$tripId|$atTs|${cause.name}"

    companion object {
        /** Null for a malformed value; an unknown cause name degrades to [InterruptionCause.UNKNOWN]. */
        fun decode(raw: String?): InterruptedRecordingNotice? {
            val parts = raw?.split('|') ?: return null
            if (parts.size != 3) return null
            val tripId = parts[0].toLongOrNull() ?: return null
            val atTs = parts[1].toLongOrNull() ?: return null
            val cause = InterruptionCause.entries.firstOrNull { it.name == parts[2] } ?: InterruptionCause.UNKNOWN
            return InterruptedRecordingNotice(tripId, atTs, cause)
        }
    }
}

/** One past process death: [reason] is the raw `ApplicationExitInfo.REASON_*` int. */
data class ExitRecord(
    val timestamp: Long,
    val reason: Int,
)

/** Pure mapping from process exit history to an [InterruptionCause]; no dependency on the field lab. */
object InterruptionCauses {
    private const val REASON_CRASH = 4
    private const val REASON_CRASH_NATIVE = 5
    private const val REASON_ANR = 6
    private const val REASON_USER_REQUESTED = 10
    private const val REASON_USER_STOPPED = 11
    private const val REASON_PACKAGE_UPDATED = 16
    private val UNINFORMATIVE = setOf(0, 1, 7)

    /** The cause of the most recent exit strictly after [lastPointTs]; [InterruptionCause.UNKNOWN] when none. */
    fun from(
        exits: List<ExitRecord>,
        lastPointTs: Long,
    ): InterruptionCause {
        val exit = exits.filter { it.timestamp > lastPointTs }.maxByOrNull { it.timestamp } ?: return InterruptionCause.UNKNOWN
        return when (exit.reason) {
            REASON_CRASH, REASON_CRASH_NATIVE, REASON_ANR -> InterruptionCause.CRASH
            REASON_USER_REQUESTED, REASON_USER_STOPPED -> InterruptionCause.USER_CLOSED
            REASON_PACKAGE_UPDATED -> InterruptionCause.UPDATED
            in UNINFORMATIVE -> InterruptionCause.UNKNOWN
            else -> InterruptionCause.SYSTEM
        }
    }
}
