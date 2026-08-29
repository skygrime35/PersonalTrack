package com.personaltrack.core

/**
 * Display unit system for distance, speed and elevation across the app (Record, History,
 * TripDetail, Stats, map legends, the recording notification, the Quick Settings tile). GPX
 * files always store meters — this only governs on-screen formatting, see
 * [com.personaltrack.stats.MeasureFormatter]. METRIC is the app default.
 */
enum class UnitSystem { METRIC, IMPERIAL }
