package com.personaltrack.eval

import com.personaltrack.data.db.TrackPointEntity
import kotlin.math.abs

/**
 * The settings variants of one owner trip for the regression matrix ([OwnerTripMatrix]): the trip's own recorded
 * schedule (`ref`), then every forced setting its delivered fixes can stand for, each with auto-pause on (`-ap`) and off
 * (`-noap`): a user interval of [FORCED_INTERVALS_SECONDS] (`3s`, `7s`, `12s`), the fixes [resample]d to it, and
 * ultra-precision (`ultra`, the fixes as delivered).
 *
 * Never upsampled: a forced interval needs every schedule entry in force over the trip to be at that interval or
 * faster, and ultra needs ultra in force throughout ([skipped] says why a variant is missing). A GPX holds the stored
 * fixes only, so a variant can add pauses but never recover the fixes a recorded pause held ([sourcePauses]).
 */
internal object OwnerTripVariants {
    val FORCED_INTERVALS_SECONDS = listOf(3, 7, 12)

    /** A gap between two stored GPX segments from this long is a recorded pause, as [OwnerTripScheduleInference] reads it. */
    const val PAUSE_GAP_MILLIS = 120_000L

    class Variant(
        val name: String,
        val points: List<TrackPointEntity>,
        val schedule: OwnerTripSchedule,
        val description: String,
    )

    /** A recorded pause of the source: no fix between [fromTs] and [toTs], every variant replays a hole there. */
    data class Pause(val fromTs: Long, val toTs: Long)

    /**
     * What a fused provider asked for one fix every [intervalMillis] would have delivered out of [points]
     * (ts-ascending): for each tick `first.ts + k x interval`, the delivered fix nearest to it (the earlier one on a tie)
     * when it lies within half an interval, each fix kept once. No fix is ever invented: a tick with no fix near it (a
     * pause, a provider gap) delivers none.
     */
    fun resample(
        points: List<TrackPointEntity>,
        intervalMillis: Long,
    ): List<TrackPointEntity> {
        require(intervalMillis > 0) { "interval must be positive" }
        if (points.isEmpty()) return emptyList()
        val out = ArrayList<TrackPointEntity>()
        val t0 = points.first().ts
        val half = intervalMillis / 2
        var i = 0
        var lastKept = -1
        var tick = t0
        while (tick <= points.last().ts + half) {
            while (i + 1 < points.size && points[i + 1].ts <= tick) i++
            val after = (i + 1).takeIf { it < points.size && points[i].ts < tick }
            val nearest = if (after != null && points[after].ts - tick < tick - points[i].ts) after else i
            if (nearest != lastKept && abs(points[nearest].ts - tick) <= half) {
                out += points[nearest]
                lastKept = nearest
            }
            tick = nextTick(t0, tick, intervalMillis, points, i, half)
        }
        return out
    }

    /** The next tick worth looking at: the following one, or straight to the first one near the next fix past a gap. */
    private fun nextTick(
        t0: Long,
        tick: Long,
        intervalMillis: Long,
        points: List<TrackPointEntity>,
        i: Int,
        half: Long,
    ): Long {
        val next = tick + intervalMillis
        val upcoming = points.getOrNull(i + 1)?.ts ?: return next
        if (upcoming - half <= next) return next
        val k = (upcoming - half - t0 + intervalMillis - 1) / intervalMillis
        return maxOf(next, t0 + k * intervalMillis)
    }

    /** The reference schedule's entries in force somewhere between the first and the last of [points]. */
    fun entriesInForce(
        points: List<TrackPointEntity>,
        reference: OwnerTripSchedule,
    ): List<OwnerTripSchedule.Entry> {
        val first = points.first().ts
        val last = points.last().ts
        val entries = reference.entries
        return entries.filterIndexed { k, e ->
            val from = if (k == 0) Long.MIN_VALUE else e.fromTs
            val to = entries.getOrNull(k + 1)?.fromTs ?: Long.MAX_VALUE
            from <= last && to > first
        }
    }

    fun of(
        points: List<TrackPointEntity>,
        reference: OwnerTripSchedule,
    ): List<Variant> {
        val inForce = entriesInForce(points, reference)
        val slowest = inForce.maxOf { it.effectiveIntervalMillis }
        val t0 = points.first().ts
        val variants = arrayListOf(Variant("ref", points, reference, "recorded schedule (${reference.source}), fixes as delivered"))
        for (seconds in FORCED_INTERVALS_SECONDS.filter { it * 1_000L >= slowest }) {
            val resampled = resample(points, seconds * 1_000L)
            for (autoPause in listOf(true, false)) {
                variants +=
                    Variant(
                        "${seconds}s-${tag(autoPause)}",
                        resampled,
                        forced(t0, seconds, autoPause, ultra = false),
                        "forced interval ${seconds}s, auto-pause ${OwnerTripSchedule.onOff(autoPause)}, fixes nearest each tick",
                    )
            }
        }
        if (inForce.all { it.ultra }) {
            for (autoPause in listOf(true, false)) {
                variants +=
                    Variant(
                        "ultra-${tag(autoPause)}",
                        points,
                        forced(t0, FORCED_INTERVALS_SECONDS.first(), autoPause, ultra = true),
                        "forced ultra-precision, auto-pause ${OwnerTripSchedule.onOff(autoPause)}, fixes as delivered",
                    )
            }
        }
        return variants
    }

    /** Why the variants [of] leaves out are missing (an empty list when none is). */
    fun skipped(
        points: List<TrackPointEntity>,
        reference: OwnerTripSchedule,
    ): List<String> {
        val inForce = entriesInForce(points, reference)
        val slowest = inForce.maxOf { it.effectiveIntervalMillis }
        val reasons =
            FORCED_INTERVALS_SECONDS.filter { it * 1_000L < slowest }.map {
                "${it}s: the source was recorded at ${slowest / 1_000} s somewhere (never upsampled)"
            }
        return if (inForce.all { it.ultra }) reasons else reasons + "ultra: the source is not ultra-precision throughout (never upsampled)"
    }

    /** The recorded pauses of [points]: gaps of [PAUSE_GAP_MILLIS] or more between two stored segments. */
    fun sourcePauses(points: List<TrackPointEntity>): List<Pause> =
        points.zipWithNext()
            .filter { (a, b) -> a.segment != b.segment && b.ts - a.ts >= PAUSE_GAP_MILLIS }
            .map { (a, b) -> Pause(a.ts, b.ts) }

    private fun tag(autoPause: Boolean) = if (autoPause) "ap" else "noap"

    private fun forced(
        fromTs: Long,
        intervalSeconds: Int,
        autoPause: Boolean,
        ultra: Boolean,
    ) = OwnerTripSchedule(listOf(OwnerTripSchedule.Entry(fromTs, intervalSeconds, autoPause, ultra)), "forced")
}
