package com.personaltrack.eval

import com.personaltrack.data.db.TrackPointEntity
import java.time.Instant

/**
 * The recording settings in force along an field trip, for the recorder replay ([OwnerTripReplay]): from each entry's
 * [Entry.fromTs] on, the user interval, auto-pause and ultra-precision. A GPX carries none of them, so they come from a
 * file the owner's account fixes ([parse]) or are inferred from the stored cadence and stops ([OwnerTripScheduleInference]).
 */
internal class OwnerTripSchedule(val entries: List<Entry>, val source: String) {
    init {
        require(entries.isNotEmpty()) { "empty schedule" }
        require(entries.zipWithNext().all { (a, b) -> a.fromTs < b.fromTs }) { "schedule entries must be in ascending time" }
    }

    data class Entry(
        val fromTs: Long,
        val intervalSeconds: Int,
        val autoPause: Boolean,
        val ultra: Boolean,
    ) {
        /** What the recorder hands its pipeline: ultra-precision overrides the user interval with 1 s
         *  (`RecordingService.effectiveIntervalMillis`). */
        val effectiveIntervalMillis: Long get() = if (ultra) ULTRA_INTERVAL_MILLIS else intervalSeconds * 1_000L

        override fun toString(): String =
            "${Instant.ofEpochMilli(fromTs)} interval=${intervalSeconds}s autopause=${onOff(autoPause)} ultra=${onOff(ultra)}"
    }

    /** The entry in force at [ts]: the last one starting at or before it, the first one before any. */
    fun at(ts: Long): Entry = entries.lastOrNull { it.fromTs <= ts } ?: entries.first()

    companion object {
        const val ULTRA_INTERVAL_MILLIS = 1_000L

        /**
         * One entry per line, `#` comments and blank lines ignored:
         * `<from> interval=<seconds> autopause=<on|off> ultra=<on|off>`, `<from>` an ISO-8601 UTC instant
         * (`2026-10-21T12:00:00Z`) or epoch milliseconds. The first entry applies from the trip's start whatever its time.
         */
        fun parse(text: String): OwnerTripSchedule {
            val entries =
                text.lines().map { it.substringBefore('#').trim() }.filter { it.isNotEmpty() }.map { line ->
                    val words = line.split(Regex("\\s+"))
                    val keys = words.drop(1).associate { word -> word.substringBefore('=') to word.substringAfter('=', "") }
                    val unknown = keys.keys - setOf("interval", "autopause", "ultra")
                    require(unknown.isEmpty()) { "unknown schedule keys $unknown in '$line'" }
                    Entry(
                        fromTs = parseTime(words.first()),
                        intervalSeconds =
                            requireNotNull(
                                keys["interval"]?.removeSuffix("s")?.toIntOrNull(),
                            ) { "interval missing in '$line'" },
                        autoPause = parseSwitch(keys["autopause"], line),
                        ultra = parseSwitch(keys["ultra"] ?: "off", line),
                    )
                }
            return OwnerTripSchedule(entries, "file")
        }

        private fun parseTime(word: String): Long = word.toLongOrNull() ?: Instant.parse(word).toEpochMilli()

        private fun parseSwitch(
            value: String?,
            line: String,
        ): Boolean =
            when (value) {
                "on", "true" -> true
                "off", "false" -> false
                else -> throw IllegalArgumentException("expected on/off, got '$value' in '$line'")
            }

        fun onOff(value: Boolean) = if (value) "on" else "off"

        /** [points] replayed with no schedule at all: inferred ([OwnerTripScheduleInference]). */
        fun infer(points: List<TrackPointEntity>): OwnerTripScheduleInference.Result = OwnerTripScheduleInference.infer(points)
    }
}
