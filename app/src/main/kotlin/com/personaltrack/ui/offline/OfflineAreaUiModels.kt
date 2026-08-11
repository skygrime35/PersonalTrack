package com.personaltrack.ui.offline

import com.personaltrack.data.db.OfflineAreaEntity
import com.personaltrack.data.db.OfflineAreaState
import com.personaltrack.map.DownloadProgress
import com.personaltrack.map.GeoBounds

/**
 * Identifies an in-flight download so live [DownloadProgress] (only available on the [Flow] a
 * download was started from, not on the DB row) can be re-attached to the matching DOWNLOADING
 * [OfflineAreaEntity] once [com.personaltrack.map.OfflineAreaManager.downloadArea] has inserted it.
 */
data class AreaKey(
    val name: String,
    val minLat: Double,
    val minLon: Double,
    val maxLat: Double,
    val maxLon: Double,
    val maxZoom: Int,
) {
    companion object {
        fun of(
            name: String,
            bounds: GeoBounds,
            maxZoom: Int,
        ): AreaKey = AreaKey(name, bounds.minLat, bounds.minLon, bounds.maxLat, bounds.maxLon, maxZoom)

        fun of(entity: OfflineAreaEntity): AreaKey =
            AreaKey(entity.name, entity.minLat, entity.minLon, entity.maxLat, entity.maxLon, entity.maxZoom)
    }
}

/** One row of the offline-maps list: the Room row plus live progress, when it's currently downloading. */
data class OfflineAreaUi(val entity: OfflineAreaEntity, val progress: DownloadProgress?) {
    val progressFraction: Float?
        get() = progress?.let { if (it.total <= 0) null else (it.completed.toFloat() / it.total.toFloat()).coerceIn(0f, 1f) }
}

/** Pure merge: attaches [progressByKey] to whichever entities are currently DOWNLOADING. Testable without Android. */
fun mergeOfflineAreas(
    entities: List<OfflineAreaEntity>,
    progressByKey: Map<AreaKey, DownloadProgress>,
): List<OfflineAreaUi> =
    entities.map { entity ->
        val progress = if (entity.state == OfflineAreaState.DOWNLOADING) progressByKey[AreaKey.of(entity)] else null
        OfflineAreaUi(entity, progress)
    }

/** Human-readable size, e.g. "3.4 MB" / "1.2 GB". Pure — no locale-sensitive rounding surprises expected in tests. */
fun formatBytes(bytes: Long): String {
    if (bytes < 1_000) return "$bytes B"
    val units = listOf("KB", "MB", "GB", "TB")
    var value = bytes.toDouble()
    var unitIndex = -1
    while (value >= 1_000 && unitIndex < units.lastIndex) {
        value /= 1_000
        unitIndex++
    }
    return "%.1f %s".format(value, units[unitIndex])
}
