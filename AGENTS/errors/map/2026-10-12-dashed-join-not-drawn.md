---
symptom: "dashed join not drawn: empty space where a long gap of a trip should be dashed; line-dasharray layer draws nothing, no error, queryRenderedFeatures still finds the feature"
domain: map
status: fixed
first_seen: 2026-10-12
last_seen: 2026-10-12
---
# A `line-dasharray` layer draws nothing (dashed join left as empty space)

## Symptom

Emulator check of the dashed joins (commit 9ac1d23, unreleased): a trip with a 96 s / ~750 m signal
outage showed empty space across the gap on the trip detail (smoothed on and off) and on the Map tab,
where 0.22.1 drew a solid join; the 27 s / 241 m join stayed correctly solid. No exception; logcat only
`Mbgl: Invalid geometry in line layer` once at recording start (a one-point stretch, unrelated).
Android Emulator, API 35 image, `swiftshader_indirect` GPU (`Google SwiftShader` GL translator),
MapLibre Native Android `android-sdk-opengl` 13.4.1.

## Location

- `app/src/main/kotlin/com/personaltrack/map/DashedJoinLayers.kt` (the twin layer of each track line
  layer, which carried a constant `lineDasharray`)
- `app/src/main/kotlin/com/personaltrack/map/TrackGeometry.kt` (`DashedJoins`, `tripFeaturesOf`)
- `app/src/main/kotlin/com/personaltrack/map/GradientTrackRenderer.kt` (SPEED and ALTITUDE pairs)
- `app/src/main/kotlin/com/personaltrack/map/DirectionRenderer.kt` (chevrons and flow on the trip
  source)

## Why it matters

The owner rule is "never empty space": a join hidden by the solid layer's filter and not drawn by its
twin turned every long gap back into the exact defect 0.21.0 had fixed. Nothing in the JVM tests or in
the logs could see it: the data and the filters were right, only the GPU output was empty.

## Attempts

- 2026-10-12, reading the code: layer order (twin added right after the solid layer, both on top or
  both below the first road line through `LayerAnchor`), shared source id, removal and re-add paths
  (`removeTripTrack`, `updateTrackLayer`, `GradientTrackRenderer.remove`), visibility and zoom range:
  all correct. The boolean property (`addBooleanProperty`) against `["==", ["get", "dashedJoin"],
  true]`: correct on paper.
- 2026-10-12, temporary on-device diagnostic in the trip detail (logcat, then reverted): the twin
  layer exists, `visible`, zoom range unbounded, filter `["==", ["get", "dashedJoin"], true]`, dash
  `[1.6, 1.4]`, width 4, opaque; the source holds 3 features `{false, true, false}`;
  `querySourceFeatures` finds 1 for `== true` and 2 for `== false`; `queryRenderedFeatures` reports
  the twin as rendering 1 feature. A plain debug line layer with the very same filter but no
  `lineDasharray` drew the join (magenta) at once. So data, filter and layer were right and only the
  dash pattern drew nothing. The direction "Animated" flow layer, also a constant `lineDasharray`,
  was not visible either on the same screen.
- 2026-10-12, later: established as emulator-only. Under `-gpu swiftshader_indirect` MapLibre
  draws no atlas-textured primitive: no `line-dasharray`, no symbol icon (the direction chevrons) and
  no text label (the base map has no street or place name at all). The same APK and user data, the
  emulator restarted with `-gpu swangle_indirect` (`GPU Identifier: ... ANGLE (Google, Vulkan 1.3.0
  (SwiftShader Device (Subzero)))`), draw the labels, the chevrons and the constant-dasharray
  direction flow on the trip detail (screens `runs/heatmap-flow/swangle-detail-*.png` of the emulator
  tooling). The dash-geometry fix stays: it is correct on every GPU and keeps the dashed joins
  checkable on any emulator.

## Fix

The dashes are real geometry instead of a GL dash pattern: `DashedJoins.dashesOf` cuts a dashed join
into a `MultiLineString` of dashes every 40 m on the ground (3/5 dash, 2/5 gap, first dash on the
first end and last dash on the other, at most 60 dashes, one dash for a join over no distance), used
by `tripFeaturesOf` and by the SPEED/ALTITUDE pair features; the twin layer keeps its filter and butt
caps but has no `lineDasharray`. The direction chevrons and flow filter the dashed joins out like the
solid line. Verified on the emulator (dashes on the trip detail smoothed on and off, zoomed on the
gap, Map tab traces, SPEED and ALTITUDE). Guarded by `DashedJoinsTest` (dash geometry, JSON boolean
flag, filter expressions).

## Recurrences

## Links

- ADR `AGENTS/adr/0006-record-everything-robust-smoothing.md` (addendum on dashed joins)
- `AGENTS/errors/recording/2026-10-12-empty-space-between-trace-parts.md` (the rule this defect broke)
- `TODO.md` §2 (the direction flow and chevrons, closed as emulator-only)
- `AGENTS/errors/tooling/2026-10-12-emulator-segfault-swiftshader-heatmap.md` (the same emulator GL
  path crashing the emulator)
- Lesson: never ship a MapLibre paint feature (`line-dasharray` here) checked only by
  `queryRenderedFeatures` or by JVM tests; look at the pixels on the emulator, started with
  `-gpu swangle_indirect`: `swiftshader_indirect` hides every dash, icon and label, so a missing one
  there proves nothing.
