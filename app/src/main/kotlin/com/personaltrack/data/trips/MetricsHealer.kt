package com.personaltrack.data.trips

import com.personaltrack.data.db.TripDao
import com.personaltrack.data.settings.SettingsRepository
import kotlinx.coroutines.flow.first

/**
 * One-shot data migration: re-recomputes every COMPLETED trip's stored distance/moving time via
 * [TripMetrics.recomputeTripMetrics], now that it (along with [TripFinalizer] and
 * [com.personaltrack.recording.TrackPointProcessor]) applies [com.personaltrack.core.Geo]'s
 * plausibility gate to every summed pair. A device that recorded or imported trips before that gate
 * existed can have a corrupted `distanceMeters` sitting in the database — a single corrupted point
 * (bad GPS fix, bad GPX import) silently inflated a trip's stored total by thousands of km, which
 * then propagated into records like "biggest day" (real bug, seen on real device data). Recomputing
 * from the same, already-persisted points (now guarded) fixes it in place, with no schema migration
 * and no change to the points themselves.
 *
 * Gated by [SettingsRepository.metricsHealVersion] so it only runs once per [CURRENT_HEAL_VERSION]:
 * a stored version `>=` the current one means this device already healed to at least this point, so
 * [healIfNeeded] no-ops. Bump [CURRENT_HEAL_VERSION] — never poke the stored value directly — the
 * next time the recompute rule changes in a way existing devices need corrected again; the `>=`
 * comparison (not `==`) means every device below the new version re-heals exactly once, and a device
 * already past it (e.g. a reverted bump) never redundantly re-runs a now-stale pass.
 *
 * 0.21 changed what the recompute measures (the smoothed geometry,
 * [com.personaltrack.stats.smoothing.SmoothedTotals]) and deliberately did **not** bump the version:
 * that would silently rewrite the distance and moving time of every trip on the device. A trip keeps
 * the figures it was stored with until an operation (split, crop, merge) recomputes it (ADR 0006).
 * Only a device that has not run version 1 yet heals with the new definition, and a fresh install
 * runs it on its empty database at first launch.
 */
object MetricsHealer {
    const val CURRENT_HEAL_VERSION = 1

    suspend fun healIfNeeded(
        tripDao: TripDao,
        settings: SettingsRepository,
    ) {
        val storedVersion = settings.metricsHealVersion.first()
        if (storedVersion >= CURRENT_HEAL_VERSION) return
        tripDao.getCompletedTrips().forEach { trip -> TripMetrics.recomputeTripMetrics(tripDao, trip.id) }
        settings.setMetricsHealVersion(CURRENT_HEAL_VERSION)
    }
}
