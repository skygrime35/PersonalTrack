package com.personaltrack.eval

import com.personaltrack.data.db.TrackPointEntity
import com.personaltrack.data.db.TripEntity
import com.personaltrack.data.gpx.GpxWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.Instant

class OwnerTripVariantsTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun point(
        millis: Long,
        north: Double,
        speed: Float = 1.4f,
        segment: Int = 0,
    ) = TrackPointEntity(
        tripId = 1L,
        ts = T0 + millis,
        lat = 48.0 + north / 111_195.0,
        lon = -1.6,
        accuracyMeters = 4f,
        speedMps = speed,
        segment = segment,
    )

    private fun walk(
        fromMillis: Long,
        toMillis: Long,
        stepMillis: Long,
        segment: Int = 0,
    ) = (fromMillis..toMillis step stepMillis).map { point(it, it * 1.4e-3, segment = segment) }

    @Test
    fun `keeps the delivered fix nearest each tick, the earlier one on a tie`() {
        // fixes at 0, 0.4, 1.0, 1.5, 2.0, 2.4, 3.1 s; ticks every second.
        val source = listOf(0L, 400L, 1_000L, 1_500L, 2_000L, 2_400L, 3_100L).map { point(it, it * 1.4e-3) }
        val out = OwnerTripVariants.resample(source, 1_000L).map { it.ts - T0 }
        assertEquals(listOf(0L, 1_000L, 2_000L, 3_100L), out)
        // ticks every 3 s: 0 and 3 (3.1 nearest); 1.5 s ties between 1.0 and 2.0 never matter here.
        assertEquals(listOf(0L, 3_100L), OwnerTripVariants.resample(source, 3_000L).map { it.ts - T0 })
        val tie = listOf(0L, 2_500L, 3_500L).map { point(it, 0.0) }
        assertEquals(listOf(0L, 2_500L), OwnerTripVariants.resample(tie, 3_000L).map { it.ts - T0 })
    }

    @Test
    fun `never upsamples and invents nothing in a gap`() {
        val source = walk(0L, 600_000L, 3_000L) + walk(1_800_000L, 2_400_000L, 3_000L, segment = 1)
        val ultra = OwnerTripVariants.resample(source, 1_000L)
        assertEquals(source, ultra)
        val sparse = OwnerTripVariants.resample(source, 7_000L)
        assertTrue(sparse.all { it in source })
        assertTrue(sparse.zipWithNext().all { (a, b) -> a.ts < b.ts })
        assertTrue(sparse.none { it.ts - T0 in 600_001L until 1_800_000L })
        // 3 s fixes at 7 s ticks: one fix within 1.5 s of every tick that has one within 3.5 s.
        assertTrue(sparse.zipWithNext().filter { (a, b) -> a.segment == b.segment }.all { (a, b) -> b.ts - a.ts in 6_000L..9_000L })
        assertEquals(source.first(), sparse.first())
    }

    @Test
    fun `a 3 s source gets the reference and the 3, 7 and 12 s variants, no ultra`() {
        val source = walk(0L, 900_000L, 3_000L)
        val reference = OwnerTripSchedule(listOf(OwnerTripSchedule.Entry(T0 - 86_400_000L, 3, autoPause = true, ultra = false)), "file")
        val variants = OwnerTripVariants.of(source, reference)
        assertEquals(listOf("ref", "3s-ap", "3s-noap", "7s-ap", "7s-noap", "12s-ap", "12s-noap"), variants.map { it.name })
        assertEquals(source, variants[0].points)
        val noap = variants.single { it.name == "12s-noap" }
        val setting = noap.schedule.at(T0 + 500_000L)
        assertEquals(12_000L, setting.effectiveIntervalMillis)
        assertFalse(setting.autoPause)
        assertFalse(setting.ultra)
        assertTrue(variants.single { it.name == "7s-ap" }.schedule.at(T0).autoPause)
        assertEquals(
            listOf("ultra: the source is not ultra-precision throughout (never upsampled)"),
            OwnerTripVariants.skipped(source, reference),
        )
    }

    @Test
    fun `an ultra source adds the ultra variants, a 7 s stretch removes the 3 s ones`() {
        val source = walk(0L, 600_000L, 1_000L)
        val ultra = OwnerTripSchedule(listOf(OwnerTripSchedule.Entry(T0, 3, autoPause = false, ultra = true)), "file")
        val variants = OwnerTripVariants.of(source, ultra)
        assertEquals(9, variants.size)
        val u = variants.single { it.name == "ultra-ap" }
        assertEquals(source, u.points)
        assertEquals(1_000L, u.schedule.at(T0).effectiveIntervalMillis)
        assertTrue(u.schedule.at(T0).autoPause)
        assertTrue(OwnerTripVariants.skipped(source, ultra).isEmpty())
        val mixed =
            OwnerTripSchedule(
                listOf(
                    OwnerTripSchedule.Entry(T0, 3, autoPause = true, ultra = false),
                    OwnerTripSchedule.Entry(T0 + 200_000L, 7, autoPause = false, ultra = false),
                    // never in force: starts after the last fix
                    OwnerTripSchedule.Entry(T0 + 700_000L, 12, autoPause = false, ultra = true),
                ),
                "file",
            )
        assertEquals(listOf("ref", "7s-ap", "7s-noap", "12s-ap", "12s-noap"), OwnerTripVariants.of(source, mixed).map { it.name })
        assertEquals(2, OwnerTripVariants.entriesInForce(source, mixed).size)
    }

    @Test
    fun `lists the recorded pauses of the source`() {
        val source = walk(0L, 60_000L, 3_000L) + walk(100_000L, 160_000L, 3_000L, 1) + walk(400_000L, 460_000L, 3_000L, 2)
        assertEquals(listOf(OwnerTripVariants.Pause(T0 + 160_000L, T0 + 400_000L)), OwnerTripVariants.sourcePauses(source))
    }

    @Test
    fun `the matrix writes every cell, the same with one thread or three`() {
        val gpxDir = tmp.newFolder("trips")
        val first = walk(0L, 300_000L, 1_000L) + walk(900_000L, 1_200_000L, 1_000L, segment = 1)
        val second = walk(0L, 400_000L, 3_000L)
        writeGpx(File(gpxDir, "a.gpx"), first)
        writeGpx(File(gpxDir, "b.gpx"), second)
        val schedules = tmp.newFolder("schedules")
        File(schedules, "a.txt").writeText("2026-10-21T08:00:00Z interval=3 autopause=off ultra=on\n")
        val trips = gpxDir.listFiles()!!.toList()
        val one = tmp.newFolder("one")
        val three = tmp.newFolder("three")
        val matrix = OwnerTripMatrix(trips, schedules, one, threads = 1).run()
        OwnerTripMatrix(trips, schedules, three, threads = 3).run()
        val cells = matrix["cells"] as List<*>
        // a: ultra source, 9 cells; b: inferred 3 s, 7 cells.
        assertEquals(16, cells.size)
        assertTrue(cells.all { (it as Map<*, *>)["error"] == null })
        for (cell in cells.map { (it as Map<*, *>)["dir"] as String }) {
            for (name in listOf("recorder_stored.csv", "recorder_pairs.csv", "input.csv", "metrics.json")) {
                val a = File(one, "$cell/replay/$name")
                assertTrue("$a missing", a.isFile)
                assertEquals("$cell/$name", a.readText(), File(three, "$cell/replay/$name").readText())
            }
        }
        assertTrue(File(one, "matrix.json").readText().contains("\"skipped_variants\""))
    }

    private fun writeGpx(
        file: File,
        points: List<TrackPointEntity>,
    ) {
        val trip = TripEntity(id = 1L, name = file.name, startTs = points.first().ts)
        file.writeText(StringBuilder().also { GpxWriter.writeAll(listOf(trip to points), emptyList(), it) }.toString())
    }

    private companion object {
        val T0 = Instant.parse("2026-10-21T08:00:00Z").toEpochMilli()
    }
}
