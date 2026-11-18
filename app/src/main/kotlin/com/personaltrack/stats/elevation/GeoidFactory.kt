package com.personaltrack.stats.elevation

import android.content.Context
import com.personaltrack.R

/**
 * The Android side of [Geoid]: reads the bundled `res/raw/egm96_15min.bin` and hands out the one
 * parsed instance. Kept apart from [Geoid] itself so the engine stays a pure JVM class.
 *
 * Loading is lazy and the result is cached for the process lifetime: parsing costs a ~2 MB read
 * plus a 2 MB `ShortArray`, so it must happen once, off the first caller's thread, and never
 * per trip or per point. Double-checked locking because the first call can come from the
 * recording service and the UI at the same time.
 */
object GeoidFactory {
    @Volatile
    private var instance: Geoid? = null

    /** The shared [Geoid], parsing it on first use. Throws if the bundled resource is unreadable. */
    fun get(context: Context): Geoid =
        instance ?: synchronized(this) {
            instance ?: Geoid.fromStream(context.resources.openRawResource(R.raw.egm96_15min)).also { instance = it }
        }
}
