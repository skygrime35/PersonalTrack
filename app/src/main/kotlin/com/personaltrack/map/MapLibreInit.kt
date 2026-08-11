package com.personaltrack.map

import android.content.Context
import org.maplibre.android.MapLibre

/**
 * Bootstraps the native MapLibre engine exactly once per process. Call [ensure] before the first
 * [TrackMap] is composed (e.g. from [android.app.Application.onCreate]) and again defensively from
 * [TrackMap] itself, since [org.maplibre.android.MapLibre.hasInstance] makes the second call a no-op.
 */
object MapLibreInit {
    fun ensure(context: Context) {
        if (!MapLibre.hasInstance()) {
            try {
                MapLibre.getInstance(context.applicationContext)
            } catch (_: UnsatisfiedLinkError) {
                // JVM unit tests (Robolectric) ship no native MapLibre library; on a device this never fires.
            }
        }
    }
}
