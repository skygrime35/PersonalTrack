package com.personaltrack.data.trips

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Shared fallback naming for trips without a user-given name (GPX export, split). */
object TripNaming {
    private val DISPLAY_FORMAT =
        ThreadLocal.withInitial {
            SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }
        }

    fun defaultName(startTs: Long): String = DISPLAY_FORMAT.get()!!.format(Date(startTs))
}
