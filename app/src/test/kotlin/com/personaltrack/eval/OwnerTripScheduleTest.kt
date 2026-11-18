package com.personaltrack.eval

import com.personaltrack.data.db.TrackPointEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import kotlin.math.abs

class OwnerTripScheduleTest {
    @Test
    fun `parses a schedule file and applies the entry in force`() {
        val s =
            OwnerTripSchedule.parse(
                """
                # owner's settings
                2026-10-21T08:40:00Z interval=3 autopause=on
                1792584790000 interval=7s autopause=off ultra=off   # 12:13:10
                2026-10-21T15:04:10Z interval=7 autopause=off ultra=on
                """.trimIndent(),
            )
        assertEquals(3, s.entries.size)
        assertEquals("file", s.source)
        val t0 = Instant.parse("2026-10-21T08:40:00Z").toEpochMilli()
        assertEquals(3_000L, s.at(t0 - 60_000L).effectiveIntervalMillis)
        assertTrue(s.at(t0 + 1).autoPause)
        assertEquals(7_000L, s.at(1_792_584_790_000L).effectiveIntervalMillis)
        assertFalse(s.at(1_792_584_790_000L).autoPause)
        val ultra = s.at(Instant.parse("2026-10-21T16:00:00Z").toEpochMilli())
        assertTrue(ultra.ultra)
        assertEquals(1_000L, ultra.effectiveIntervalMillis)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `rejects an unknown key`() {
        OwnerTripSchedule.parse("2026-10-21T08:40:00Z interval=3 autopause=on cadence=2")
    }

    private fun point(
        seconds: Long,
        north: Double,
        speed: Float,
        segment: Int,
    ) = TrackPointEntity(
        tripId = 1L,
        ts = T0 + seconds * 1_000L,
        lat = 48.0 + north / 111_195.0,
        lon = -1.6,
        accuracyMeters = 4f,
        speedMps = speed,
        segment = segment,
    )

    /** 3 s with a stored 4-minute stop (auto-pause off), ultra from 1200 s, then a 10-minute pause at one place. */
    private fun syntheticTrip(): List<TrackPointEntity> {
        val points = ArrayList<TrackPointEntity>()
        var north = 0.0
        for (t in 0L until 1_200L step 3) {
            val still = t in 300L until 540L
            if (!still) north += 4.2
            points += point(t, north, if (still) 0f else 1.4f, 0)
        }
        for (t in 1_200L..1_800L) {
            north += 1.4
            points += point(t, north, 1.4f, 0)
        }
        for (t in 2_400L..3_000L) {
            points += point(t, north, 1.4f, 1)
            north += 1.4
        }
        return points
    }

    @Test
    fun `infers the cadence and auto-pause changes from the stored points`() {
        val result = OwnerTripScheduleInference.infer(syntheticTrip())
        val e = result.schedule.entries
        assertEquals("inferred", result.schedule.source)
        assertEquals(result.evidence.joinToString("\n"), 3, e.size)
        assertEquals(OwnerTripSchedule.Entry(T0, 3, autoPause = false, ultra = false), e[0])
        assertTrue(e[1].ultra)
        assertFalse(e[1].autoPause)
        assertTrue("ultra from ${e[1].fromTs - T0} ms", abs(e[1].fromTs - (T0 + 1_200_000L)) <= 3_000L)
        assertEquals(3, e[1].intervalSeconds)
        assertTrue(e[2].ultra)
        assertTrue(e[2].autoPause)
        assertEquals(T0 + 1_800_000L, e[2].fromTs)
    }

    @Test
    fun `assumes auto-pause on without any evidence`() {
        val moving = (0L until 600L step 7).map { point(it, it * 1.4, 1.4f, 0) }
        val e = OwnerTripScheduleInference.infer(moving).schedule.entries
        assertEquals(listOf(OwnerTripSchedule.Entry(T0, 7, autoPause = true, ultra = false)), e)
    }

    private companion object {
        val T0 = Instant.parse("2026-10-21T08:00:00Z").toEpochMilli()
    }
}
