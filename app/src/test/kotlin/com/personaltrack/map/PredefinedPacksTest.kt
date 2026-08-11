package com.personaltrack.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PredefinedPacksTest {
    @Test
    fun `ALL has no sanity issues`() {
        assertEquals(emptyList<PackSanityIssue>(), sanityCheckPacks(PredefinedPacks.ALL))
    }

    @Test
    fun `ALL covers the 13 French metropolitan regions, common European countries, Morocco and both US coasts`() {
        assertEquals(13, PredefinedPacks.FRENCH_REGIONS.size)
        assertTrue(PredefinedPacks.FRENCH_REGIONS.any { it.name == "Corse" })
        assertTrue(PredefinedPacks.EUROPEAN_COUNTRIES.size >= 15)
        assertTrue(PredefinedPacks.OTHER_COUNTRIES.any { it.name.contains("Maroc") })
        assertTrue(PredefinedPacks.OTHER_COUNTRIES.any { it.name.contains("Est") })
        assertTrue(PredefinedPacks.OTHER_COUNTRIES.any { it.name.contains("Ouest") })
        assertEquals(
            PredefinedPacks.FRENCH_REGIONS.size + PredefinedPacks.EUROPEAN_COUNTRIES.size + PredefinedPacks.OTHER_COUNTRIES.size,
            PredefinedPacks.ALL.size,
        )
    }

    @Test
    fun `every pack defaults to maxZoom 12`() {
        PredefinedPacks.ALL.forEach { assertEquals("${it.name} should default to maxZoom 12", PACK_DEFAULT_MAX_ZOOM, it.maxZoom) }
        assertEquals(12, PACK_DEFAULT_MAX_ZOOM)
    }

    @Test
    fun `sanityCheckPacks flags an inverted latitude bbox`() {
        val bad = MapPack("Bad", minLat = 10.0, minLon = 0.0, maxLat = 5.0, maxLon = 1.0)
        val issues = sanityCheckPacks(listOf(bad))
        assertTrue(issues.any { it.packName == "Bad" && it.reason.contains("minLat") })
    }

    @Test
    fun `sanityCheckPacks flags an inverted longitude bbox`() {
        val bad = MapPack("Bad", minLat = 0.0, minLon = 10.0, maxLat = 5.0, maxLon = 1.0)
        val issues = sanityCheckPacks(listOf(bad))
        assertTrue(issues.any { it.packName == "Bad" && it.reason.contains("minLon") })
    }

    @Test
    fun `sanityCheckPacks flags out-of-range coordinates`() {
        val badLat = MapPack("BadLat", minLat = -95.0, minLon = 0.0, maxLat = 5.0, maxLon = 1.0)
        val badLon = MapPack("BadLon", minLat = 0.0, minLon = 0.0, maxLat = 5.0, maxLon = 190.0)
        val issues = sanityCheckPacks(listOf(badLat, badLon))
        assertTrue(issues.any { it.packName == "BadLat" && it.reason.contains("latitude") })
        assertTrue(issues.any { it.packName == "BadLon" && it.reason.contains("longitude") })
    }

    @Test
    fun `sanityCheckPacks flags an unreasonable maxZoom`() {
        val bad = MapPack("Bad", minLat = 0.0, minLon = 0.0, maxLat = 5.0, maxLon = 1.0, maxZoom = 25)
        val issues = sanityCheckPacks(listOf(bad))
        assertTrue(issues.any { it.packName == "Bad" && it.reason.contains("maxZoom") })
    }

    @Test
    fun `sanityCheckPacks flags duplicate pack names`() {
        val a = MapPack("Dup", minLat = 0.0, minLon = 0.0, maxLat = 5.0, maxLon = 1.0)
        val b = MapPack("Dup", minLat = 10.0, minLon = 0.0, maxLat = 15.0, maxLon = 1.0)
        val issues = sanityCheckPacks(listOf(a, b))
        assertTrue(issues.any { it.packName == "Dup" && it.reason.contains("duplicate") })
    }

    @Test
    fun `sanityCheckPacks on a single valid pack yields no issues`() {
        val ok = MapPack("Ok", minLat = 0.0, minLon = 0.0, maxLat = 5.0, maxLon = 1.0)
        assertEquals(emptyList<PackSanityIssue>(), sanityCheckPacks(listOf(ok)))
    }

    @Test
    fun `custom area default max zoom is 15`() {
        assertEquals(15, OfflineAreaManager.CUSTOM_AREA_DEFAULT_MAX_ZOOM)
    }
}
