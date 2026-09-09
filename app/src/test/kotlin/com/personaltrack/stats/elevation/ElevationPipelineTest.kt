package com.personaltrack.stats.elevation

import com.personaltrack.recording.BarometricAltimeter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.roundToInt

/** Grenoble, where the EGM96 undulation is about +50.8 m — the bias the pipeline must remove. */
private const val BASE_LAT = 45.1885
private const val BASE_LON = 5.7245
private const val LAT_STEP = 0.001
private const val SAMPLE_PERIOD_MILLIS = 5_000L

class ElevationPipelineTest {
    private val geoid = GeoidTestGrid.instance

    private fun sampleAt(
        index: Int,
        ellipsoidMeters: Double? = null,
        verticalAccuracy: Float? = null,
        pressureHpa: Float? = null,
    ) = ElevationSample(
        lat = BASE_LAT + index * LAT_STEP,
        lon = BASE_LON,
        timestampMillis = index * SAMPLE_PERIOD_MILLIS,
        gpsAltitudeEllipsoidMeters = ellipsoidMeters,
        verticalAccuracyMeters = verticalAccuracy,
        pressureHpa = pressureHpa,
    )

    /** Maps a sample's latitude back to its index so a fake DEM can return a per-point elevation. */
    private fun demOf(elevations: List<Double?>) =
        DemSampler { lat, _ ->
            val index = ((lat - BASE_LAT) / LAT_STEP).roundToInt()
            elevations.getOrNull(index)
        }

    @Test
    fun `an empty track yields empty parallel lists`() {
        val track = ElevationPipeline(geoid).correct(emptyList())

        assertTrue(track.altitudesMeters.isEmpty())
        assertTrue(track.sources.isEmpty())
    }

    @Test
    fun `the geoid turns an ellipsoid height into the altitude a map would show`() {
        val samples = List(3) { sampleAt(it, ellipsoidMeters = 265.0) }

        val track = ElevationPipeline(geoid).correct(samples)

        assertEquals(ElevationSource.GPS_MSL, track.sources.first())
        assertEquals(214.2, track.altitudesMeters.first()!!, 1.5)
    }

    @Test
    fun `a point with no altitude at all reports no source`() {
        val track = ElevationPipeline(geoid).correct(listOf(sampleAt(0)))

        assertNull(track.altitudesMeters.first())
        assertEquals(ElevationSource.NONE, track.sources.first())
    }

    @Test
    fun `DEM elevation replaces the GPS altitude when the two agree`() {
        val samples = List(3) { sampleAt(it, ellipsoidMeters = 265.0) }
        val dem = demOf(List(3) { 210.0 })

        val track = ElevationPipeline(geoid, dem).correct(samples)

        assertEquals(List(3) { ElevationSource.DEM }, track.sources)
        assertEquals(List(3) { 210.0 }, track.altitudesMeters)
    }

    @Test
    fun `a DEM disagreeing past the bridge guard is refused in favour of GPS`() {
        val samples = List(3) { sampleAt(it, ellipsoidMeters = 265.0) }
        // A viaduct deck 60 m above the valley floor the DEM describes.
        val dem = demOf(List(3) { 214.2 - 60.0 })

        val track = ElevationPipeline(geoid, dem).correct(samples)

        assertEquals(List(3) { ElevationSource.GPS_MSL }, track.sources)
        assertEquals(214.2, track.altitudesMeters.first()!!, 1.5)
    }

    @Test
    fun `a DEM value is used even where GPS altitude is missing`() {
        val samples = List(3) { sampleAt(it) }

        val track = ElevationPipeline(geoid, demOf(List(3) { 210.0 })).correct(samples)

        assertEquals(List(3) { ElevationSource.DEM }, track.sources)
    }

    @Test
    fun `DEM stretches are never smoothed`() {
        val demProfile = listOf(200.0, 230.0, 200.0)
        // Ellipsoid heights consistent with the DEM once the ~50.8 m local undulation is removed,
        // so the bridge guard stays out of the way and the DEM is what gets reported.
        val samples = List(3) { sampleAt(it, ellipsoidMeters = demProfile[it] + 50.8) }

        val track = ElevationPipeline(geoid, demOf(demProfile)).correct(samples)

        // A 3-point average would flatten the 230 m summit to 218 m; the DEM already describes the
        // terrain and must be reported as it is.
        assertEquals(demProfile, track.altitudesMeters)
    }

    @Test
    fun `GPS stretches get the gpxpy 3-point weighted average, endpoints excluded`() {
        val raw = listOf(100.0, 110.0, 100.0)
        val samples = raw.mapIndexed { index, altitude -> sampleAt(index, ellipsoidMeters = altitude) }

        // No geoid here so the arithmetic stays exact: the smoothing weights are what is under test.
        val track = ElevationPipeline().correct(samples)

        assertEquals(100.0, track.altitudesMeters[0]!!, 1e-9)
        assertEquals(0.3 * 100.0 + 0.4 * 110.0 + 0.3 * 100.0, track.altitudesMeters[1]!!, 1e-9)
        assertEquals(100.0, track.altitudesMeters[2]!!, 1e-9)
    }

    @Test
    fun `a fix that reports poor vertical accuracy carries less weight than its neighbours`() {
        val raw = listOf(100.0, 110.0, 100.0)

        fun trackWith(centerAccuracy: Float) =
            ElevationPipeline().correct(
                raw.mapIndexed { index, altitude ->
                    sampleAt(index, ellipsoidMeters = altitude, verticalAccuracy = if (index == 1) centerAccuracy else 5f)
                },
            )

        val confident = trackWith(5f).altitudesMeters[1]!!
        val doubtful = trackWith(60f).altitudesMeters[1]!!

        // Same 0.3/0.4/0.3 window, but a 60 m accuracy shrinks the centre's share, pulling the
        // outlier further back toward its neighbours.
        assertEquals(104.0, confident, 1e-9)
        assertTrue("$doubtful should sit below $confident", doubtful < confident)
        assertTrue(doubtful > 100.0)
    }

    @Test
    fun `pressure samples take over the profile and start on the absolute anchor`() {
        val samples = List(10) { sampleAt(it, ellipsoidMeters = 265.0, pressureHpa = 1000f - 0.1f * it) }
        val dem = demOf(List(10) { 210.0 })

        val track = ElevationPipeline(geoid, dem).correct(samples)

        assertEquals(List(10) { ElevationSource.BAROMETER }, track.sources)
        // The first anchor calibrates the altimeter outright, so the track starts exactly on the DEM.
        assertEquals(210.0, track.altitudesMeters.first()!!, 1e-6)
        // ... and the falling pressure is a climb, at the barometer's own resolution rather than
        // the DEM's flat 210 m.
        assertTrue(track.altitudesMeters.last()!! > 213.0)
    }

    @Test
    fun `a point without a pressure reading falls back to its anchor instead of inventing one`() {
        val pressures = listOf(1000f, 999.9f, null, 999.8f, 999.7f)
        val samples =
            pressures.mapIndexed { index, pressure ->
                sampleAt(index, ellipsoidMeters = 265.0, pressureHpa = pressure)
            }

        val track = ElevationPipeline(geoid, demOf(List(5) { 210.0 })).correct(samples)

        assertEquals(ElevationSource.DEM, track.sources[2])
        assertEquals(210.0, track.altitudesMeters[2]!!, 1e-9)
    }

    @Test
    fun `a couple of stray pressure readings are not treated as a barometric track`() {
        val samples =
            List(6) { index ->
                sampleAt(index, ellipsoidMeters = 265.0, pressureHpa = if (index < 2) 1000f else null)
            }

        val track = ElevationPipeline(geoid).correct(samples)

        assertTrue(track.sources.none { it == ElevationSource.BAROMETER })
    }

    @Test
    fun `barometric drift is pulled back toward the anchors it is recalibrated on`() {
        // Constant pressure with the DEM climbing: the barometer keeps the shape (flat) but must
        // not stay stuck 100 m away from the terrain it was anchored on.
        val samples = List(60) { sampleAt(it, ellipsoidMeters = 210.0 + it + 50.8, pressureHpa = 1000f) }
        val dem = demOf(List(60) { 210.0 + it })

        val track = ElevationPipeline(geoid, dem).correct(samples)

        val finalError = track.altitudesMeters.last()!! - 269.0
        assertTrue("barometer never converged: $finalError", finalError > -25.0)
        assertTrue("barometer followed the anchor instantly: $finalError", finalError < -5.0)
    }

    @Test
    fun `a barometric track with no anchor at all still produces a usable shape`() {
        val pressures = List(20) { 1000f - 0.1f * it }
        val samples = pressures.mapIndexed { index, pressure -> sampleAt(index, pressureHpa = pressure) }

        val track = ElevationPipeline(geoid).correct(samples)

        assertEquals(List(20) { ElevationSource.BAROMETER }, track.sources)
        val climb = track.altitudesMeters.last()!! - track.altitudesMeters.first()!!
        val expected =
            BarometricAltimeter.pressureAltitudeMeters(BarometricAltimeter.STANDARD_ATMOSPHERE_HPA, pressures.last().toDouble()) -
                BarometricAltimeter.pressureAltitudeMeters(BarometricAltimeter.STANDARD_ATMOSPHERE_HPA, pressures.first().toDouble())
        // Exponential smoothing trails a steady ramp by (1 - alpha) / alpha samples, about 2 m here.
        assertEquals(expected, climb, 3.0)
    }
}
