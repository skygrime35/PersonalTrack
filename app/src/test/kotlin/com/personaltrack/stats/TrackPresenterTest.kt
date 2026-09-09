package com.personaltrack.stats

import com.personaltrack.data.db.TrackPointEntity
import com.personaltrack.stats.elevation.DemSampler
import com.personaltrack.stats.elevation.ElevationSource
import com.personaltrack.stats.elevation.Geoid
import com.personaltrack.stats.elevation.GeoidTestGrid
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos

/**
 * Contract tests for the one transformation every displayed, summarized or exported track goes
 * through. The geoid is the real shipped grid ([GeoidTestGrid]) rather than a stub: the whole point
 * of the toggle-off branch is that it applies the *actual* ellipsoid-to-MSL bias, and a fake
 * undulation would let a wrong sign or a swapped lat/lon pass unnoticed. The DEM is a lambda, since
 * [DemSampler] is a `fun interface` — its real implementation needs downloaded tiles.
 */
class TrackPresenterTest {
    private val baseLat = 45.0
    private val baseLon = 5.0
    private val metersPerLatDegree = 6_371_000.0 * PI / 180.0
    private val metersPerLonDegree = metersPerLatDegree * cos(baseLat * PI / 180.0)

    private val geoid: Geoid get() = GeoidTestGrid.instance

    /** Undulation at the fixture's base coordinate — about +49 m over south-east France. */
    private val undulation: Double get() = geoid.undulationMeters(baseLat, baseLon)

    private fun fix(
        index: Int,
        northMeters: Double = index * 10.0,
        eastMeters: Double = 0.0,
        altitude: Double? = 1_000.0,
        tripId: Long = 1L,
        pressureHpa: Float? = null,
    ) = TrackPointEntity(
        id = index + 1L,
        tripId = tripId,
        ts = index * 1_000L,
        lat = baseLat + northMeters / metersPerLatDegree,
        lon = baseLon + eastMeters / metersPerLonDegree,
        altitude = altitude,
        accuracyMeters = 5f,
        segment = 0,
        pressureHpa = pressureHpa,
    )

    private fun straightTrack(
        count: Int = 20,
        tripId: Long = 1L,
    ) = (0 until count).map { fix(it, tripId = tripId) }

    /** Same straight track with a fixed-seed jitter on both axes, so smoothing has something to remove. */
    private fun jitteredTrack(count: Int = 20): List<TrackPointEntity> {
        val random = Random(42)
        return (0 until count).map { index ->
            fix(
                index,
                northMeters = index * 10.0 + random.nextGaussian() * 6.0,
                eastMeters = random.nextGaussian() * 6.0,
            )
        }
    }

    private fun demAt(meters: Double?) = DemSampler { _, _ -> meters }

    @Test
    fun `an empty track comes back as the very same list in both modes`() {
        val presenter = TrackPresenter(geoid, demAt(500.0))
        assertSame(emptyList<TrackPointEntity>(), presenter.present(emptyList(), smoothed = true).points)
        assertSame(emptyList<TrackPointEntity>(), presenter.present(emptyList(), smoothed = false).points)
    }

    @Test
    fun `with smoothing off the geometry is untouched and the altitude becomes MSL`() {
        val points = jitteredTrack()
        val track = TrackPresenter(geoid, demAt(500.0)).present(points, smoothed = false)
        val presented = track.points

        assertEquals(points.size, presented.size)
        // A geoid-corrected GNSS altitude is still a GNSS altitude: AscentDescent must keep its 8 m
        // noise floor for it, whatever the toggle did.
        assertEquals(List(points.size) { ElevationSource.GPS_MSL }, track.sources)
        points.forEachIndexed { index, raw ->
            assertEquals(raw.lat, presented[index].lat, 0.0)
            assertEquals(raw.lon, presented[index].lon, 0.0)
            // 1000 m above the ellipsoid is about 951 m above the sea over France: same number the
            // geoid gives for that point's own coordinates, and definitely lower than the input.
            assertEquals(geoid.mslFromEllipsoid(raw.altitude!!, raw.lat, raw.lon), presented[index].altitude!!, 0.0)
            assertTrue("MSL must sit below the ellipsoid height over Europe", presented[index].altitude!! < raw.altitude!!)
        }
        assertTrue("the undulation over France is a large positive number", undulation > 40.0)
    }

    @Test
    fun `with smoothing off the DEM is ignored even where it covers the track`() {
        val presented = TrackPresenter(geoid, demAt(500.0)).present(straightTrack(), smoothed = false).points

        // 500 m is what the DEM would have said; the geoid-corrected GPS value is what must show.
        presented.forEach { assertEquals(1_000.0 - undulation, it.altitude!!, GEOID_TOLERANCE_METERS) }
    }

    @Test
    fun `with no geoid and smoothing off the points come back untouched`() {
        val points = straightTrack()
        val presented = TrackPresenter().present(points, smoothed = false).points

        assertSame(points, presented)
    }

    @Test
    fun `smoothing moves the track closer to the true line without touching identity fields`() {
        val points = jitteredTrack(count = 60)
        val presented = TrackPresenter(geoid, demAt(null)).present(points, smoothed = true).points

        assertEquals(points.size, presented.size)
        points.forEachIndexed { index, raw ->
            assertEquals(raw.id, presented[index].id)
            assertEquals(raw.tripId, presented[index].tripId)
            assertEquals(raw.ts, presented[index].ts)
            assertEquals(raw.segment, presented[index].segment)
            assertEquals(raw.accuracyMeters, presented[index].accuracyMeters)
        }
        assertTrue("smoothing must actually move the geometry", meanSquareEastError(presented) < meanSquareEastError(points))
    }

    /** Mean square distance from the true north-south line, which the fixture puts at east = 0. */
    private fun meanSquareEastError(points: List<TrackPointEntity>): Double =
        points.sumOf {
            val east = (it.lon - baseLon) * metersPerLonDegree
            east * east
        } / points.size

    @Test
    fun `smoothing takes the altitude from the DEM where it agrees with the GPS fix`() {
        // 940 m MSL sits well inside ElevationPipeline's bridge/canopy guard around the ~951 m the
        // geoid-corrected fix reports, so the DEM is the credible source and must win.
        val track = TrackPresenter(geoid, demAt(940.0)).present(straightTrack(), smoothed = true)

        track.points.forEach { assertEquals(940.0, it.altitude!!, 1e-9) }
        // The source is what buys the 2 m ascent threshold instead of the 8 m GNSS one.
        assertEquals(List(track.points.size) { ElevationSource.DEM }, track.sources)
    }

    @Test
    fun `smoothing keeps the geoid-corrected fix where the DEM covers nothing`() {
        val track = TrackPresenter(geoid, demAt(null)).present(straightTrack(), smoothed = true)

        // Interior points also go through the pipeline's 3-point GPS average; on a flat fixture that
        // average is the same value, so the whole track must read the geoid-corrected altitude.
        track.points.forEach { assertEquals(1_000.0 - undulation, it.altitude!!, GEOID_TOLERANCE_METERS) }
        assertEquals(List(track.points.size) { ElevationSource.GPS_MSL }, track.sources)
    }

    @Test
    fun `a point with no stored altitude gains one from the DEM, and none without it`() {
        val points = straightTrack().map { it.copy(altitude = null) }

        val withDem = TrackPresenter(geoid, demAt(940.0)).present(points, smoothed = true)
        withDem.points.forEach { assertEquals(940.0, it.altitude!!, 1e-9) }

        val withoutDem = TrackPresenter(geoid, demAt(null)).present(points, smoothed = true)
        withoutDem.points.forEach { assertNull(it.altitude) }
        assertEquals(List(points.size) { ElevationSource.NONE }, withoutDem.sources)
    }

    @Test
    fun `stored pressure reaches the barometric branch of the pipeline`() {
        // A 1 hPa fall over the track is roughly 8 m of climb the DEM-flat anchor cannot know about:
        // it can only show up if the presenter forwards pressureHpa into the pipeline.
        val withPressure =
            straightTrack().mapIndexed { index, point -> point.copy(pressureHpa = (1_013.0 - index * 0.05).toFloat()) }
        val presenter = TrackPresenter(geoid, demAt(940.0))

        val barometric = presenter.present(withPressure, smoothed = true)
        val flat = presenter.present(straightTrack(), smoothed = true).points

        assertEquals(940.0, flat.last().altitude!!, 1e-9)
        assertTrue(
            "pressure must change the result",
            abs(barometric.points.last().altitude!! - flat.last().altitude!!) > 1.0,
        )
        assertTrue(
            "falling pressure must read as a climb",
            barometric.points.last().altitude!! > barometric.points.first().altitude!!,
        )
        assertEquals(List(withPressure.size) { ElevationSource.BAROMETER }, barometric.sources)
    }

    @Test
    fun `presentByTrip smooths each trip on its own and preserves input order`() {
        val presenter = TrackPresenter(geoid, demAt(null))
        val tripOne = straightTrack(count = 10, tripId = 1L)
        // A second trip 1 km east, interleaved in ts order the way TripDao.getAllPoints returns them.
        val tripTwo = (0 until 10).map { fix(it, eastMeters = 1_000.0, tripId = 2L) }
        val mixed = tripOne.zip(tripTwo).flatMap { (a, b) -> listOf(a, b) }

        val track = presenter.presentByTrip(mixed, smoothed = true)
        val presented = track.points

        val expected =
            presenter.present(tripOne, smoothed = true).points
                .zip(presenter.present(tripTwo, smoothed = true).points)
                .flatMap { (a, b) -> listOf(a, b) }
        assertEquals(expected.map { it.id to it.tripId }, presented.map { it.id to it.tripId })
        assertEquals(mixed.size, track.sources.size)
        expected.forEachIndexed { index, point ->
            assertEquals(point.lat, presented[index].lat, 0.0)
            assertEquals(point.lon, presented[index].lon, 0.0)
        }
        // The two trips are 1 km apart: smoothing them as one list would drag every point sideways.
        presented.filter { it.tripId == 1L }.forEach {
            assertTrue("trip 1 must not be pulled toward trip 2", abs((it.lon - baseLon) * metersPerLonDegree) < 1.0)
        }
    }

    @Test
    fun `presentByTrip on a single-trip list is exactly present`() {
        val presenter = TrackPresenter(geoid, demAt(940.0))
        val points = jitteredTrack()

        assertEquals(presenter.present(points, smoothed = true), presenter.presentByTrip(points, smoothed = true))
        assertEquals(presenter.present(points, smoothed = false), presenter.presentByTrip(points, smoothed = false))
    }

    @Test
    fun `PresentedTrack refuses a source list that is not parallel to its points`() {
        val points = straightTrack(count = 3)
        assertThrows(IllegalArgumentException::class.java) {
            PresentedTrack(points, listOf(ElevationSource.GPS_MSL))
        }
    }

    companion object {
        /**
         * The undulation is read at the fixture's base coordinate while the track walks a couple of
         * hundred metres north: the bilinear grid moves by well under a millimetre over that span,
         * so a centimetre of slack keeps the assertions about the value, not about the interpolation.
         */
        private const val GEOID_TOLERANCE_METERS = 0.01
    }
}
