package com.personaltrack.data.trips

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Shared fallback naming for trips without a user-given name (GPX export, split, display). */
object TripNaming {
    private val DISPLAY_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.US)

    /** Default name of a trip started at [startTs], in the user's time zone (the device's, by default). */
    fun defaultName(
        startTs: Long,
        zone: ZoneId = ZoneId.systemDefault(),
    ): String = DISPLAY_FORMAT.format(Instant.ofEpochMilli(startTs).atZone(zone))
}
