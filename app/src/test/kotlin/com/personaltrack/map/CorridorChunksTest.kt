package com.personaltrack.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CorridorChunksTest {
    // --- chunksForPoint ---

    @Test
    fun `chunksForPoint at the center of a chunk with a small radius returns exactly one chunk`() {
        // A tiny radius well inside a single chunk's extent should never spill into a neighbor.
        val gridZ = 13
        val chunkBounds = TileMath.tileBounds(gridZ, x = 4200L, y = 2900L)
        val centerLat = (chunkBounds.minLat + chunkBounds.maxLat) / 2.0
        val centerLon = (chunkBounds.minLon + chunkBounds.maxLon) / 2.0

        val chunks = CorridorChunks.chunksForPoint(centerLat, centerLon, gridZ, radiusMeters = 10.0)

        assertEquals(setOf(Triple(gridZ, 4200L, 2900L)), chunks)
    }

    @Test
    fun `chunksForPoint straddling a grid boundary returns both neighboring chunks`() {
        // Place the point exactly on the shared edge between chunk (x, y) and (x+1, y), with a
        // radius large enough to poke a little into each side.
        val gridZ = 13
        val x = 4200L
        val y = 2900L
        val boundsA = TileMath.tileBounds(gridZ, x, y)
        val boundsB = TileMath.tileBounds(gridZ, x + 1, y)
        // Shared edge longitude between the two tiles, mid-height of the tile. tileBounds is
        // half-open (A's maxLon sits one epsilon inside the true edge), so the true edge is B's
        // minLon and A's maxLon is epsilon-close to it.
        val edgeLon = boundsB.minLon
        assertEquals(edgeLon, boundsA.maxLon, 1e-8)
        val lat = (boundsA.minLat + boundsA.maxLat) / 2.0

        val chunks = CorridorChunks.chunksForPoint(lat, edgeLon, gridZ, radiusMeters = 50.0)

        assertTrue(chunks.contains(Triple(gridZ, x, y)))
        assertTrue(chunks.contains(Triple(gridZ, x + 1, y)))
    }

    @Test
    fun `chunksForPoint with a large radius covers multiple chunks in both dimensions`() {
        val gridZ = 14
        // Radius much larger than a single z14 chunk's side (~1.7km at lat 45) forces a multi-chunk
        // square: expect more than one distinct x and more than one distinct y value.
        val chunks = CorridorChunks.chunksForPoint(lat = 45.0, lon = 5.0, gridZ = gridZ, radiusMeters = 5_000.0)

        val distinctX = chunks.map { it.second }.toSet()
        val distinctY = chunks.map { it.third }.toSet()
        assertTrue("expected multiple x columns, got $distinctX", distinctX.size > 1)
        assertTrue("expected multiple y rows, got $distinctY", distinctY.size > 1)
        assertTrue(chunks.all { it.first == gridZ })
    }

    @Test
    fun `chunksForPoint at high latitude still returns a well-formed non-empty set (cos(lat) effect)`() {
        // Near the poles cos(lat) shrinks, widening the longitude padding a lot for the same
        // radiusMeters -- must still resolve to a valid, non-empty, non-crashing chunk set.
        val gridZ = 10
        val chunks = CorridorChunks.chunksForPoint(lat = 78.0, lon = 15.0, gridZ = gridZ, radiusMeters = 1_000.0)

        assertTrue(chunks.isNotEmpty())
        assertTrue(chunks.all { it.first == gridZ })
        val maxCoord = 1L shl gridZ
        assertTrue(chunks.all { it.second in 0 until maxCoord && it.third in 0 until maxCoord })
    }

    // --- chunk key stability ---

    @Test
    fun `chunksForPoint is deterministic across repeated calls with the same inputs`() {
        val a = CorridorChunks.chunksForPoint(48.85, 2.35, gridZ = 13, radiusMeters = 1_000.0)
        val b = CorridorChunks.chunksForPoint(48.85, 2.35, gridZ = 13, radiusMeters = 1_000.0)
        assertEquals(a, b)
    }

    // --- chunksForTrip ---

    @Test
    fun `chunksForTrip of two nearby points deduplicates into a union`() {
        val gridZ = 13
        val chunkBounds = TileMath.tileBounds(gridZ, x = 4200L, y = 2900L)
        val centerLat = (chunkBounds.minLat + chunkBounds.maxLat) / 2.0
        val centerLon = (chunkBounds.minLon + chunkBounds.maxLon) / 2.0
        // A second point a few meters away from the first, still well inside the same chunk.
        val nearbyLat = centerLat + 0.0001

        val singlePoint = CorridorChunks.chunksForPoint(centerLat, centerLon, gridZ, radiusMeters = 10.0)
        val trip =
            CorridorChunks.chunksForTrip(
                points = listOf(centerLat to centerLon, nearbyLat to centerLon),
                gridZ = gridZ,
                radiusMeters = 10.0,
            )

        // Union of two point sets covering the same chunk must equal (or extend) the single-point set,
        // and must equal the direct union computed manually.
        val manualUnion = singlePoint + CorridorChunks.chunksForPoint(nearbyLat, centerLon, gridZ, radiusMeters = 10.0)
        assertEquals(manualUnion, trip)
    }

    @Test
    fun `chunksForTrip of an empty point list is an empty set`() {
        val chunks = CorridorChunks.chunksForTrip(points = emptyList(), gridZ = 13, radiusMeters = 1_000.0)
        assertTrue(chunks.isEmpty())
    }

    // --- antimeridian: documented degraded behavior, locked, not "fixed" ---

    @Test
    fun `chunksForPoint near the antimeridian does not throw and returns a stable degraded result`() {
        val gridZ = 12
        // 179.999 + a radius pushes the bbox's maxLon past 180, which TileMath does not unwrap.
        val chunks = CorridorChunks.chunksForPoint(lat = 10.0, lon = 179.999, gridZ = gridZ, radiusMeters = 2_000.0)

        // Must not throw, and must be deterministic -- whatever silently-incomplete result comes
        // out, repeated calls must agree so this behavior is locked, not merely "didn't crash once".
        val repeat = CorridorChunks.chunksForPoint(lat = 10.0, lon = 179.999, gridZ = gridZ, radiusMeters = 2_000.0)
        assertEquals(chunks, repeat)
        assertTrue(chunks.all { it.first == gridZ })
    }
}
