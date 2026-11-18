package com.personaltrack.stats.elevation

import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Proves the Android path end to end: the 2 MB grid really is packaged in `res/raw`, and
 * `openRawResource` hands it back byte-identical despite aapt storing it deflated.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class GeoidFactoryTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()

    @Test
    fun `the bundled resource parses and answers with the published French undulation`() {
        val geoid = GeoidFactory.get(context)

        assertEquals(44.5, geoid.undulationMeters(48.8566, 2.3522), 1.5)
    }

    @Test
    fun `the parsed grid is cached rather than re-read per call`() {
        assertSame(GeoidFactory.get(context), GeoidFactory.get(context))
    }
}
