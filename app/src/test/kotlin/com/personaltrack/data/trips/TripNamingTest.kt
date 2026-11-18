package com.personaltrack.data.trips

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.ZoneId

class TripNamingTest {
    // 2026-07-15T09:02:00Z (Paris summer time, UTC+2) and 2026-01-15T09:02:00Z (Paris winter time, UTC+1)
    private val summerTs = 1_784_106_120_000L
    private val winterTs = 1_768_467_720_000L

    @Test
    fun namesInParisSummerTime() {
        assertEquals("2026-07-15 11:02", TripNaming.defaultName(summerTs, ZoneId.of("Europe/Paris")))
    }

    @Test
    fun namesInParisWinterTime() {
        assertEquals("2026-01-15 10:02", TripNaming.defaultName(winterTs, ZoneId.of("Europe/Paris")))
    }

    @Test
    fun namesInUtc() {
        assertEquals("2026-07-15 09:02", TripNaming.defaultName(summerTs, ZoneId.of("UTC")))
    }
}
