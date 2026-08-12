package com.personaltrack.ui.terrain3d

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Guards the `assets/terrain3d` bundle against silent vendoring regressions.
 *
 * The 3D terrain WebView loads `maplibre-gl.mjs`, an ESM bundle that in turn imports
 * `./maplibre-gl-shared.mjs` and loads `./maplibre-gl-worker.mjs` as a web worker at runtime.
 * A prior vendoring pass copied only the officially-published `maplibre-gl.mjs` from the npm
 * tarball and missed these two sibling chunks, which shipped to production and broke the 3D
 * screen with "couldn't load the 3D view" — a failure invisible to Gradle/lint/ktlint because
 * asset files are opaque to the Kotlin compiler. This test keeps the ESM import graph closed
 * over the files actually present in `assets/terrain3d`, so a missing chunk fails a JVM test
 * instead of shipping.
 */
@RunWith(RobolectricTestRunner::class)
class TerrainAssetsIntegrityTest {
    private val expectedFiles =
        setOf(
            "index.html",
            "app.js",
            "maplibre-gl.mjs",
            "maplibre-gl-shared.mjs",
            "maplibre-gl-worker.mjs",
            "maplibre-gl.css",
            "fallback-style.json",
            "README.md",
            "LICENSE.maplibre-gl.txt",
        )

    private val scriptExtensions = setOf(".js", ".mjs")

    // Matches ESM import specifiers: from "./foo.mjs" or import "./foo.mjs".
    private val relativeImportRegex = Regex("""(?:from|import)\s*"(\./[^"]+)"""")

    // Matches runtime worker references such as new URL("./maplibre-gl-worker.mjs", ...) or
    // string concatenation building the worker file name. Deliberately excludes the "-dev"
    // debug variant, which is never vendored.
    private val workerRuntimeRefRegex = Regex("""maplibre-gl-worker[\w-]*\.mjs""")

    @Test
    fun `assets terrain3d contains exactly the expected non-empty files`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val actualFiles = context.assets.list("terrain3d")!!.toSet()

        assertEquals(expectedFiles, actualFiles)

        for (fileName in actualFiles) {
            context.assets.open("terrain3d/$fileName").use { input ->
                assertTrue("terrain3d/$fileName should not be empty", input.read() != -1)
            }
        }
    }

    @Test
    fun `every relative import and worker reference in terrain3d scripts resolves to a vendored asset`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val actualFiles = context.assets.list("terrain3d")!!.toSet()
        val scriptFiles = actualFiles.filter { name -> scriptExtensions.any { name.endsWith(it) } }

        assertTrue("expected at least one .js/.mjs asset to check", scriptFiles.isNotEmpty())

        for (fileName in scriptFiles) {
            val content =
                context.assets.open("terrain3d/$fileName").use { input ->
                    input.readBytes().toString(Charsets.UTF_8)
                }

            val referenced = mutableSetOf<String>()

            relativeImportRegex.findAll(content).forEach { match ->
                // Strip the leading "./" to compare against asset file names.
                referenced += match.groupValues[1].removePrefix("./")
            }
            workerRuntimeRefRegex.findAll(content).forEach { match ->
                // The "-dev" debug worker variant is never vendored; skip it deliberately.
                if (!match.value.endsWith("-dev.mjs")) {
                    referenced += match.value
                }
            }

            for (reference in referenced) {
                assertTrue(
                    "terrain3d/$fileName references \"$reference\", which is missing from assets/terrain3d " +
                        "(present: $actualFiles) — the ESM import graph must stay closed on vendored files",
                    reference in actualFiles,
                )
            }
        }
    }
}
