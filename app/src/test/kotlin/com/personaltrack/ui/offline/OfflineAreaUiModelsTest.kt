package com.personaltrack.ui.offline

import com.personaltrack.data.db.OfflineAreaEntity
import com.personaltrack.data.db.OfflineAreaKind
import com.personaltrack.data.db.OfflineAreaState
import com.personaltrack.map.ContentProgress
import com.personaltrack.map.DownloadProgress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Locale

class OfflineAreaUiModelsTest {
    private fun entity(
        id: Long = 1,
        name: String = "Bretagne",
        state: OfflineAreaState = OfflineAreaState.DOWNLOADING,
        sizeBytes: Long = 0,
        includeBaseMap: Boolean = true,
        includeTerrain: Boolean = false,
        terrainState: OfflineAreaState? = null,
        terrainSizeBytes: Long = 0,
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
        includeBaseMap = includeBaseMap,
        includeTerrain = includeTerrain,
        terrainState = terrainState,
        terrainSizeBytes = terrainSizeBytes,
    )

    // --- mergeOfflineAreas ---

    @Test
    fun `merge attaches matching progress by area id`() {
        val area = entity(id = 7, includeTerrain = true, terrainState = OfflineAreaState.DOWNLOADING)
        val baseProgress = DownloadProgress(completed = 5, total = 10, bytes = 100)
        val terrainProgress = DownloadProgress(completed = 2, total = 4, bytes = 50)

        val merged = mergeOfflineAreas(listOf(area), mapOf(7L to ContentProgress(baseProgress, terrainProgress)))

        assertEquals(baseProgress, merged.single().baseProgress)
        assertEquals(terrainProgress, merged.single().terrainProgress)
    }

    @Test
    fun `merge leaves an entity without progress when no id matches`() {
        val area = entity(id = 1)
        val merged = mergeOfflineAreas(listOf(area), emptyMap())
        assertNull(merged.single().baseProgress)
        assertNull(merged.single().terrainProgress)
    }

    // --- displayState ---

    @Test
    fun `displayState is DOWNLOADING when base is READY but terrain is DOWNLOADING`() {
        val ui =
            OfflineAreaUi(
                entity(
                    state = OfflineAreaState.READY,
                    includeTerrain = true,
                    terrainState = OfflineAreaState.DOWNLOADING,
                ),
                baseProgress = null,
                terrainProgress = null,
            )
        assertEquals(OfflineAreaState.DOWNLOADING, ui.displayState)
    }

    @Test
    fun `displayState is FAILED when base is FAILED and terrain is READY`() {
        val ui =
            OfflineAreaUi(
                entity(
                    state = OfflineAreaState.FAILED,
                    includeTerrain = true,
                    terrainState = OfflineAreaState.READY,
                ),
                baseProgress = null,
                terrainProgress = null,
            )
        assertEquals(OfflineAreaState.FAILED, ui.displayState)
    }

    @Test
    fun `displayState is FAILED when terrain alone is FAILED`() {
        val ui =
            OfflineAreaUi(
                entity(
                    state = OfflineAreaState.READY,
                    includeTerrain = true,
                    terrainState = OfflineAreaState.FAILED,
                ),
                baseProgress = null,
                terrainProgress = null,
            )
        assertEquals(OfflineAreaState.FAILED, ui.displayState)
    }

    @Test
    fun `displayState is READY when base alone is READY`() {
        val ui = OfflineAreaUi(entity(state = OfflineAreaState.READY), baseProgress = null, terrainProgress = null)
        assertEquals(OfflineAreaState.READY, ui.displayState)
    }

    @Test
    fun `displayState ignores an inactive content even if its stored state is stale FAILED`() {
        // includeTerrain = false: terrainState shouldn't matter even if set to FAILED from a prior removal.
        val ui =
            OfflineAreaUi(
                entity(state = OfflineAreaState.READY, includeTerrain = false, terrainState = OfflineAreaState.FAILED),
                baseProgress = null,
                terrainProgress = null,
            )
        assertEquals(OfflineAreaState.READY, ui.displayState)
    }

    // --- aggregateFraction ---

    @Test
    fun `aggregateFraction is null when no progress total is known`() {
        val ui = OfflineAreaUi(entity(), baseProgress = null, terrainProgress = null)
        assertNull(ui.aggregateFraction)
    }

    @Test
    fun `aggregateFraction weights by each content's total`() {
        val ui =
            OfflineAreaUi(
                entity(includeTerrain = true, terrainState = OfflineAreaState.DOWNLOADING),
                baseProgress = DownloadProgress(completed = 8, total = 8, bytes = 0),
                terrainProgress = DownloadProgress(completed = 1, total = 2, bytes = 0),
            )
        // (8 + 1) / (8 + 2) = 0.9
        assertEquals(0.9f, ui.aggregateFraction!!, 0.0001f)
    }

    @Test
    fun `aggregateFraction ignores a content whose total is not yet known`() {
        val ui =
            OfflineAreaUi(
                entity(includeTerrain = true, terrainState = OfflineAreaState.DOWNLOADING),
                baseProgress = DownloadProgress(completed = 5, total = 10, bytes = 0),
                terrainProgress = DownloadProgress(completed = 0, total = 0, bytes = 0),
            )
        assertEquals(0.5f, ui.aggregateFraction!!, 0.0001f)
    }

    // --- totalSizeBytes ---

    @Test
    fun `totalSizeBytes sums base and terrain sizes`() {
        val ui = OfflineAreaUi(entity(sizeBytes = 100, terrainSizeBytes = 25), baseProgress = null, terrainProgress = null)
        assertEquals(125L, ui.totalSizeBytes)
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

    @Test
    fun `formatBytes uses a comma decimal separator in French`() {
        assertEquals("1,5 KB", formatBytes(1_500, Locale.FRENCH))
    }
}
