package com.personaltrack.recording

import com.personaltrack.data.db.TrackPointEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

/**
 * The auto-pause purge, run through the production [FixPipeline] the way `RecordingService` runs it
 * (a plain list standing in for Room, the purge applied on the pause edge). Since 0.21 every fix is
 * stored, so the purge is what removes a long stop's jitter — and the only thing that could delete
 * real movement. Two scenarios: an ordinary stop, whose jitter must go, and the stale-anchor case
 * that once deleted a whole movement burst, which must survive.
 */
class StationaryJitterPurgeScenarioTest {
    private val intervalMillis = 7_000L
    private val metersPerLonDegree = 78_710.0 // matches AutoPauseDetectorTest's own approximation at lat 45

    private class Run(val db: List<TrackPointEntity>, val paused: Boolean)

    private fun run(fixes: List<TrackPointProcessor.RawFix>): Run {
        val pipeline = FixPipeline()
        val db = ArrayList<TrackPointEntity>()
        var paused = false
        for (fix in fixes) {
            val outcome = pipeline.onFix(fix, intervalMillis)
            outcome.pauseAnchorTs?.let { anchorTs ->
                paused = true
                val safeAfterTs = pipeline.safePurgeAfterTs(db.toList(), anchorTs)
                db.removeAll { it.ts > safeAfterTs }
                pipeline.onPurged(db.toList())
            }
            outcome.stored.forEach { db += it.point }
        }
        return Run(db, paused)
    }

    private fun fix(
        offsetMeters: Double,
        ts: Long,
        speed: Float?,
        jitter: Random? = null,
    ) = TrackPointProcessor.RawFix(
        lat = 45.0 + (jitter?.nextGaussian() ?: 0.0) * 4.0 / 111_195.0,
        lon = 5.0 + (offsetMeters + (jitter?.nextGaussian() ?: 0.0) * 4.0) / metersPerLonDegree,
        ts = ts,
        accuracyMeters = 10f,
        speedMps = speed,
        speedAccuracyMps = speed?.let { 0.3f },
        bearingDeg = speed?.takeIf { it > 1f }?.let { 90f },
    )

    @Test
    fun `a long stop's jitter is purged and the walk before it is kept whole`() {
        val random = Random(1L)
        val walk = (0 until 40).map { fix(1.3 * 7 * it, it * intervalMillis, 1.3f, random) }
        val stopStart = 40 * intervalMillis
        val stopOffset = 1.3 * 7 * 39
        val stop = (0 until 30).map { fix(stopOffset, stopStart + it * intervalMillis, 0.1f, random) }

        val result = run(walk + stop)

        assertTrue("auto-pause never engaged", result.paused)
        assertTrue("walk points lost: ${result.db.count { it.ts < stopStart }}", result.db.count { it.ts < stopStart } == walk.size)
        val keptJitter = result.db.count { it.ts >= stopStart }
        assertTrue("$keptJitter stop points survived the purge", keptJitter <= 2)
    }

    @Test
    fun `a movement burst hidden from auto-pause by a stale Doppler median survives the purge`() {
        // A: a car, anchor of the detector at its last fix (t = 35 s).
        val a = (0..5).map { fix(163.4 * it, it * intervalMillis, 20f) }
        // A near-still minute: fills the detector's Doppler median with near-zero readings.
        val still = (6..13).map { fix(163.4 * 5, it * intervalMillis, 0.05f) }
        // B: a walk away with no Doppler at all (a chip that stopped reporting speed): the stale median
        // vetoes every resume, so the detector's anchor stays at A's last fix throughout.
        val b = (14..21).map { fix(163.4 * 5 + 9.1 * (it - 13), it * intervalMillis, null) }
        // Then B's end replayed until auto-pause engages, 120 s after that stale anchor.
        val bEnd = 163.4 * 5 + 9.1 * 8
        val tail = (22..30).map { fix(bEnd, it * intervalMillis, null) }

        val result = run(a + still + b + tail)

        assertTrue("auto-pause never engaged", result.paused)
        val bTs = b.map { it.ts }.toSet()
        assertEquals("movement B lost to the purge", b.size, result.db.count { it.ts in bTs })
        assertTrue("A lost", result.db.count { it.ts <= 35_000L } == a.size)
        assertTrue("no break: every fix was stored", result.db.all { it.segment == 0 })
    }
}
