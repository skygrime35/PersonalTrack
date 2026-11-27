package com.personaltrack.eval

import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Gradle entry point of [OwnerTripReplay]. Skipped unless `-Powner.gpx=<export.gpx>` or `-Powner.fieldlog=<archive.zip>` is given (see
 * `scripts/eval/run_owner_trip.sh`), so the normal unit-test run never reads private data. Properties (forwarded from
 * `-Powner.*` by `app/build.gradle.kts`):
 * - `owner.gpx`: the PersonalTrack GPX export of one trip;
 * - `owner.out`: output directory (default: `<gpx without .gpx>-replay` beside the GPX), never inside the repository;
 * - `owner.fieldlog`: a preprod field log ([FieldLogTrip]): the trip archive of the preprod export (`.zip`, its GPX
 *   then replaces `owner.gpx`) or a bare `.ndjson` (with `owner.gpx`); the recorder replays its delivered fixes under
 *   its logged schedule ([FieldLogComparison]);
 * - `owner.schedule`: optional settings schedule file ([OwnerTripSchedule.parse]); without it the schedule is the field
 *   log's, else inferred from the stored cadence ([OwnerTripScheduleInference]) and the inference is reported.
 */
class OwnerTripReplayTest {
    @Test
    fun `replays an field trip when asked to`() {
        val gpx = System.getProperty("owner.gpx")?.takeIf { it.isNotBlank() }
        val fieldLogFile = System.getProperty("owner.fieldlog")?.takeIf { it.isNotBlank() }?.let(::File)
        assumeTrue("field trip not requested (-Powner.gpx or -Powner.fieldlog)", gpx != null || fieldLogFile != null)
        val fieldLog = fieldLogFile?.let { FieldLogTrip.read(it) }
        val input = File(gpx ?: fieldLogFile!!.path)
        val out = File(System.getProperty("owner.out")?.takeIf { it.isNotBlank() } ?: (input.path.substringBeforeLast('.') + "-replay"))
        val repo = File(System.getProperty("user.dir")).absoluteFile.parentFile
        require(!out.absoluteFile.startsWith(repo)) { "owner outputs must stay outside the repository: $out" }
        val trip =
            gpx?.let { File(it).inputStream().buffered().use { s -> OwnerTripGpx.parse(s) } }
                ?: requireNotNull(fieldLog?.gpx) { "a bare field log needs its GPX: -Powner.gpx, or the trip archive (.zip)" }
        assertTrue("no point in $input", trip.points.isNotEmpty())
        val inferred = OwnerTripScheduleInference.infer(trip.points)
        val scheduleFile = System.getProperty("owner.schedule")?.takeIf { it.isNotBlank() }
        val schedule = scheduleFile?.let { OwnerTripSchedule.parse(File(it).readText()) } ?: fieldLog?.schedule() ?: inferred.schedule
        val evidence =
            if (scheduleFile == null && fieldLog == null) {
                inferred.evidence
            } else {
                listOf("given by ${scheduleFile ?: fieldLogFile}; inference for comparison:") + inferred.schedule.entries.map { "  $it" } +
                    inferred.evidence
            }
        val comparison = fieldLog?.let { FieldLogComparison(it, schedule) }
        val metrics = OwnerTripReplay(trip, schedule, evidence, out, fieldLog = comparison).run()
        println("field trip ${trip.name}: ${trip.points.size} points, ${trip.segments} segments, schedule ${schedule.source} -> $out")
        println("field trip recorder: ${metrics["recorder"]}")
        metrics["fieldlog"]?.let { println("field trip field log: $it") }
    }
}
