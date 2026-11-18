package com.personaltrack.data.settings

/**
 * The recommended tracking settings, defined once: the defaults of a fresh install ([SettingsRepository]) and what the
 * Settings > Recording "Restore recommended settings" button writes. Chosen from the owner's field data with the random
 * settings mode (ADR 0005 addendum 2026-11-12): 3 s passes the cases where 7 s and 12 s open or cut a trace, auto-pause
 * stays on, ultra precision records three times the points of 3 s for no measurable gain.
 */
object RecommendedTrackingSettings {
    const val INTERVAL_SECONDS = 3
    const val AUTO_PAUSE = true
    const val ULTRA_PRECISION = false

    val settings = RecordingSettings(INTERVAL_SECONDS, ULTRA_PRECISION, AUTO_PAUSE)
}
