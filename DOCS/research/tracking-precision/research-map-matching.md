# Map matching for an offline, on-device GPS tracker — research report

> Agent research snapshot, 2026-09-09 -- not maintained documentation. Source for AGENTS/adr/0005-tracking-precision-pipeline.md; on divergence, the code and AGENTS/ win. See README.md in this folder for the synthesis.


Context: PersonalTrack (Kotlin/MapLibre Native, OpenFreeMap/OpenMapTiles vector tiles, MapLibre
OfflineManager for offline areas, zero network calls besides map tiles). Activities: walking,
cycling, car, hiking (including off-road).

## 1. How commercial apps get their apparent precision

- **Google Maps / Waze (driving, road-bound)**: HMM-based map matching (Newson & Krumm 2009,
  "Hidden Markov Map Matching Through Noise and Sparseness", Microsoft Research —
  https://www.microsoft.com/en-us/research/wp-content/uploads/2016/12/map-matching-ACM-GIS-camera-ready.pdf,
  https://dl.acm.org/doi/10.1145/1653771.1653818). Candidate road-segment projections per GPS
  fix, transition probabilities from great-circle vs. route-network distance, Viterbi decoding for
  the most likely path. Google's Roads API ("Snap to Roads") documents the same family of
  technique (https://developers.google.com/maps/documentation/roads/snap) plus interpolation to
  produce a route that visually hugs the road even between samples. This is **only valid when the
  underlying assumption "the device moved along a routable road" holds** — it is a road-network
  prior, not a positioning improvement.
- **Strava**: mixes clustering to reject bad fixes, "elevation correction" (replaces device
  altitude with a DEM-derived value), and segment-snapping — riding next to a defined Strava
  Segment can visibly pull the track onto the segment line
  (https://www.frugaltesting.com/blog/stravas-gps-data-processing-pipeline-and-performance-testing,
  forum reports of "snap to segment" behavior). This is explicitly road/segment-aware and known to
  distort off-segment routes.
- **Komoot**: no public technical detail found in this pass; product behavior (route suggestion
  hugging OSM ways) implies similar route/way-aware smoothing for its planned routes, less clear
  for recorded tracks.
- **When map matching hurts**: off-road hiking/bushwhacking, cutting a switchback, crossing a
  field, walking through a parking lot or building courtyard, any legitimate "shortcut" not in the
  graph, or a road that is missing/mistagged in OSM. In all these cases HMM map matching either
  (a) rubber-bands the point onto a nearby way that was never walked (position error), or (b)
  forces the route through the graph topology, inflating or deflating recorded distance by
  10–30%+ in bad cases (see straight-line-vs-topology error rates cited in general map-matching
  literature: https://en.wikipedia.org/wiki/Map_matching, and hiking-specific distance-discrepancy
  discussion at https://sectionhiker.com/distance-discrepancies-between-digital-mapping-tools-paper-maps-and-guidebooks/,
  https://pmags.com/gps-mileage-discrepancies). A free-form tracker recording hikes, off-piste
  cycling, or car parking maneuvers **cannot safely force-snap** every fix to the nearest way
  without a per-point confidence/veto mechanism.
- Verdict for this app: full hard map matching is appropriate **only for car mode on a
  reasonably complete road graph**, and even there must be gated by a "is this plausibly a road
  trip" heuristic (speed profile, GPS accuracy) with a fallback to raw fixes. It is actively wrong
  for hiking/off-road and risky for cycling on paths not in OSM.

## 2. On-device map matching feasibility (Android, offline, no server)

**Reading road geometry from tiles already cached by MapLibre:**
- MapLibre Android's offline mechanism stores an **MBTiles-shaped SQLite database** (tiles table:
  zoom/x/y/blob PBF, metadata table: bounds/minzoom/maxzoom/vector_layers) as its ambient/offline
  cache (https://maplibre.org/maplibre-native/android/api/-map-libre%20-native%20-android/org.maplibre.android.offline/-offline-manager/index.html,
  general MBTiles docs). The blobs are raw gzipped Mapbox Vector Tile (MVT/PBF) protobufs — the
  same format independent of MapLibre's renderer.
- Two ways to get road geometry out of that store:
  1. **`queryRenderedFeatures` / `querySourceFeatures`** on a live `MapLibreMap`/`VectorSource`
     instance (https://maplibre.org/maplibre-native/android/api/-map-libre%20-native%20-android/org.maplibre.android.maps/-map-libre-map/query-rendered-features.html,
     .../org.maplibre.android.style.sources/-vector-source/query-source-features.html). Returns
     GeoJSON-like features from the `transportation` source-layer already loaded/cached, without
     needing the map to be visible on screen. Straightforward but couples the matching code to a
     live map view/renderer instance and its currently-loaded tile set (viewport/zoom dependent —
     `querySourceFeatures` needs the source layer to have data loaded for the area, which for an
     offline region should be the case since it was downloaded).
  2. **Independent MVT parsing**: read the SQLite MBTiles file directly (it's just SQLite — fully
     accessible from Kotlin without MapLibre) and decode the PBF blobs with a standalone Java MVT
     library, e.g. `io.github.ci-cmg:mapbox-vector-tile` (fork of `wdtinc/mapbox-vector-tile`,
     Android API 15+, JTS-based — https://github.com/CI-CMG/mapbox-vector-tile,
     https://github.com/wdtinc/mapbox-vector-tile-java). This decouples matching from the
     renderer/lifecycle and is more testable, at the cost of writing tile→lat/lon un-projection
     and stitching geometry across tile boundaries yourself.
  - **Recommendation if pursuing this**: option 2 (direct SQLite + MVT decode) is architecturally
    cleaner given this project's "engines are pure/JVM-testable" convention
    (`recording/`, `stats/`, `data/gpx` in AGENTS.md) — a `MapMatchingEngine` that takes a list of
    tile blobs and fixes, testable under Robolectric/JUnit without a MapLibre GL context. Option 1
    is less code but ties the engine to Android GL lifecycle, which conflicts with that
    convention.

**Precision of the geometry**: see §5 — sub-meter quantization at z14, far below GPS noise. Not a
blocker.

**Existing libraries, offline feasibility on Android**:
| Library | Language | License | Offline on Android | Data needed | Notes |
|---|---|---|---|---|---|
| GraphHopper `map-matching` | Java | Apache 2.0 | Plausible (pure Java, "Android supports most of Java" per README) but **not officially supported/tested on Android**; last explicit Android note is stale (module merged into main monorepo, actively released — v10/v11 through Oct 2025) | Pre-built GraphHopper graph from an OSM `.pbf` extract for the region | https://github.com/graphhopper/graphhopper (map-matching folder), algorithm = Newson-Krumm HMM. Needs an import step (minutes for a region) producing a `graph-cache` dir; exact size not published but graphs are typically **larger than the source `.pbf`** (indices, CH shortcuts if enabled) — budget roughly 1.5–3x the extract size, plus you should build a *walk/bike-profile-only* graph (skip car-only tags) to shrink it, and disable Contraction Hierarchies (not needed for matching, only for routing speed) to save more. |
| Valhalla `Meili` | C++ | MIT | Feasible via NDK cross-compile ("Valhalla should allow for cross compilation... for offline portable devices" — https://valhalla.github.io/valhalla/meili/overview/) but **no ready Android binding**; would need JNI wrapper — real engineering effort | Valhalla's tiled hierarchical data (its own binary tile format, built from an OSM extract) | Best matcher technically (used in production, doc: https://towardsdatascience.com/map-matching-done-right-using-valhallas-meili-f635ebd17053/) but highest integration cost for this stack. |
| `barefoot` (BMW) | Java | Apache 2.0 | In principle (pure Java + PostGIS/Spark-oriented, but core matcher usable stand-alone) | Its own map-DB, normally backed by PostgreSQL/PostGIS — **not designed for embedded mobile use**, geared to server/Hadoop batch matching | https://github.com/bmwcarit/barefoot — heaviest of the three for a single-device app; would require ripping out the PostGIS dependency. Project has seen little recent activity. |
| Mapbox Android Map Matching API | — | proprietary/network | **No** — cloud API, violates the "no network calls besides map tiles" guardrail | n/a | Ruled out immediately by the project's absolute guardrail. |
| OSRM | C++ | BSD | Server-only design; embedding on Android not realistic without major surgery | Full OSRM graph | Ruled out as impractical for embedded use. |

**Realistic option**: GraphHopper `map-matching` (Java, no JNI, same JVM the app already runs on)
is the only one that's a plausible weekend-scale integration; Valhalla Meili is the "if we really
need best-in-class quality and can afford NDK work" option; barefoot and OSRM are not good fits.

**Storage footprint, concretely**: a French user's home region extract (Geofabrik department-level
`.osm.pbf`) runs ~**220–500 MB** (Centre 227 MB, Île-de-France 321 MB, Bretagne 308 MB,
Provence-Alpes-Côte-d'Azur 363 MB, Rhône-Alpes 494 MB — https://download.geofabrik.de/europe/france.html
and per-region pages). Full mainland France is 4.7 GB. A GraphHopper graph built from a
foot/bike-only-tag-filtered department extract should land in the same order of magnitude (a few
hundred MB) — **large relative to a single-user personal-tracking app**, and it duplicates data
already downloaded once as vector tiles for rendering. This is the central cost of any of these
libraries: you'd be shipping/downloading **a second, independent copy of the road network** just
for matching, on top of the MapLibre offline tiles already downloaded for display.

## 3. Lighter "route-aware" alternative: distance-to-nearest-way prior (no full HMM)

Instead of a full HMM/Viterbi matcher needing an external graph, use the **vector tiles you
already have** as a plausibility prior:
- For each recorded fix, query the cached `transportation` layer features within the offline
  region already downloaded (via `querySourceFeatures`/direct MVT decode, §2) restricted to a
  small radius (e.g. 30–50 m).
- If a way of a plausible class exists near the fix (e.g. `path`/`footway`/`track` for hiking,
  `residential`/`tertiary`/etc. for car), nudge the point toward the nearest point on that
  line **only within the existing GPS-accuracy budget** (e.g. never move a fix further than its
  reported horizontal accuracy, and never if the nearest way is a class implausible for the
  current activity — e.g. don't snap a hike fix onto a motorway).
- If no plausible way is nearby (open field, room, off-trail), **do nothing** — leave the raw
  (already Kalman/EMA-smoothed) fix alone.
- This requires no external graph, no routing engine, no topology/connectivity reasoning, just
  point-to-line-segment nearest-distance math against already-cached geometry — a few dozen lines
  of pure Kotlin, testable exactly like the existing `stats/` engines.
- **Cost/benefit vs. a plain Kalman filter**: a Kalman/complementary filter (which the app
  presumably already needs for basic fix smoothing) removes *noise* but cannot correct a
  systematically-biased fix (e.g. multipath bias next to a building) — a nearby-way prior *can*,
  cheaply, when a way exists. It adds no routing/graph cost and degrades gracefully to "do
  nothing" off-road, which is the right failure mode for a hiking tracker. This is the
  **recommended middle ground**: essentially Newson-Krumm's *emission probability* term alone
  (candidate proximity), without the *transition probability*/Viterbi path-forcing term that is
  what causes distance inflation/deflation and forced-onto-road artifacts in real map matching.

## 4. What other open-source trackers do

- **OpenTracks** (de.dennisguse, F-Droid/GitHub): no map matching / snap-to-road feature found;
  pure recorder + smoothing, matches this project's current apparent scope
  (https://github.com/OpenTracksApp/OpenTracks, https://f-droid.org/en/packages/de.dennisguse.opentracks/).
- **OsmAnd**: has an explicit **"Attach to the roads"** feature, but it is applied to **imported
  or selected tracks for navigation purposes** (turn-by-turn from a followed track), not silently
  during recording — default search radius 50 m, uses OsmAnd's own offline routing data
  (https://github.com/osmandapp/OsmAnd/issues/15443, https://osmand.net/docs/user/navigation/setup/gpx-navigation/).
  This is the closest prior art to "offline, on-device, uses already-downloaded offline map data"
  — but note OsmAnd ships its own dedicated offline routing/road datastore (`.obf` files), not
  MapLibre vector tiles, and the feature is opt-in / post-hoc, not real-time during recording.
- **Locus Map**: markets "snap to road network" for GPX tracks/routes (network matching against
  vector maps) as a route-planning aid, again not described as an always-on recording-time
  correction (https://help.locusmap.eu/topic/snap-gpx-to-road-network). Also documents GPS
  accuracy-based point filtering during recording (drop fixes worse than N meters) — a much
  cheaper first-line defense worth adopting regardless of map matching.
- **GPSLogger**: no map-matching feature found; pure logger.
- **Takeaway**: no mainstream FOSS tracker does *silent, real-time, recording-time* map matching.
  The prior art (OsmAnd, Locus) treats it as an **opt-in, post-recording, navigation-oriented**
  transform — never an invisible default — precisely because of the off-road distortion risk in
  §1. This supports gating any matching behind explicit user opt-in and/or per-activity-type
  toggles rather than applying it unconditionally.

## 5. Vector-tile precision math

MVT geometries are integers in a local tile grid, `extent` = 4096 units per side (Mapbox Vector
Tile spec — https://github.com/mapbox/vector-tile-spec/blob/master/2.1/README.md). Web Mercator
tile side length at zoom *z* (equator/projected meters, Earth circumference C = 40,075,016.686 m):

```
tile_side(z) = C / 2^z
```

At **z = 14**: `40,075,016.686 / 16,384 ≈ 2,446.0 m` per tile side (in projected meters, which
equal true ground meters at the equator). Web Mercator is conformal, so at latitude φ the local
ground-distance scale factor is `cos(φ)` in both x and y:

```
ground_tile_side(z, φ) = tile_side(z) · cos(φ)
```

At **φ = 45°** (`cos 45° ≈ 0.7071`): `2,446.0 × 0.7071 ≈ 1,729.7 m` ground per tile side at z14.

**Quantization step** (one MVT integer unit on the ground) = `ground_tile_side / 4096`:

```
1,729.7 / 4096 ≈ 0.422 m  ≈ 42 cm   at z14, 45° latitude
```

At **z = 16** (only reachable via client-side overzoom of z14 tiles — no extra precision, the
underlying geometry is frozen at its native generation zoom) the *rendered* resolution improves
visually but the *stored* geometry precision is unchanged (still quantized at whatever zoom the
tile was generated for).

**OpenFreeMap serves standard OpenMapTiles-schema tiles generated by Planetiler; max native
zoom is 14** for the full OpenMapTiles layer set (https://openfreemap.org/, planet TileJSON at
`https://tiles.openfreemap.org/planet/latest` — confirmed the endpoint and weekly Planetiler
rebuild, standard OpenMapTiles maxzoom=14 default was not independently re-verified via TileJSON
fetch in this pass and should be spot-checked against the live TileJSON `maxzoom` field before
relying on it, but it is the well-established default for this schema/toolchain). Road/path
features in the `transportation` layer become progressively more detailed and complete up to
z12–14 (`minor` roads, `track`, `path`, `footway`, `steps` typically only appear from z12–14
onward per the OpenMapTiles schema docs — https://openmaptiles.org/schema/ — exact per-class
minzoom SQL not independently re-verified in this pass, transportation.yaml documents classes but
defers zoom thresholds to `layers/transportation/mapping.yaml`/SQL not fetched here).

**Conclusion**: ~0.4 m quantization error at z14/45° latitude is **an order of magnitude below**
smartphone GPS noise (typically 3–5 m open-sky, 10–50 m in urban canyon —
https://logistimatics.com/blogs/guides/accuracy-of-gps-tracking-devices,
https://archive.gps.gov/systems/gps/performance/accuracy/). Vector-tile geometry precision is
**not a limiting factor** for either full map matching or the lighter nearest-way-prior approach.
The real limitation is **completeness/currentness of OSM road/path tagging** for the user's actual
hiking areas, not geometric precision.

## Verdict and ranked recommendations

**Overall**: full HMM map matching (GraphHopper/Valhalla-class) is **not worth it** for this app
as a default behavior — it duplicates ~200–500+ MB of road-network data already implicit in the
downloaded vector tiles, adds a real integration/maintenance burden (external graph builder,
region-extract download-and-refresh pipeline, JVM or JNI engine), and is actively harmful for the
off-road hiking use case that's explicitly in scope. It would only pay for itself for **car mode**
on a well-mapped road network, and even there the gain over a good Kalman/accuracy-gated filter is
marginal for a personal single-user tracker (no one is auditing this data against a leaderboard).

1. **[Recommended, low complexity, low risk] Nearest-way plausibility prior** (§3): reuse already
   cached `transportation` layer features via `querySourceFeatures` or direct MVT decode of the
   MapLibre offline MBTiles; nudge fixes toward a nearby way of a class plausible for the current
   activity, bounded by reported GPS accuracy; no-op when nothing plausible is nearby. Zero extra
   storage (uses tiles already downloaded for display), pure/testable engine consistent with
   existing `recording/`/`stats/` conventions, degrades safely off-road. Main risk: implausible
   snaps near class-mismatched ways (mitigate with an activity-type→allowed-class allowlist) and
   keeping it **off by default for off-road-heavy activities** (hiking) or gated behind a
   user-visible toggle, per §4's finding that no FOSS tracker applies this silently.
2. **[Optional, low complexity] GPS-accuracy-based point filtering** during recording (drop/flag
   fixes above an accuracy threshold, as Locus Map does) — cheaper and lower-risk than any map
   matching, likely a bigger real-world precision win than snapping for a well-implemented
   filter/Kalman stage if not already present.
3. **[Not recommended as a default] Full GraphHopper HMM map matching for car trips only**, opt-in,
   with an on-demand-downloaded regional graph (reuse the same "offline area" concept the app
   already has, but as a distinct explicit download, clearly sized to the user before download
   given the ~1.5–3x multiplier over the already-large Geofabrik extracts). Only worth building if
   user feedback specifically flags car-trip road identification/street-name display as a felt
   gap — not for raw distance/precision, where the gain over the app's own GPS + prior-based
   correction is small relative to the integration and storage cost.
4. **[Rejected] Valhalla Meili / barefoot / OSRM**: rejected outright — NDK/JNI or PostGIS/server
   architecture mismatch this project's pure-Kotlin/JVM, single-module, on-device conventions.
5. **[Rejected] Any cloud map-matching API** (Google Roads, Mapbox Map Matching): violates the
   project's absolute "no network calls besides map tiles" guardrail — not viable regardless of
   quality.

## Open items / things to verify before implementing option 1 or 3

- Confirm OpenFreeMap's live TileJSON `maxzoom` (fetch `https://tiles.openfreemap.org/planet/latest`
  directly) rather than relying on the OpenMapTiles/Planetiler default assumed here.
- Confirm exact per-class minzoom for `path`/`footway`/`track` in the schema actually served
  (`layers/transportation/mapping.yaml` or the compiled SQL, not just `transportation.yaml`) to
  know at which zoom hiking paths become queryable at all — if they only appear at z14 and the
  offline region was only downloaded to a lower max zoom, the nearest-way prior would silently
  have no data for trails.
- Decide the offline-region max download zoom needed to guarantee `path`/`footway` presence for
  hiking use (likely z14, i.e. request offline regions download at least through z14 if this
  feature ships).

## Sources

- Newson & Krumm 2009 (HMM map matching): https://www.microsoft.com/en-us/research/wp-content/uploads/2016/12/map-matching-ACM-GIS-camera-ready.pdf, https://dl.acm.org/doi/10.1145/1653771.1653818
- Google Roads API / Snap to Roads: https://developers.google.com/maps/documentation/roads/snap
- Strava GPS pipeline: https://www.frugaltesting.com/blog/stravas-gps-data-processing-pipeline-and-performance-testing
- Map matching (general/off-road distance issues): https://en.wikipedia.org/wiki/Map_matching, https://sectionhiker.com/distance-discrepancies-between-digital-mapping-tools-paper-maps-and-guidebooks/, https://pmags.com/gps-mileage-discrepancies
- GraphHopper map-matching: https://github.com/graphhopper/graphhopper (map-matching module), https://github.com/graphhopper/map-matching/blob/master/README.md
- Valhalla Meili: https://valhalla.github.io/valhalla/meili/overview/, https://towardsdatascience.com/map-matching-done-right-using-valhallas-meili-f635ebd17053/
- barefoot (BMW): https://github.com/bmwcarit/barefoot
- MapLibre Android query APIs: https://maplibre.org/maplibre-native/android/api/-map-libre%20-native%20-android/org.maplibre.android.maps/-map-libre-map/query-rendered-features.html, .../org.maplibre.android.style.sources/-vector-source/query-source-features.html
- MapLibre offline manager / MBTiles: https://maplibre.org/maplibre-native/android/api/-map-libre%20-native%20-android/org.maplibre.android.offline/-offline-manager/index.html
- Standalone MVT decoding: https://github.com/CI-CMG/mapbox-vector-tile, https://github.com/wdtinc/mapbox-vector-tile-java
- OpenMapTiles schema: https://openmaptiles.org/schema/, https://docs.maptiler.com/schema/omt-planet/, https://github.com/openmaptiles/openmaptiles/blob/master/layers/transportation/transportation.yaml
- OpenFreeMap: https://openfreemap.org/, https://openfreemap.org/quick_start/, https://github.com/hyperknot/openfreemap
- MVT spec (extent 4096): https://github.com/mapbox/vector-tile-spec/blob/master/2.1/README.md
- GPS accuracy: https://logistimatics.com/blogs/guides/accuracy-of-gps-tracking-devices, https://archive.gps.gov/systems/gps/performance/accuracy/
- OsmAnd "Attach to the roads": https://github.com/osmandapp/OsmAnd/issues/15443, https://osmand.net/docs/user/navigation/setup/gpx-navigation/
- Locus Map snap to road: https://help.locusmap.eu/topic/snap-gpx-to-road-network
- OpenTracks: https://github.com/OpenTracksApp/OpenTracks
- Geofabrik France extracts: https://download.geofabrik.de/europe/france.html
