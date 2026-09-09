package com.personaltrack.stats.elevation

import org.junit.Assert.assertTrue
import java.io.File

/**
 * Loads the real bundled EGM96 grid straight from `res/raw` — these tests exercise the shipped
 * data, not a fixture, so a regenerated or truncated resource fails them. Parsed once: the file is
 * 2 MB and every test in this package wants the same instance.
 */
object GeoidTestGrid {
    /** Unit tests run with the module directory as the working directory; the fallback covers a repo-root run. */
    private val CANDIDATE_PATHS =
        listOf(
            "src/main/res/raw/egm96_15min.bin",
            "app/src/main/res/raw/egm96_15min.bin",
        )

    val instance: Geoid by lazy {
        val file = CANDIDATE_PATHS.map(::File).firstOrNull { it.isFile }
        assertTrue("egm96_15min.bin not found; run scripts/gen_egm96_grid.py", file != null)
        Geoid.fromBytes(file!!.readBytes())
    }
}
