package com.personaltrack.ui.history

import com.personaltrack.core.LocalPlane
import com.personaltrack.map.TrackRenderer
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.sin

/**
 * The trip detail's render path ([renderedForDetail]) keeps the split/crop contract: indices come off
 * the full list ([TripEditMath]), and each half of the preview ends exactly on the recorded points
 * either side of the cut, so the slider position maps to the right recorded point on the map.
 */
class DetailRenderTest {
    private val plane = LocalPlane(45.0, 5.0)

    private val points =
        (0 until 9_000).map { i ->
            TrackRenderer.TrackPoint(
                lat = plane.latFromNorth(i * 8.0),
                lon = plane.lonFromEast(40.0 * sin(i / 25.0)),
                segment = i / 2_500,
                ts = i * 1_000L,
                speedMps = 8f,
            )
        }

    private fun assertSamePlace(
        expected: TrackRenderer.TrackPoint,
        actual: TrackRenderer.TrackPoint,
    ) {
        assertEquals(expected.lat, actual.lat, 0.0)
        assertEquals(expected.lon, actual.lon, 0.0)
        assertEquals(expected.ts, actual.ts)
    }

    @Test
    fun `each split half ends on the recorded points either side of the split index`() {
        for (splitIndex in listOf(1, 1_234, 2_500, 4_999, 8_999)) {
            val before = points.take(splitIndex).renderedForDetail()
            val after = points.drop(splitIndex).renderedForDetail()

            assertSamePlace(points[0], before.first())
            assertSamePlace(points[splitIndex - 1], before.last())
            assertSamePlace(points[splitIndex], after.first())
            assertSamePlace(points.last(), after.last())
        }
    }

    @Test
    fun `the kept part of a crop starts and ends on the recorded crop bounds`() {
        val (kept, _) = TripEditMath.keptAndRemoved(points, 777, 6_543)

        val drawn = kept.renderedForDetail()

        assertSamePlace(points[777], drawn.first())
        assertSamePlace(points[6_543], drawn.last())
    }
}
