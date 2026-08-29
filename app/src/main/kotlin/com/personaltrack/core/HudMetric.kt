package com.personaltrack.core

/**
 * One statistic that can appear in the HUD frame (RecordScreen/GlobalMapScreen live overlay while
 * recording) and be picked, in order, on the Personalization screen — see
 * [com.personaltrack.data.settings.SettingsRepository.hudMetrics]. Declaration order is the stable
 * display order: [com.personaltrack.data.settings.SettingsRepository.hudMetrics] re-sorts whatever
 * it reads back into this order rather than trusting stored order.
 *
 * Formatting per metric lives in `com.personaltrack.stats.format` (next to
 * [com.personaltrack.stats.TripSummary]) rather than here, since it needs
 * [com.personaltrack.stats.MeasureFormatter] — kept out of `core/` to stay free of Android/locale
 * concerns.
 */
enum class HudMetric {
    DURATION,
    DISTANCE,
    MOVING_TIME,
    AVG_SPEED,
    TOP_SPEED,
    ALT_MIN,
    ALT_MAX,
    ASCENT,
    DESCENT,
    POINTS,
}
