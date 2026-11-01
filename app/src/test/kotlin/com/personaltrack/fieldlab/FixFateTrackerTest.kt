package com.personaltrack.fieldlab

import com.personaltrack.fieldlab.FixFateTracker.Fate
import com.personaltrack.recording.FixPipeline
import com.personaltrack.recording.TrackPointProcessor.RawFix
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The fates read off the real [FixPipeline] outcomes. */
class FixFateTrackerTest {
    private val pipeline = FixPipeline()
    private val tracker = FixFateTracker()

    private fun feed(
        ts: Long,
        lat: Double,
        acc: Float = 5f,
        speed: Float? = 0f,
    ): FixFateTracker.Result {
        val outcome = pipeline.onFix(RawFix(lat, 2.0, ts, acc, speedMps = speed, speedAccuracyMps = 0.3f), 1_000L)
        return tracker.classify(ts, acc, outcome)
    }

    @Test
    fun `stored, ceiling, duplicate and teleport`() {
        assertEquals(Fate.STORED, feed(1_000, 48.0).fate)
        assertEquals(Fate.CEILING, feed(2_000, 48.0, acc = 150f).fate)
        assertEquals(Fate.DUPLICATE, feed(1_000, 48.0).fate)
        assertEquals(Fate.TELEPORT, feed(3_000, 48.2).fate)
        assertEquals(Fate.STORED, feed(4_000, 48.00001).fate)
    }

    @Test
    fun `a stop pauses once, holds, then a departure resumes with released fixes`() {
        val results = ArrayList<FixFateTracker.Result>()
        var ts = 0L
        repeat(300) {
            ts += 1_000
            results += feed(ts, 48.0)
        }
        var lat = 48.0
        repeat(90) {
            ts += 1_000
            lat += 2.0 / 111_000
            results += feed(ts, lat, speed = 2f)
        }
        assertEquals(1, results.count { it.paused })
        assertTrue(results.single { it.paused }.pauseAnchorTs != null)
        assertTrue(results.count { it.fate == Fate.HELD } > 30)
        val resume = results.single { it.resumed }
        assertTrue("the departure releases held fixes", resume.released > 0)
        assertEquals(Fate.STORED, resume.fate)
    }
}
