package com.personaltrack.recording

import com.personaltrack.data.db.TrackPointEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The rejection tally [TrackPointProcessor] publishes. Its whole value is being *attributable*: a
 * hole in a trace has to name the gate that made it, otherwise the next investigation starts from
 * the same place this one did — a simulation and a guess.
 */
class RecordingDiagnosticsTest {
    private val intervalMillis = 7_000L
    private val processor = TrackPointProcessor()

    @Test
    fun `every gate books its own reason`() {
        processor.process(fix(45.0, 5.0, 0L, accuracy = 5f))
        processor.process(fix(45.0, 5.0, 7_000L, accuracy = 60f)) // absolute ceiling
        processor.process(fix(45.0, 5.0, 14_000L, satellitesUsed = 3)) // satellite count
        processor.process(fix(45.0, 5.0, 21_000L, meanCn0DbHz = 9f)) // carrier-to-noise
        processor.process(fix(45.0, 5.00001, 28_000L)) // below the store floor
        processor.process(fix(45.0, 5.0002, 35_000L, accuracy = 40f)) // dynamic accuracy cap
        processor.process(fix(45.0, 5.2, 42_000L)) // implausible jump (~15 km in 42 s)

        val diagnostics = processor.diagnostics
        assertEquals(7, diagnostics.fixesSeen)
        assertEquals(1, diagnostics.storedCount)
        assertEquals(1, diagnostics.ceiling)
        assertEquals(1, diagnostics.gnssSatellites)
        assertEquals(1, diagnostics.gnssCn0)
        assertEquals(1, diagnostics.minDisplacement)
        assertEquals(1, diagnostics.accuracyCap)
        assertEquals(1, diagnostics.jumpOrInnovation)
    }

    @Test
    fun `the warm-up gate is counted on the very first fix of a trip`() {
        assertNull(processor.process(fix(45.0, 5.0, 0L, accuracy = 40f)))
        assertEquals(1, processor.diagnostics.warmup)
        assertEquals(0, processor.diagnostics.storedCount)
    }

    @Test
    fun `the bearing gate is counted apart from the jump gate`() {
        processor.process(fix(45.0, 5.0, 0L))
        assertNull(processor.process(fix(45.0, 5.0004, 1_000L, speedMps = 10f, bearingDeg = 270f)))
        assertEquals(1, processor.diagnostics.bearing)
        assertEquals(0, processor.diagnostics.jumpOrInnovation)
    }

    @Test
    fun `the longest hole is reported while it is still open, not only once it closes`() {
        processor.process(fix(45.0, 5.0, 0L))
        processor.process(fix(45.0, 5.0, 6_000L, satellitesUsed = 3))
        // Nothing has been stored since t=0, and the pipeline says so on the refused fix itself —
        // waiting for the next accepted point would hide an ongoing hole for as long as it lasts.
        assertEquals(6_000L, processor.diagnostics.longestRejectionRunMillis)
        assertNotNull(processor.process(fix(45.0, 5.0001, 9_000L)))
        assertEquals(9_000L, processor.diagnostics.longestRejectionRunMillis)
    }

    @Test
    fun `segment breaks are counted`() {
        processor.process(fix(45.0, 5.0, 0L))
        assertEquals(0, processor.diagnostics.segmentBreaks)
        processor.process(fix(45.0, 5.0001, 25_000L))
        assertEquals(1, processor.diagnostics.segmentBreaks)
    }

    @Test
    fun `seeding a trip resets the tally`() {
        processor.process(fix(45.0, 5.0, 0L))
        processor.process(fix(45.0, 5.0, 7_000L, satellitesUsed = 3))
        processor.seed(listOf(TrackPointEntity(tripId = 1L, ts = 0L, lat = 45.0, lon = 5.0, segment = 0)))
        assertEquals(RecordingDiagnostics(), processor.diagnostics)
    }

    @Test
    fun `the service's own skips fold into the same ratio`() {
        val pipeline =
            RecordingDiagnostics(fixesSeen = 100, storedCount = 60, ceiling = 4, gnssSatellites = 2)
        val published = pipeline.withServiceSkips(ceilingPreFilter = 5, paused = 20, escapeHatch = 3)
        // The denominator has to be every fix the source delivered, not only the ones that reached the
        // pipeline, or the ratio flatters itself exactly where the fixes were worst.
        assertEquals(128, published.fixesSeen)
        assertEquals(60, published.storedCount)
        assertEquals(9, published.ceiling)
        assertEquals(20, published.pausedSkips)
        assertEquals(3, published.escapeHatchSkips)
        assertEquals(2, published.gnssSatellites)
    }

    private fun fix(
        lat: Double,
        lon: Double,
        ts: Long,
        accuracy: Float? = null,
        speedMps: Float? = null,
        bearingDeg: Float? = null,
        satellitesUsed: Int? = null,
        meanCn0DbHz: Float? = null,
    ) = TrackPointProcessor.RawFix(
        lat = lat,
        lon = lon,
        ts = ts,
        accuracyMeters = accuracy,
        speedMps = speedMps,
        bearingDeg = bearingDeg,
        satellitesUsed = satellitesUsed,
        meanCn0DbHz = meanCn0DbHz,
    )

    private fun TrackPointProcessor.process(fix: TrackPointProcessor.RawFix) = process(fix, intervalMillis)
}
