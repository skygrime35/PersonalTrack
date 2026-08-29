package com.personaltrack.ui.offline

import com.personaltrack.data.db.OfflineAreaEntity
import com.personaltrack.data.db.OfflineAreaState
import com.personaltrack.map.ContentProgress
import com.personaltrack.map.DownloadProgress
import java.util.Locale

/** One row of the offline-maps list: the Room row plus live progress for each content currently downloading. */
data class OfflineAreaUi(
    val entity: OfflineAreaEntity,
    val baseProgress: DownloadProgress?,
    val terrainProgress: DownloadProgress?,
) {
    /**
     * Aggregate display state across whichever contents are active ([OfflineAreaEntity.includeBaseMap] for
     * [OfflineAreaEntity.state], [OfflineAreaEntity.includeTerrain] for [OfflineAreaEntity.terrainState]):
     * DOWNLOADING if any active content is DOWNLOADING, else FAILED if any active content is FAILED, else READY.
     */
    val displayState: OfflineAreaState
        get() {
            val activeStates =
                buildList {
                    if (entity.includeBaseMap) add(entity.state)
                    if (entity.includeTerrain) entity.terrainState?.let { add(it) }
                }
            return when {
                OfflineAreaState.DOWNLOADING in activeStates -> OfflineAreaState.DOWNLOADING
                OfflineAreaState.FAILED in activeStates -> OfflineAreaState.FAILED
                else -> OfflineAreaState.READY
            }
        }

    /** Progress across both contents, weighted by each content's own `total` — null when neither total is known yet. */
    val aggregateFraction: Float?
        get() {
            val progresses = listOfNotNull(baseProgress, terrainProgress).filter { it.total > 0 }
            if (progresses.isEmpty()) return null
            val totalCompleted = progresses.sumOf { it.completed }
            val totalOf = progresses.sumOf { it.total }
            return (totalCompleted.toFloat() / totalOf.toFloat()).coerceIn(0f, 1f)
        }

    val totalSizeBytes: Long
        get() = entity.sizeBytes + entity.terrainSizeBytes
}

/** Pure merge: attaches [progressByArea] (keyed by area id) to each entity. Testable without Android. */
fun mergeOfflineAreas(
    entities: List<OfflineAreaEntity>,
    progressByArea: Map<Long, ContentProgress>,
): List<OfflineAreaUi> =
    entities.map { entity ->
        val progress = progressByArea[entity.id]
        OfflineAreaUi(entity, progress?.base, progress?.terrain)
    }

/** Human-readable size, e.g. "3.4 MB" / "1.2 GB". [locale] only affects the decimal separator (e.g. "1,5 KB" in French). */
fun formatBytes(
    bytes: Long,
    locale: Locale = Locale.ROOT,
): String {
    if (bytes < 1_000) return "$bytes B"
    val units = listOf("KB", "MB", "GB", "TB")
    var value = bytes.toDouble()
    var unitIndex = -1
    while (value >= 1_000 && unitIndex < units.lastIndex) {
        value /= 1_000
        unitIndex++
    }
    return String.format(locale, "%.1f %s", value, units[unitIndex])
}
