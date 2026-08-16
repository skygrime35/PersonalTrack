package com.personaltrack.recording

import kotlinx.coroutines.Job

/**
 * Cross-component handle onto [RecordingService]'s own point-insert queue tail, mirroring
 * [RecordingState]'s pattern (a plain singleton rather than a bound service) so a caller outside the
 * service's lifecycle — [RecordingControllerImpl.stopInternal] — can wait out whatever insert is
 * still in flight before reading points back from the DB.
 *
 * [RecordingService.handleFix] already chains each insert onto the previous one via its own private
 * `pendingInsertJob` (ordering writes, and letting `cleanUpStationaryJitter` join the tail before its
 * own DELETE) — but that job was never visible OUTSIDE the service. `stopInternal` used to read
 * `tripDao.getPoints(trip.id)` for `finalizeTrip` with no such join at all: a fix still mid-insert
 * when Stop is pressed could land in the DB *after* the trip was already read/finalized/marked
 * COMPLETED — silently missing from `distanceMeters`/`endTs`, and, since `observeCompletedTrips()`
 * never re-emits again for a points-only change afterward, permanently missing from
 * `StatsViewModel`'s completed-trip cache too.
 *
 * [lastInsert] is `@Volatile` (written from the service's own dispatcher, read from the controller's)
 * and always safe to [Job.join]: `null` when no service has run in this process yet — cold start,
 * [RecordingControllerImpl.recoverOrphanTripIfAny]'s case, nothing in flight to wait for — and
 * joining an already-completed `Job` left over from an earlier fix/session is an immediate no-op
 * either way.
 */
internal object PendingWrites {
    @Volatile
    var lastInsert: Job? = null
}
