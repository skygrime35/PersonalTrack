package com.personaltrack.ui.offline

import com.personaltrack.data.db.OfflineAreaEntity
import com.personaltrack.data.db.OfflineAreaKind
import com.personaltrack.data.db.OfflineAreaState
import com.personaltrack.map.DownloadProgress
import com.personaltrack.map.GeoBounds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OfflineAreaUiModelsTest {
    private fun entity(
        id: Long = 1,
        name: String = "Bretagne",
        state: OfflineAreaState = OfflineAreaState.DOWNLOADING,
        sizeBytes: Long = 0,
    ) = OfflineAreaEntity(
        id = id,
        name = name,
        kind = OfflineAreaKind.PACK,
        minLat = 47.0,
        minLon = -5.0,
        maxLat = 49.0,
        maxLon = -1.0,
        minZoom = 0,
        maxZoom = 12,
        sizeBytes = sizeBytes,
        state = state,
        createdTs = 1_000L,
    )

    // --- mergeOfflineAreas ---

    @Test
    fun `merge attaches matching progress to a DOWNLOADING entity`() {
        val area = entity()
        val key = AreaKey.of(area)
        val progress = DownloadProgress(completed = 5, total = 10, bytes = 100)

        val merged = mergeOfflineAreas(listOf(area), mapOf(key to progress))

        assertEquals(progress, merged.single().progress)
        assertEquals(0.5f, merged.single().progressFraction)
    }

    @Test
    fun `merge leaves READY and FAILED entities without progress even if a stale key matches`() {
        val ready = entity(id = 1, state = OfflineAreaState.READY)
        val failed = entity(id = 2, state = OfflineAreaState.FAILED)
        val progress = DownloadProgress(completed = 5, total = 10, bytes = 100)
        val progressByKey = mapOf(AreaKey.of(ready) to progress, AreaKey.of(failed) to progress)

        val merged = mergeOfflineAreas(listOf(ready, failed), progressByKey)

        assertNull(merged[0].progress)
        assertNull(merged[1].progress)
    }

    @Test
    fun `merge leaves a DOWNLOADING entity without progress when no key matches`() {
        val area = entity()
        val merged = mergeOfflineAreas(listOf(area), emptyMap())
        assertNull(merged.single().progress)
    }

    @Test
    fun `progressFraction is null when total is not yet known`() {
        val progress = DownloadProgress(completed = 0, total = 0, bytes = 0)
        val ui = OfflineAreaUi(entity(), progress)
        assertNull(ui.progressFraction)
    }

    // --- AreaKey ---

    @Test
    fun `AreaKey of bounds and of entity agree for the same area`() {
        val area = entity()
        val bounds = GeoBounds(area.minLat, area.minLon, area.maxLat, area.maxLon)
        assertEquals(AreaKey.of(area), AreaKey.of(area.name, bounds, area.maxZoom))
    }

    @Test
    fun `AreaKey differs when maxZoom differs`() {
        val area = entity()
        val bounds = GeoBounds(area.minLat, area.minLon, area.maxLat, area.maxLon)
        assert(AreaKey.of(area.name, bounds, 12) != AreaKey.of(area.name, bounds, 15))
    }

    // --- formatBytes ---

    @Test
    fun `formatBytes formats sub-kilobyte sizes in bytes`() {
        assertEquals("512 B", formatBytes(512))
    }

    @Test
    fun `formatBytes formats kilobytes and megabytes`() {
        assertEquals("1.5 KB", formatBytes(1_500))
        assertEquals("2.0 MB", formatBytes(2_000_000))
    }

    @Test
    fun `formatBytes formats gigabytes`() {
        assertEquals("1.0 GB", formatBytes(1_000_000_000))
    }
}
