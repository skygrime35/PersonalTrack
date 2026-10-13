package com.personaltrack.stats

import com.personaltrack.data.db.TrackPointEntity
import com.personaltrack.stats.elevation.Geoid
import com.personaltrack.stats.elevation.GeoidTestGrid
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.PI
import kotlin.math.cos

/**
 * Contract tests for the one transformation every displayed, summarized or exported track goes
 * through. The geoid is the real shipped grid ([GeoidTestGrid]) rather than a stub: the point of the
 * correction is that it applies the *actual* ellipsoid-to-MSL bias, and a fake undulation would let a
 * wrong sign or a swapped lat/lon pass unnoticed.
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
    ) = TrackPointEntity(
        id = index + 1L,
        tripId = tripId,
        ts = index * 1_000L,
        lat = baseLat + northMeters / metersPerLatDegree,
        lon = baseLon + eastMeters / metersPerLonDegree,
        altitude = altitude,
        accuracyMeters = 5f,
        segment = 0,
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

    @Test
    fun `an empty track comes back empty in every mode`() {
        val presenter = TrackPresenter(geoid)
        assertTrue(presenter.present(emptyList(), smoothed = true).isEmpty())
        assertTrue(presenter.present(emptyList(), smoothed = false).isEmpty())
        assertTrue(presenter.mslCorrected(emptyList()).isEmpty())
    }

    @Test
    fun `mslCorrected keeps the geometry and turns the ellipsoid height into a sea-level one`() {
        val points = jitteredTrack()
        val corrected = TrackPresenter(geoid).mslCorrected(points)

        assertEquals(points.size, corrected.size)
        points.forEachIndexed { index, raw ->
            assertEquals(raw.lat, corrected[index].lat, 0.0)
            assertEquals(raw.lon, corrected[index].lon, 0.0)
            assertEquals(geoid.mslFromEllipsoid(raw.altitude!!, raw.lat, raw.lon), corrected[index].altitude!!, 0.0)
            assertTrue("MSL must sit below the ellipsoid height over Europe", corrected[index].altitude!! < raw.altitude!!)
        }
        assertTrue("the undulation over France is a large positive number", undulation > 40.0)
    }

    @Test
    fun `a point with no stored altitude keeps none`() {
        val corrected = TrackPresenter(geoid).mslCorrected(straightTrack().map { it.copy(altitude = null) })

        corrected.forEach { assertNull(it.altitude) }
    }

    @Test
    fun `with no geoid the points come back untouched`() {
        val points = straightTrack()

        assertSame(points, TrackPresenter().mslCorrected(points))
        assertSame(points, TrackPresenter().present(points, smoothed = false))
    }

    @Test
    fun `the geoid source is only resolved on the first correction`() {
        var resolutions = 0
        val presenter =
            TrackPresenter {
                resolutions++
                geoid
            }
        assertEquals(0, resolutions)

        presenter.mslCorrected(straightTrack())
        presenter.mslCorrected(straightTrack())

        assertEquals(1, resolutions)
    }

    @Test
    fun `with smoothing off the presented track is exactly the sea-level one`() {
        val points = jitteredTrack()
        val presenter = TrackPresenter(geoid)

        assertEquals(presenter.mslCorrected(points), presenter.present(points, smoothed = false))
    }

    @Test
    fun `smoothing moves the track closer to the true line without touching identity fields or altitude`() {
        val points = jitteredTrack(count = 60)
        val presenter = TrackPresenter(geoid)
        val presented = presenter.present(points, smoothed = true)
        val recorded = presenter.mslCorrected(points)

        assertEquals(points.size, presented.size)
        points.forEachIndexed { index, raw ->
            assertEquals(raw.id, presented[index].id)
            assertEquals(raw.tripId, presented[index].tripId)
            assertEquals(raw.ts, presented[index].ts)
            assertEquals(raw.segment, presented[index].segment)
            assertEquals(raw.accuracyMeters, presented[index].accuracyMeters)
            // The toggle never changes an altitude: same sea-level value in both modes.
            assertEquals(recorded[index].altitude!!, presented[index].altitude!!, 0.0)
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
    fun `presentByTrip smooths each trip on its own and preserves input order`() {
        val presenter = TrackPresenter(geoid)
        val tripOne = straightTrack(count = 10, tripId = 1L)
        // A second trip 1 km east, interleaved in ts order the way TripDao.getAllPoints returns them.
        val tripTwo = (0 until 10).map { fix(it, eastMeters = 1_000.0, tripId = 2L) }
        val mixed = tripOne.zip(tripTwo).flatMap { (a, b) -> listOf(a, b) }

        val presented = presenter.presentByTrip(mixed, smoothed = true)

        val expected =
            presenter.present(tripOne, smoothed = true)
                .zip(presenter.present(tripTwo, smoothed = true))
                .flatMap { (a, b) -> listOf(a, b) }
        assertEquals(expected, presented)
    }

    @Test
    fun `presentByTrip on a single-trip list is exactly present`() {
        val presenter = TrackPresenter(geoid)
        val points = jitteredTrack()

        assertEquals(presenter.present(points, smoothed = true), presenter.presentByTrip(points, smoothed = true))
        assertEquals(presenter.present(points, smoothed = false), presenter.presentByTrip(points, smoothed = false))
    }

    @Test
    fun `the raw view drops the stored bearing so the map draws straight lines, the smoothed view keeps a heading`() {
        val presenter = TrackPresenter(geoid)
        val points = jitteredTrack(count = 60).map { it.copy(speedMps = 5f, bearingDeg = 45f) }

        assertTrue(presenter.present(points, smoothed = false).all { it.bearingDeg == null })
        assertTrue(presenter.presentByTrip(points, smoothed = false).all { it.bearingDeg == null })
        assertTrue(presenter.present(points, smoothed = true).any { it.bearingDeg != null })
        assertEquals(points.map { it.copy(bearingDeg = null) }, TrackPresenter.straight(points))
    }
}
