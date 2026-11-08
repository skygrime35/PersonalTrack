package com.personaltrack.eval

import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Gradle entry point of [OwnerTripMatrix]. Skipped unless `-Powner.matrix=<directory of GPX exports>` is given (see
 * `scripts/eval/run_owner_matrix.sh`), so the normal unit-test run never reads private data. Properties (forwarded from
 * `-Powner.*` by `app/build.gradle.kts`):
 * - `owner.matrix`: directory holding the trips' `*.gpx` exports;
 * - `owner.out`: output directory (one matrix label), never inside the repository;
 * - `owner.schedules`: optional directory of `<trip>.txt` reference schedules ([OwnerTripSchedule.parse]);
 * - `owner.threads`: cells replayed at once (default 2);
 * - `owner.cells`: optional comma-separated filters on `<trip>/<variant>` (substrings);
 * - `owner.periods`: optional comma-separated preprod field logs (trip archives or bare `.ndjson`): each logged settings
 *   period becomes a trip of its own ([FieldLogPeriods]); `owner.matrix` may then be empty.
 */
class OwnerTripMatrixTest {
    @Test
    fun `replays the owner-trip matrix when asked to`() {
        val dir = System.getProperty("owner.matrix")?.takeIf { it.isNotBlank() }
        val periods = System.getProperty("owner.periods").orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }.map(::File)
        assumeTrue("owner matrix not requested (-Powner.matrix or -Powner.periods)", dir != null || periods.isNotEmpty())
        val trips = dir?.let { File(it).listFiles { f -> f.name.endsWith(".gpx") }.orEmpty().toList() }.orEmpty()
        val extra = periods.flatMap { FieldLogPeriods.sources(it) }
        assertTrue("no GPX in $dir and no field-log period", trips.isNotEmpty() || extra.isNotEmpty())
        val out = File(requireNotNull(System.getProperty("owner.out")?.takeIf { it.isNotBlank() }) { "owner.out is required" })
        val repo = File(System.getProperty("user.dir")).absoluteFile.parentFile
        require(!out.absoluteFile.startsWith(repo)) { "owner outputs must stay outside the repository: $out" }
        val matrix =
            OwnerTripMatrix(
                trips = trips,
                schedules = System.getProperty("owner.schedules")?.takeIf { it.isNotBlank() }?.let(::File),
                out = out,
                threads = System.getProperty("owner.threads")?.toIntOrNull() ?: 2,
                cells = System.getProperty("owner.cells").orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() },
                extra = extra,
            ).run()

        @Suppress("UNCHECKED_CAST")
        val failed = (matrix["cells"] as List<Map<String, Any?>>).filter { it["error"] != null }
        println("owner matrix: ${(matrix["cells"] as List<*>).size} cells in ${matrix["replay_seconds"]} s -> $out")
        assertTrue("cells failed: ${failed.map { "${it["dir"]}: ${it["error"]}" }}", failed.isEmpty())
    }
}
