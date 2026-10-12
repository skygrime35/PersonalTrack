package com.personaltrack.eval

import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Gradle entry point of [BenchRunner]. Skipped unless `-Pbench.runDir=...` is given (see
 * `scripts/eval/run_bench.sh`), so the normal unit-test run never reads the datasets or the network.
 */
class BenchRunnerTest {
    @Test
    fun `runs the GNSS bench when asked to`() {
        val runner = BenchRunner.fromSystemProperties()
        assumeTrue("GNSS bench not requested (-Pbench.runDir)", runner != null)
        val cases = runner!!.run()
        assertTrue("the bench replayed nothing", cases.isNotEmpty())
    }
}
