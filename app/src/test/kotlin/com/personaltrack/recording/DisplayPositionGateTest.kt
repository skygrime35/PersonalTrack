package com.personaltrack.recording

import org.junit.Assert.assertEquals
import org.junit.Test

class DisplayPositionGateTest {
    private val gate = DisplayPositionGate()

    @Test
    fun `first fix anchors on itself`() {
        val position = gate.update(45.0, 5.0, accuracyMeters = null, speedMps = null)
        assertEquals(45.0, position.lat, 0.0)
        assertEquals(5.0, position.lon, 0.0)
    }

    @Test
    fun `jittery fixes under the displacement and speed thresholds stay anchored on the first position`() {
        val anchor = gate.update(45.0, 5.0, accuracyMeters = null, speedMps = null)
        // ~4m, ~2m, ~6m wobbles around the anchor, all with near-zero reported speed: classic stationary jitter.
        repeat(5) { i ->
            val wobble = gate.update(45.0 + 0.00002 * (i % 2), 5.0 + 0.00003, accuracyMeters = 10f, speedMps = 0.1f)
            assertEquals(anchor.lat, wobble.lat, 0.0)
            assertEquals(anchor.lon, wobble.lon, 0.0)
        }
    }

    @Test
    fun `a decisive movement re-anchors immediately on the very fix that shows it`() {
        gate.update(45.0, 5.0, accuracyMeters = null, speedMps = null)
        // ~30m east: well past the 12m floor, no accuracy to widen it.
        val moved = gate.update(45.0, 5.0004, accuracyMeters = 5f, speedMps = 3f)
        assertEquals(45.0, moved.lat, 0.0)
        assertEquals(5.0004, moved.lon, 0.0)
    }

    @Test
    fun `movement is detected by speed alone even when displacement is still small`() {
        gate.update(45.0, 5.0, accuracyMeters = null, speedMps = null)
        // Only ~0.8m displacement (GPS position hasn't caught up yet), but the chip already reports
        // real speed: must not wait for the position to visibly drift before reacting.
        val moved = gate.update(45.00001, 5.0, accuracyMeters = 5f, speedMps = 1.5f)
        assertEquals(45.00001, moved.lat, 0.0)
    }

    @Test
    fun `movement is detected by displacement alone even when speed is unreported`() {
        gate.update(45.0, 5.0, accuracyMeters = null, speedMps = null)
        // ~30m with no speed reading at all (null, not just low): displacement alone must be enough.
        val moved = gate.update(45.0, 5.0004, accuracyMeters = 5f, speedMps = null)
        assertEquals(5.0004, moved.lon, 0.0)
    }

    @Test
    fun `poor accuracy widens the jitter tolerance beyond the 12m floor`() {
        gate.update(45.0, 5.0, accuracyMeters = null, speedMps = null)
        // ~20m displacement: would read as movement under the 12m floor, but a 25m accuracy widens
        // the threshold to 25m, so this still reads as noise.
        val stillAnchored = gate.update(45.0, 5.00025, accuracyMeters = 25f, speedMps = 0.1f)
        assertEquals(45.0, stillAnchored.lat, 0.0)
        assertEquals(5.0, stillAnchored.lon, 0.0)
    }

    @Test
    fun `the same displacement reads as movement once accuracy is good enough`() {
        gate.update(45.0, 5.0, accuracyMeters = null, speedMps = null)
        // Same ~20m displacement as above, but a tight 5m accuracy keeps the floor at 12m: movement.
        val moved = gate.update(45.0, 5.00025, accuracyMeters = 5f, speedMps = 0.1f)
        assertEquals(5.00025, moved.lon, 0.0)
    }

    @Test
    fun `speed exactly at the stationary threshold counts as movement (strict less-than)`() {
        gate.update(45.0, 5.0, accuracyMeters = null, speedMps = null)
        // ~3.3m displacement, comfortably under the 12m floor on its own.
        val atThreshold = gate.update(45.00003, 5.0, accuracyMeters = null, speedMps = 0.5f)
        // 0.5 m/s is NOT strictly under 0.5: fails the stationary-by-speed test, so this re-anchors.
        assertEquals(45.00003, atThreshold.lat, 0.0)
    }

    @Test
    fun `speed just under the stationary threshold, with the same small displacement, stays jitter`() {
        gate.update(45.0, 5.0, accuracyMeters = null, speedMps = null)
        val underThreshold = gate.update(45.00003, 5.0, accuracyMeters = null, speedMps = 0.49f)
        assertEquals(45.0, underThreshold.lat, 0.0)
    }

    @Test
    fun `full stop-move-stop-move cycle re-anchors on each new stable spot`() {
        gate.update(45.0, 5.0, accuracyMeters = null, speedMps = null) // t0: initial anchor

        // Jitter around the first spot: stays anchored there.
        val stillFirst = gate.update(45.00001, 5.00001, accuracyMeters = 8f, speedMps = 0.2f)
        assertEquals(45.0, stillFirst.lat, 0.0)

        // Clear move to a second spot.
        val secondSpot = gate.update(45.001, 5.001, accuracyMeters = 5f, speedMps = 2.0f)
        assertEquals(45.001, secondSpot.lat, 0.0)

        // Jitter around the second spot: anchored to the NEW spot, not the first one.
        val stillSecond = gate.update(45.001 + 0.00001, 5.001, accuracyMeters = 8f, speedMps = 0.1f)
        assertEquals(45.001, stillSecond.lat, 0.0)
        assertEquals(5.001, stillSecond.lon, 0.0)

        // Move again, to a third spot.
        val thirdSpot = gate.update(45.002, 5.002, accuracyMeters = 5f, speedMps = 2.0f)
        assertEquals(45.002, thirdSpot.lat, 0.0)
        assertEquals(5.002, thirdSpot.lon, 0.0)
    }
}
