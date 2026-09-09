# Tracking precision — synthesis of the six research reports (2026-09-09)

> Agent research snapshot, 2026-09-09 -- not maintained documentation. Source for AGENTS/adr/0005-tracking-precision-pipeline.md; on divergence, the code and AGENTS/ win. See README.md in this folder for the synthesis.


Sources: research-android-apis.md, research-filtering.md, research-elevation.md,
research-sensor-fusion.md, research-map-matching.md, research-reference-apps.md (same folder).

## Current pipeline (verified in code)
- FusedLocationProviderClient, PRIORITY_HIGH_ACCURACY, interval = user setting 3/7/12 s (default 7 s),
  minUpdateInterval = interval (0 in "ultra"), no batching. RecordingService.kt:245-253.
- Filters: accuracy ceiling 50/35/20 m (ultra 30/25/15), warm-up 25 m / 30 s, implied speed cap,
  anchored min displacement max(6 m, 0.7*acc). TrackPointProcessor.kt.
- Auto-pause: drift radius 15 m adaptive + Doppler speed median. AutoPauseDetector.kt.
- Altitude: raw Location.altitude (WGS84 ellipsoid), ascent/descent with 3 m anchor hysteresis
  (TripSummary.kt:36). No geoid, no DEM, no barometer, no vertical-accuracy weighting.
- No Kalman, no IMU, no GnssStatus, timestamps from Location.time (wall clock).

## Physical ceiling (no network corrections allowed)
Standalone GNSS on a phone: 2-5 m open sky (dual-frequency L5 phones: 1-3 m), 10-50 m urban canyon.
Nothing in the app can beat the chipset's own fix; the app can only (a) not degrade it (sampling
rate, provider), (b) reject bad fixes better, (c) smooth/aggregate smarter, (d) fix altitude bias.
Google Maps/Waze "precision" is road snapping (map matching), not positioning; Strava applies
smoothing + elevation basemap. Both are matchable offline.

## Ranked plan
Phase 1 — sampling and provider (biggest lever, low risk)
 1. Record at 1 Hz always (interval setting becomes a storage/display density choice, not a GNSS
    rate). 7 s default currently throws away 6/7 of the chip's fixes; every filter downstream
    (speed, outliers, Kalman) needs 1 Hz to work. Unanimous across reports and OSS loggers.
 2. Keep FLP (free 3D-mapping-aided corrections for pedestrians in cities, on-device) but tag each
    fix's provider; add GnssStatus.Callback quality score (usedInFix count, mean Cn0) as an extra
    gate in urban canyon/forest. Optional expert toggle: raw LocationManager.GPS_PROVIDER.
 3. Use elapsedRealtimeNanos for gaps/speeds (monotonic), keep Location.time for storage.
 4. Verify Precise (not Approximate) location granted (Android 12+ toggle) and warn.

Phase 2 — filtering (precision of the trace and distance)
 5. Distance = blend of Doppler speed integration (speed*dt with speedAccuracy) and anchored
    position distance. Removes noise random walk; Garmin/Strava-class distance.
 6. Bearing-consistency gate + Mahalanobis innovation gate replacing the flat speed cap.
 7. Online 2D constant-velocity Kalman (position+velocity, accuracy-driven R, reinit after 15 s
    gap) feeding the live HUD/map only; raw fixes stay authoritative in Room.
 8. Finalization-time forward-backward (RTS) smoother producing a derived "smoothed" track used
    for display/export/stats; raw kept. Never Douglas-Peucker before distance.
 9. Accelerometer-variance stillness (ZUPT) reinforcing auto-pause and the display gate, walking
    and hiking especially (GPS speed is least reliable below 1 m/s).

Phase 3 — altitude (largest visible error today)
 10. Geoid correction ellipsoid -> MSL (~ +45-50 m bias in France today). Bundled EGM96 regional
     grid, bilinear; opportunistic Android 14 MSL API as cross-check only.
 11. DEM correction from already-downloaded Terrarium tiles (bilinear), guarded against bridges
     and canopy by a disagreement threshold; fallback to geoid-corrected GPS outside coverage.
 12. Barometer (TYPE_PRESSURE) relative altitude, OpenTracks pattern (5 s, alpha 0.3, 3 m clamped
     hysteresis), slowly re-anchored to DEM/GPS; drives ascent/descent shape when present.
 13. Ascent/descent: source-dependent hysteresis (2 m barometer/DEM, 8-10 m raw GPS) plus 3-point
     smoothing, weighted by verticalAccuracyMeters.

Phase 4 — optional / explicitly rejected
 - Activity Recognition (on-device, new permission) to pick filter params per activity: optional.
 - Road/path plausibility prior from offline vector tiles (transportation layer): optional, opt-in
   post-recording transform only; full HMM map matching rejected (200-500 MB graphs, hurts
   off-road).
 - Raw-measurement PPP/RTK, vehicle inertial dead reckoning, PDR for cars: rejected.
 - "Force full GNSS measurements" (developer option) cannot be set by the app; document it as a
   user tip for max precision.
