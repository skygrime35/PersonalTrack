package com.personaltrack.stats

import com.personaltrack.data.db.TrackPointEntity
import com.personaltrack.stats.LiveTrackPresenter.Companion.FREEZE_AGE_MILLIS
import com.personaltrack.stats.LiveTrackPresenter.Companion.PREVIEW_MIN_POINTS
import com.personaltrack.stats.LiveTrackPresenter.Companion.RESMOOTH_INTERVAL_MILLIS
import com.personaltrack.stats.elevation.GeoidTestGrid
import com.personaltrack.stats.smoothing.RobustTrackSmoother
import com.personaltrack.stats.smoothing.SmoothingModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * The live trip's incremental presentation, fed the way `TripDao.observePoints` feeds it: the whole
 * list again on every insert. Tracks are synthetic (a curving path at a steady speed, fixed-seed
 * Gaussian noise) and the clock is the fixes' own timestamps, so every run is reproducible.
 */
class LiveTrackPresenterTest {
    private val presenter = TrackPresenter(GeoidTestGrid.instance)
    private val metersPerLatDegree = 6_371_000.0 * PI / 180.0
    private val metersPerLonDegree = metersPerLatDegree * cos(BASE_LAT * PI / 180.0)

    /** Every smoother window size (overlap included) and every altitude-correction input size, in call order. */
    private val smoothedSizes = mutableListOf<Int>()
    private val correctedSizes = mutableListOf<Int>()

    private fun newLive() =
        LiveTrackPresenter(
            mslCorrected = { points ->
                correctedSizes += points.size
                presenter.mslCorrected(points)
            },
            smoothTail = { points, from ->
                smoothedSizes += points.size - RobustTrackSmoother.tailWindowStart(points, from)
                RobustTrackSmoother.smoothTail(points, from).applyTo(points)
            },
        )

    /** A noisy fix every [intervalMillis] along a gently curving path at [speedMps]. */
    private fun track(
        count: Int,
        intervalMillis: Long = 1_000L,
        speedMps: Double = 1.4,
        noiseMeters: Double = 4.0,
        seed: Long = 7L,
    ): List<TrackPointEntity> {
        val random = Random(seed)
        var east = 0.0
        var north = 0.0
        return (0 until count).map { index ->
            val heading = index * intervalMillis / 1_000.0 * 0.01
            val step = speedMps * intervalMillis / 1_000.0
            east += step * cos(heading)
            north += step * sin(heading)
            TrackPointEntity(
                id = index + 1L,
                tripId = TRIP_ID,
                ts = index * intervalMillis,
                lat = BASE_LAT + (north + random.nextGaussian() * noiseMeters) / metersPerLatDegree,
                lon = BASE_LON + (east + random.nextGaussian() * noiseMeters) / metersPerLonDegree,
                altitude = 500.0 + random.nextGaussian() * 3.0,
                accuracyMeters = noiseMeters.toFloat(),
            )
        }
    }

    /** Feeds [points] one insert at a time, the fix's own timestamp standing in for the clock. */
    private fun feedOneByOne(
        live: LiveTrackPresenter,
        points: List<TrackPointEntity>,
        smoothed: Boolean = true,
    ): List<LiveTrack> = (1..points.size).map { size -> live.update(TRIP_ID, points.subList(0, size), smoothed, points[size - 1].ts) }

    private fun distanceMeters(
        a: TrackPointEntity,
        b: TrackPointEntity,
    ): Double = hypot((a.lat - b.lat) * metersPerLatDegree, (a.lon - b.lon) * metersPerLonDegree)

    @Test
    fun `a point old enough to be frozen stays byte-identical in every later emission`() {
        val points = track(count = 600)
        val emissions = feedOneByOne(newLive(), points)
        val last = emissions.last().drawn

        emissions.forEach { emission ->
            val newestTs = emission.recorded.last().ts
            // Frozen at the latest by the re-smoothing that must have run within the last interval.
            val frozenBefore = newestTs - FREEZE_AGE_MILLIS - RESMOOTH_INTERVAL_MILLIS
            emission.drawn.forEachIndexed { index, point ->
                if (point.ts <= frozenBefore) assertSame("point $index moved after freezing", last[index], point)
            }
        }
    }

    @Test
    fun `the re-smoothed tail joins the frozen line with no step, at every re-smoothing`() {
        listOf(
            track(count = 600),
            track(count = 400, noiseMeters = 12.0, seed = 3L),
            track(count = 200, intervalMillis = 7_000L, speedMps = 12.0, noiseMeters = 8.0, seed = 5L),
        ).forEach { points ->
            val live = newLive()
            var lastResmooth = -1
            points.indices.forEach { index ->
                val calls = smoothedSizes.size
                val emission = live.update(TRIP_ID, points.subList(0, index + 1), true, points[index].ts)
                if (smoothedSizes.size == calls) return@forEach
                lastResmooth = index
                // What a one-shot smoothing of everything recorded so far would draw.
                val corrected = presenter.mslCorrected(points.subList(0, index + 1))
                val reference = RobustTrackSmoother.smooth(corrected).applyTo(corrected)
                var worstStepError = 0.0
                for (k in 1..index) {
                    val drawnStep = distanceMeters(emission.drawn[k - 1], emission.drawn[k])
                    val referenceStep = distanceMeters(reference[k - 1], reference[k])
                    worstStepError = maxOf(worstStepError, abs(drawnStep - referenceStep))
                    val offset = distanceMeters(emission.drawn[k], reference[k])
                    assertTrue("point $k is $offset m off", offset < JOIN_TOLERANCE_METERS)
                }
                assertTrue("a step is off by $worstStepError m", worstStepError < 2 * JOIN_TOLERANCE_METERS)
            }
            val lastIndex = points.size - 1
            assertTrue("the throttle must still let re-smoothings through", lastResmooth > lastIndex - RESMOOTH_INTERVAL_MILLIS / 1_000)
        }
    }

    @Test
    fun `work per update is bounded by the window, not by the trip length`() {
        // Two hours at 1 Hz, one insert at a time.
        val points = track(count = 7_200, seed = 11L)
        feedOneByOne(newLive(), points)

        // Each update corrects the one new point only.
        assertTrue(correctedSizes.all { it <= 1 })
        // Each re-smoothing covers the smoother's overlap plus the points of the last freeze age and interval.
        val bound = ((SmoothingModel.TAIL_OVERLAP_MILLIS + FREEZE_AGE_MILLIS + RESMOOTH_INTERVAL_MILLIS) / 1_000L).toInt() + 2
        assertTrue("largest smoother input ${smoothedSizes.max()} exceeds $bound", smoothedSizes.max() <= bound)
        // At most one re-smoothing per interval.
        assertTrue(smoothedSizes.size <= points.size / (RESMOOTH_INTERVAL_MILLIS / 1_000L).toInt() + 1)
    }

    @Test
    fun `between re-smoothings new points are appended corrected but unsmoothed`() {
        val points = track(count = 200)
        val live = newLive()
        feedOneByOne(live, points.subList(0, 100))
        val callsBefore = smoothedSizes.size

        // Half a second later: inside the throttle window (the last re-smoothing ran at 95 s), so no
        // smoothing, but the line still grows.
        val emission = live.update(TRIP_ID, points.subList(0, 101), true, points[99].ts + 500L)

        assertEquals(callsBefore, smoothedSizes.size)
        assertEquals(101, emission.drawn.size)
        assertEquals(emission.recorded.last(), emission.drawn.last())

        // Once the interval has elapsed, the appended point is smoothed like the rest.
        val later = live.update(TRIP_ID, points.subList(0, 102), true, points[99].ts + RESMOOTH_INTERVAL_MILLIS)
        assertEquals(callsBefore + 1, smoothedSizes.size)
        assertTrue(later.drawn.last() != later.recorded.last())
    }

    @Test
    fun `a purged suffix disappears at once and the frozen line before it is untouched`() {
        val points = track(count = 300)
        val live = newLive()
        val before = feedOneByOne(live, points).last()
        val callsBefore = smoothedSizes.size

        // The auto-pause purge deletes the last 100 points; one second later, throttle or not.
        val cut = live.update(TRIP_ID, points.subList(0, 200), true, points.last().ts + 1_000L)

        assertEquals(callsBefore + 1, smoothedSizes.size)
        assertEquals(200, cut.drawn.size)
        assertEquals(points.subList(0, 200).map { it.id }, cut.drawn.map { it.id })
        val frozenBefore = points.last().ts - FREEZE_AGE_MILLIS - RESMOOTH_INTERVAL_MILLIS
        cut.drawn.forEachIndexed { index, point -> if (point.ts <= frozenBefore) assertSame(before.drawn[index], point) }

        // Recording resumes after the cut with fresh ids: they are simply appended.
        val resumed =
            points.subList(0, 200) +
                track(count = 5, seed = 99L).map { it.copy(id = it.id + 10_000L, ts = points.last().ts + 60_000L + it.ts) }
        val next = live.update(TRIP_ID, resumed, true, points.last().ts + 60_000L)
        assertEquals(resumed.map { it.id }, next.drawn.map { it.id })
    }

    @Test
    fun `with smoothing off the drawn track is the corrected one and the smoother never runs`() {
        val points = track(count = 100)
        val emissions = feedOneByOne(newLive(), points, smoothed = false)

        assertTrue(smoothedSizes.isEmpty())
        assertEquals(presenter.mslCorrected(points), emissions.last().drawn)
        assertEquals(emissions.last().recorded, emissions.last().drawn)
    }

    @Test
    fun `a drawn point that is not smoothed carries no bearing, so the raw line is straight`() {
        val points = track(count = 100).map { it.copy(bearingDeg = 90f) }

        val raw = feedOneByOne(newLive(), points, smoothed = false).last()
        assertTrue(raw.drawn.all { it.bearingDeg == null })
        assertTrue(raw.recorded.all { it.bearingDeg == 90f })

        // Smoothed: the fixes appended between two re-smoothings are not smoothed either.
        val live = newLive()
        live.update(TRIP_ID, points.subList(0, 50), true, 0L)
        val between = live.update(TRIP_ID, points.subList(0, 52), true, 1L)
        assertNull(between.drawn[50].bearingDeg)
        assertNull(between.drawn[51].bearingDeg)
    }

    @Test
    fun `recorded keeps the recorded geometry with sea-level altitudes whatever the toggle`() {
        val points = track(count = 120)
        val emission = feedOneByOne(newLive(), points).last()

        assertEquals(presenter.mslCorrected(points), emission.recorded)
    }

    @Test
    fun `a toggle flip or another trip starts over from the stored points`() {
        val points = track(count = 120)
        val live = newLive()
        feedOneByOne(live, points)

        val raw = live.update(TRIP_ID, points, false, points.last().ts)
        assertEquals(presenter.mslCorrected(points), raw.drawn)

        val otherTrip = track(count = 10, seed = 21L).map { it.copy(tripId = OTHER_TRIP_ID) }
        val other = live.update(OTHER_TRIP_ID, otherTrip, true, points.last().ts)
        assertEquals(OTHER_TRIP_ID, other.tripId)
        assertEquals(otherTrip.map { it.id }, other.drawn.map { it.id })
    }

    @Test
    fun `a long first presentation previews the straight track, then smooths it without correcting twice`() {
        val points = track(count = PREVIEW_MIN_POINTS + 100).map { it.copy(bearingDeg = 90f) }
        val live = newLive()

        val preview = live.preview(TRIP_ID, points, true, 0L)!!
        assertTrue(smoothedSizes.isEmpty())
        assertEquals(presenter.mslCorrected(points), preview.recorded)
        assertEquals(TrackPresenter.straight(preview.recorded), preview.drawn)

        val smoothed = live.update(TRIP_ID, points, true, 0L)
        assertEquals(listOf(points.size), correctedSizes.filter { it > 0 })
        assertEquals(listOf(points.size), smoothedSizes)
        assertEquals(preview.recorded, smoothed.recorded)
        assertTrue(smoothed.drawn.last() != preview.drawn.last())
    }

    @Test
    fun `no preview when the update is cheap anyway`() {
        val points = track(count = PREVIEW_MIN_POINTS + 100)

        assertNull(newLive().preview(TRIP_ID, points.subList(0, PREVIEW_MIN_POINTS - 1), true, 0L))
        assertNull(newLive().preview(TRIP_ID, points, false, 0L))
        assertNull(newLive().preview(null, emptyList(), true, 0L))

        // Once presented, a catch-up only re-smooths what came after the frozen prefix.
        val live = newLive()
        live.update(TRIP_ID, points.subList(0, PREVIEW_MIN_POINTS), true, 0L)
        assertNull(live.preview(TRIP_ID, points, true, RESMOOTH_INTERVAL_MILLIS))
    }

    @Test
    fun `no trip recording presents nothing`() {
        assertEquals(LiveTrack.NONE, newLive().update(null, emptyList(), true, 0L))
    }

    companion object {
        private const val TRIP_ID = 1L
        private const val OTHER_TRIP_ID = 2L
        private const val BASE_LAT = 45.0
        private const val BASE_LON = 5.0

        /**
         * Largest distance between the incremental line and a one-shot smoothing of the same points: a
         * frozen point may still have moved by up to 0.25 m in a one-shot smoothing that saw later fixes,
         * and the robust reweighting of a truncated window differs slightly from the full one's.
         */
        private const val JOIN_TOLERANCE_METERS = 1.0
    }
}
