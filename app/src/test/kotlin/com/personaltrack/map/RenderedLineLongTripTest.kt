package com.personaltrack.map

import com.personaltrack.data.db.TrackPointEntity
import com.personaltrack.stats.TrackPresenter
import com.personaltrack.stats.smoothing.Arc
import com.personaltrack.stats.smoothing.Piece
import com.personaltrack.stats.smoothing.Scenario
import com.personaltrack.stats.smoothing.Straight
import com.personaltrack.stats.smoothing.SyntheticRoutes
import com.personaltrack.stats.smoothing.generate
import com.personaltrack.ui.history.renderedForDetail
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The trip detail's render path on long 1 Hz drives, the case the bench's real traces never reach
 * (all under 3000 points): an urban loop built from the synthetic route pieces (right-angle corners,
 * a 40 m roundabout taken full circle, plus a 15 m roundabout and a highway ramp loop), driven lap
 * after lap with stops and outages. The pre-fix stride cut those bends by metres; the drawn line must
 * now follow the full curved line within the detail tolerance.
 */
class RenderedLineLongTripTest {
    private val lap: List<Piece> =
        SyntheticRoutes.urbanCar +
            listOf(
                Arc(15.0, 270.0, 7.0),
                Straight(400.0, 13.0),
                Arc(60.0, -270.0, 15.0),
                Straight(500.0, 20.0),
                Arc(8.0, 90.0, 6.0),
                Straight(200.0, 10.0),
            )

    /** [minutes] of 1 Hz driving, its fixes cut into a new segment after any gap over 5 s. */
    private fun drive(minutes: Int): List<TrackRenderer.TrackPoint> {
        val seconds = minutes * 60
        val laps = seconds / 200 + 2
        val scenario =
            Scenario(
                "long urban drive $minutes min",
                List(laps) { lap }.flatten(),
                seconds,
                1,
                0.5,
                4_242L + minutes,
                stops = (1 until seconds / 900).map { k -> k * 900.0..k * 900.0 + 45.0 },
                extraGaps = (1 until seconds / 1_300).map { k -> k * 1_300.0 + 300.0..k * 1_300.0 + 320.0 },
            )
        val fixes = generate(scenario).fixes
        var segment = 0
        val segmented =
            fixes.mapIndexed { i, fix ->
                if (i > 0 && fix.ts - fixes[i - 1].ts > 5_000L) segment++
                fix.copy(segment = segment)
            }
        return TrackPresenter().present(segmented, smoothed = true).map(TrackPointEntity::toTrackPoint)
    }

    private fun check(minutes: Int) {
        val points = drive(minutes)
        val full = TrackCurves.densify(points)
        val started = System.nanoTime()
        val rendered = points.renderedForDetail()
        val millis = (System.nanoTime() - started) / 1e6
        val deviation = RenderedLineCheck.maxDeviation(full, rendered)
        val stride = RenderedLineCheck.deviationsByTime(full, RenderedLineCheck.strideLine(points)).sorted()
        val after = RenderedLineCheck.deviationsByTime(full, rendered).sorted()
        println(
            "long drive $minutes min: ${points.size} points, full line ${full.size} vertices; " +
                "stride (before) max ${"%.1f".format(stride.last())} m p99 ${"%.1f".format(stride[stride.size * 99 / 100])} m; " +
                "rendered ${rendered.size} vertices, max ${"%.2f".format(after.last())} m, $millis ms",
        )
        assertTrue("more than the old 3000-point threshold", points.size > 3_000)
        assertTrue("deviation $deviation m", deviation <= RenderedLine.DETAIL_TOLERANCE_METERS + 1e-6)
        assertTrue("${rendered.size} vertices", rendered.size <= RenderedLine.DETAIL_MAX_VERTICES)
    }

    @Test
    fun `a 75 min urban drive is drawn within the detail tolerance`() = check(75)

    @Test
    fun `a 28k-point drive is drawn within the detail tolerance`() = check(470)
}
