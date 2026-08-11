# ADR 0001 — Offline maps: MapLibre OfflineManager + OpenFreeMap, not PMTiles

Date: 2026-08-11 · Status: accepted

## Context

The spec requires fully offline maps downloaded in-app (packs and custom framed areas).
Two candidate mechanisms: local PMTiles files (supported by MapLibre Android ≥ 11.8) fed
by Protomaps extracts, or MapLibre's built-in `OfflineManager` region downloads fed by a
public vector-tile endpoint.

## Decision

`OfflineManager` + OpenFreeMap (`https://tiles.openfreemap.org/styles/liberty` light,
`.../dark` dark). Packs and custom bboxes use the same `OfflineTilePyramidRegionDefinition`
mechanism; glyphs and sprites are captured automatically inside each region.

## Rationale

Protomaps offers no server-side bbox-extract API: client-side extraction means porting
the pmtiles directory/Hilbert/zstd algorithm to Kotlin, or running a companion backend on
the VPS — both violate the project's zero-maintenance, zero-backend principle.
OpenFreeMap allows unlimited keyless public use (MIT infra, ODbL data, OSM attribution
mandatory). Trade-off accepted: area downloads depend on OpenFreeMap availability at
download time only; display afterwards is fully local.

## Consequences

- Tile count capped: refuse above 150 000 tiles per area, SDK limit raised to 200 000.
- `pmtiles://` and `OfflineManager` must never be mixed for the same source.
- If OpenFreeMap ever gates access, the fallback is self-hosting their published
  full-planet exports, or revisiting PMTiles with a small extract service.
