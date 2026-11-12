package com.personaltrack.eval

import com.personaltrack.data.db.TrackPointEntity
import com.personaltrack.data.db.TripSpan
import com.personaltrack.map.RenderedLine
import com.personaltrack.map.SegmentThinning
import com.personaltrack.map.TrackCurves
import com.personaltrack.map.TrackRenderer
import com.personaltrack.map.toTrackPoint
import com.personaltrack.stats.HudAggregationCalculator
import com.personaltrack.stats.StatsPoints
import com.personaltrack.stats.TrackPresenter
import com.personaltrack.stats.TripSummary
import com.personaltrack.stats.elevation.GeoidTestGrid
import com.personaltrack.stats.smoothing.RobustTrackSmoother
import com.personaltrack.stats.smoothing.TripwiseSmoothing
import com.personaltrack.ui.map.GeoBox
import com.personaltrack.ui.map.GlobalMapLoader
import com.personaltrack.ui.map.GlobalMapModel
import com.personaltrack.ui.map.LevelOfDetail
import com.personaltrack.ui.map.MapViewport
import com.personaltrack.ui.map.TripLevelsCache
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs
import kotlin.math.ceil

/**
 * The global map over the owner's GPX exports (one trip a file): the heap its "all periods" load retains, and the proof
 * that the streamed load ([GlobalMapLoader]) shows what the whole-history load did (HUD totals, 2 m lines, HALO points).
 * Skipped unless `-Powner.mapmem=<directory of GPX exports>`; prints sizes and counts only, never a coordinate.
 * `-Powner.mapmem.scale=N` also loads every trip N times over (distinct trip ids) for the scale figures. Also measures
 * the Stats tab's kept points ([StatsPoints]).
 */
class GlobalMapMemoryProbeTest {
    private val presenter = TrackPresenter(GeoidTestGrid.instance)
    private val world = GeoBox(-90.0, -180.0, 90.0, 180.0)

    @Test
    fun `measures and checks the global map over the owner exports when asked to`() {
        val dir = System.getProperty("owner.mapmem")?.takeIf { it.isNotBlank() }
        assumeTrue("owner map memory probe not requested (-Powner.mapmem)", dir != null)
        val files = File(dir!!).listFiles { f -> f.name.endsWith(".gpx") }.orEmpty().sortedBy { it.name }
        val reference = wholeHistoryReference(files)
        val base = usedAfterGc()
        val cache = TripLevelsCache()
        val loader = GlobalMapLoader(pointsOf = { span -> rowsOf(files, span.tripId) }, present = presenter::mslCorrected, cache = cache)
        val spans = files.indices.map { TripSpan(it + 1L, reference.counts[it], 0L, 0L) }
        val model = runBlocking { loader.load(spans, smoothed = true) }
        report("streamed model + cache (${cache.cachedBytes() / 1000} kB cache)", base, reference.total)
        compare(reference, model, loader)
        for (zoom in listOf(10.0, 13.0, 16.0)) {
            val shown = runBlocking { loader.show(model, MapViewport(zoom, world), previous = null) }
            val bands = shown.plan.values.groupingBy { it }.eachCount()
            println("probe: zoom $zoom: ${shown.tracksByTrip.values.sumOf { it.size }} vertices shown, bands $bands")
        }
        largestTripPeak(files, reference.counts)
        val statsBase = usedAfterGc()
        val statsPoints = files.indices.flatMap { rowsOf(files, it + 1L).map(StatsPoints::slim) }
        report("Stats tab's kept points (slim)", statsBase, statsPoints.size)
        check(statsPoints.isNotEmpty())
        val scale = System.getProperty("owner.mapmem.scale")?.toIntOrNull() ?: 1
        if (scale > 1) scaled(files, spans, scale, reference.total)
    }

    private fun scaled(
        files: List<File>,
        spans: List<TripSpan>,
        scale: Int,
        total: Int,
    ) {
        val copies = (0 until scale).flatMap { copy -> spans.map { it.copy(tripId = copy * 1000L + it.tripId) } }
        val loader = GlobalMapLoader(pointsOf = { span -> rowsOf(files, span.tripId % 1000) }, present = presenter::mslCorrected)
        val base = usedAfterGc()
        val model = runBlocking { loader.load(copies, smoothed = true) }
        report("x$scale model + cache (${model.trips.size} trips)", base, total * scale)
        val shown = runBlocking { loader.show(model, MapViewport(16.0, world), previous = null) }
        report("x$scale + lines at zoom 16 (${shown.tracksByTrip.values.sumOf { it.size }} vertices)", base, total * scale)
    }

    /** Every intermediate of one trip's build ([com.personaltrack.ui.map.TripLevels.build]) live at once: the streamed peak. */
    private fun largestTripPeak(
        files: List<File>,
        counts: List<Int>,
    ) {
        val tripId = counts.indices.maxBy { counts[it] } + 1L
        val base = usedAfterGc()
        val raw = rowsOf(files, tripId)
        val recorded = presenter.mslCorrected(raw)
        val track = RobustTrackSmoother.smooth(recorded)
        val drawn = track.applyTo(recorded)
        val points = drawn.map { it.toTrackPoint() }
        val curved = TrackCurves.densify(points)
        report("largest trip (${raw.size} points, ${curved.size} curved), all stages live", base, raw.size)
        check(listOf(raw, recorded, drawn, points, curved).all { it.isNotEmpty() })
    }

    /** What the whole-history load showed (0.27.3), kept small: HUD aggregate, 2 m lines, HALO points per trip. */
    private class Reference(
        val counts: List<Int>,
        val hud: TripSummary?,
        val lines: Map<Long, List<TrackRenderer.TrackPoint>>,
        val heatmap: Map<Long, List<TrackRenderer.TrackPoint>>,
    ) {
        val total: Int get() = counts.sum()
    }

    private fun wholeHistoryReference(files: List<File>): Reference {
        val before = usedAfterGc()
        val raw = files.indices.flatMap { rowsOf(files, it + 1L) }.sortedBy { it.ts }
        report("raw rows", before, raw.size)
        val recorded = presenter.mslCorrected(raw)
        val smoothing = TripwiseSmoothing(recorded)
        val drawn = smoothing.smoothedPoints()
        val byTrip = drawn.groupBy({ it.tripId }, { it.toTrackPoint() })
        val lines = RenderedLine.ofTrips(byTrip, RenderedLine.OVERVIEW_TOLERANCE_METERS, 200_000)
        val factor = ceil(drawn.size.toDouble() / HEATMAP).toInt().coerceAtLeast(2)
        val heatmap =
            drawn.groupBy { it.tripId }.mapValues { (_, trip) ->
                SegmentThinning.thin(trip, factor) { it.segment }.map { it.toTrackPoint() }
            }
        val hud = HudAggregationCalculator.aggregate(recorded) { smoothing.totals(it.first().tripId) }
        report("whole-history load, all stages live", before, raw.size)
        check(listOf(raw, recorded, drawn, byTrip.values).all { it.isNotEmpty() })
        println("probe: ${files.size} trips, ${raw.size} points")
        return Reference(raw.groupingBy { it.tripId }.eachCount().toSortedMap().values.toList(), hud, lines, heatmap)
    }

    private fun compare(
        reference: Reference,
        model: GlobalMapModel,
        loader: GlobalMapLoader,
    ) {
        assertEquals(reference.hud, model.hudSummary)
        val mid = runBlocking { loader.show(model, MapViewport(LevelOfDetail.MID_MIN_ZOOM, world), previous = null) }.tracksByTrip
        assertEquals(reference.lines, mid)
        for ((tripId, points) in reference.heatmap) {
            val streamed = model.heatmapByTrip.getValue(tripId)
            assertEquals(points.size, streamed.size)
            points.zip(streamed).forEach { (a, b) ->
                check(abs(a.lat - b.lat) < 1e-7 && abs(a.lon - b.lon) < 1e-7 && a.segment == b.segment) { "heatmap point moved" }
            }
        }
        println("probe: HUD identical, 2 m lines identical (${mid.values.sumOf { it.size }} vertices), HALO identical within 1 cm")
    }

    private fun rowsOf(
        files: List<File>,
        tripId: Long,
    ): List<TrackPointEntity> {
        val trip = files[(tripId - 1).toInt()].inputStream().buffered().use { OwnerTripGpx.parse(it) }
        // Fresh boxes and strings per row, as a Room cursor builds them.
        return trip.points.mapIndexed { i, p ->
            p.copy(
                id = i + 1L,
                tripId = tripId,
                altitude = p.altitude?.let { java.lang.Double.valueOf(it) },
                accuracyMeters = p.accuracyMeters?.let { java.lang.Float.valueOf(it) },
                speedMps = p.speedMps?.let { java.lang.Float.valueOf(it) },
                verticalAccuracyMeters = p.verticalAccuracyMeters?.let { java.lang.Float.valueOf(it) },
                speedAccuracyMps = p.speedAccuracyMps?.let { java.lang.Float.valueOf(it) },
                bearingDeg = p.bearingDeg?.let { java.lang.Float.valueOf(it) },
                provider = p.provider?.let { String(it.toCharArray()) },
            )
        }
    }

    private fun report(
        stage: String,
        base: Long,
        points: Int,
    ) {
        val used = usedAfterGc() - base
        println("probe: %-62s %8.1f MB  %6.1f B/point".format(stage, used / 1e6, used.toDouble() / points))
    }

    private fun usedAfterGc(): Long {
        repeat(4) {
            System.gc()
            Thread.sleep(100)
        }
        val rt = Runtime.getRuntime()
        return rt.totalMemory() - rt.freeMemory()
    }

    private companion object {
        const val HEATMAP = 25_000
    }
}
