package com.personaltrack.eval

import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Gradle entry point of [OwnerTripReplay]. Skipped unless `-Powner.gpx=<export.gpx>` is given (see
 * `scripts/eval/run_owner_trip.sh`), so the normal unit-test run never reads private data. Properties (forwarded from
 * `-Powner.*` by `app/build.gradle.kts`):
 * - `owner.gpx`: the PersonalTrack GPX export of one trip;
 * - `owner.out`: output directory (default: `<gpx without .gpx>-replay` beside the GPX), never inside the repository;
 * - `owner.schedule`: optional settings schedule file ([OwnerTripSchedule.parse]); without it the schedule is inferred
 *   from the stored cadence ([OwnerTripScheduleInference]) and the inference is reported.
 */
class OwnerTripReplayTest {
    @Test
    fun `replays an owner trip when asked to`() {
        val gpx = System.getProperty("owner.gpx")
        assumeTrue("owner trip not requested (-Powner.gpx)", !gpx.isNullOrBlank())
        val input = File(gpx!!)
        val out = File(System.getProperty("owner.out")?.takeIf { it.isNotBlank() } ?: (input.path.removeSuffix(".gpx") + "-replay"))
        val repo = File(System.getProperty("user.dir")).absoluteFile.parentFile
        require(!out.absoluteFile.startsWith(repo)) { "owner outputs must stay outside the repository: $out" }
        val trip = input.inputStream().buffered().use { OwnerTripGpx.parse(it) }
        assertTrue("no point in $gpx", trip.points.isNotEmpty())
        val inferred = OwnerTripScheduleInference.infer(trip.points)
        val scheduleFile = System.getProperty("owner.schedule")?.takeIf { it.isNotBlank() }
        val schedule = scheduleFile?.let { OwnerTripSchedule.parse(File(it).readText()) } ?: inferred.schedule
        val evidence =
            if (scheduleFile == null) {
                inferred.evidence
            } else {
                listOf("given by $scheduleFile; inference for comparison:") + inferred.schedule.entries.map { "  $it" } + inferred.evidence
            }
        val metrics = OwnerTripReplay(trip, schedule, evidence, out).run()
        println("owner trip ${trip.name}: ${trip.points.size} points, ${trip.segments} segments, schedule ${schedule.source} -> $out")
        println("owner trip recorder: ${metrics["recorder"]}")
    }
}
