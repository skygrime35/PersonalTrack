package com.personaltrack.stats

import com.personaltrack.core.UnitSystem
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

class MeasureFormatterTest {
    private val root = MeasureFormatter(Locale.ROOT, UnitSystem.METRIC)

    // --- ROOT/METRIC: same values StatsFormatTest asserted for formatDistance/formatDuration/formatSpeed. ---

    @Test
    fun `distance below 1km rounds to meters`() {
        assertEquals("850 m", root.distance(850.0))
        assertEquals("0 m", root.distance(0.0))
        assertEquals("999 m", root.distance(999.0))
    }

    @Test
    fun `distance at or above 1km uses one decimal`() {
        assertEquals("1.0 km", root.distance(1_000.0))
        assertEquals("12.4 km", root.distance(12_400.0))
        assertEquals("12.4 km", root.distance(12_449.0))
    }

    @Test
    fun `distancePrecise matches former RecordingFormat distance`() {
        assertEquals("500 m", root.distancePrecise(500.0))
        assertEquals("1.50 km", root.distancePrecise(1_500.0))
        assertEquals("2.35 km", root.distancePrecise(2_350.0))
    }

    @Test
    fun `duration under an hour shows minutes only`() {
        assertEquals("0 min", root.duration(0L))
        assertEquals("5 min", root.duration(300_000L))
        assertEquals("59 min", root.duration(59 * 60_000L))
    }

    @Test
    fun `duration an hour or more shows hh mm`() {
        assertEquals("1h 00", root.duration(60 * 60_000L))
        assertEquals("2h 05", root.duration(2 * 60 * 60_000L + 5 * 60_000L))
    }

    @Test
    fun `speed converts meters per second to km per hour`() {
        assertEquals("0.0 km/h", root.speed(0.0))
        assertEquals("3.6 km/h", root.speed(1.0))
        assertEquals("18.0 km/h", root.speed(5.0))
    }

    @Test
    fun `compactSpeed and speedUnit split the rounded value from its unit`() {
        assertEquals("18", root.compactSpeed(5.0))
        assertEquals("km/h", root.speedUnit())
    }

    @Test
    fun `compactElevation and elevationUnit split the rounded value from its unit`() {
        assertEquals("400", root.compactElevation(400.0))
        assertEquals("m", root.elevationUnit())
    }

    @Test
    fun `elapsed matches former RecordingFormat elapsed`() {
        assertEquals("5:09", root.elapsed(309_000L))
        assertEquals("1:02:03", root.elapsed(3_723_000L))
    }

    // --- FRENCH: only the decimal separator changes; unit abbreviations stay in English. ---

    @Test
    fun `french locale uses a comma decimal separator`() {
        val french = MeasureFormatter(Locale.FRENCH, UnitSystem.METRIC)
        assertEquals("12,4 km", french.distance(12_400.0))
    }

    // --- IMPERIAL: feet below a mile, miles at or above; mph for speed. ---

    @Test
    fun `imperial distance uses feet below a mile and miles at or above`() {
        val imperial = MeasureFormatter(Locale.ROOT, UnitSystem.IMPERIAL)
        assertEquals("100 ft", imperial.distance(30.48))
        assertEquals("1.0 mi", imperial.distance(1_609.344))
    }

    @Test
    fun `imperial elevation converts meters to feet`() {
        val imperial = MeasureFormatter(Locale.ROOT, UnitSystem.IMPERIAL)
        assertEquals("100 ft", imperial.elevation(30.48))
        assertEquals("ft", imperial.elevationUnit())
    }

    @Test
    fun `imperial speed converts meters per second to mph`() {
        val imperial = MeasureFormatter(Locale.ROOT, UnitSystem.IMPERIAL)
        assertEquals("1.0 mph", imperial.speed(0.44704))
        assertEquals("mph", imperial.speedUnit())
    }
}
