package com.personaltrack.ui.terrain3d

import org.junit.Assert.assertEquals
import org.junit.Test

/** Exercises the pure request classifier gating the terrain-3D WebView's network access. */
class TerrainRequestRouterTest {
    @Test
    fun `a valid DEM tile URL resolves to its exact z x y`() {
        val route = TerrainRequestRouter.route("https://s3.amazonaws.com/elevation-tiles-prod/terrarium/9/267/178.png")

        assertEquals(TerrainRoute.DemTile(9, 267, 178), route)
    }

    @Test
    fun `non-numeric DEM coordinates are blocked`() {
        val route = TerrainRequestRouter.route("https://s3.amazonaws.com/elevation-tiles-prod/terrarium/9/abc/178.png")

        assertEquals(TerrainRoute.Block, route)
    }

    @Test
    fun `negative DEM coordinates are blocked`() {
        val route = TerrainRequestRouter.route("https://s3.amazonaws.com/elevation-tiles-prod/terrarium/9/-1/178.png")

        assertEquals(TerrainRoute.Block, route)
    }

    @Test
    fun `a DEM x coordinate outside 2 pow z is blocked`() {
        // z=1 -> valid x/y range is 0..1
        val route = TerrainRequestRouter.route("https://s3.amazonaws.com/elevation-tiles-prod/terrarium/1/2/0.png")

        assertEquals(TerrainRoute.Block, route)
    }

    @Test
    fun `a DEM zoom outside the supported range is blocked`() {
        val route = TerrainRequestRouter.route("https://s3.amazonaws.com/elevation-tiles-prod/terrarium/23/0/0.png")

        assertEquals(TerrainRoute.Block, route)
    }

    @Test
    fun `tiles openfreemap org is allowed`() {
        val route = TerrainRequestRouter.route("https://tiles.openfreemap.org/styles/liberty/style.json")

        assertEquals(TerrainRoute.AllowNetwork, route)
    }

    @Test
    fun `glyphs openfreemap org does not resolve so it only reaches the generic residual allow-list`() {
        // glyphs.openfreemap.org returns no DNS record in production (verified live) — real glyph
        // requests are served from tiles.openfreemap.org/fonts/... instead, see the next test.
        // This case is kept only to document that a request to that dead host would still fall
        // through the generic ".openfreemap.org" suffix match to AllowNetwork, same as before;
        // it is not a path anything in this screen actually exercises.
        val route = TerrainRequestRouter.route("https://glyphs.openfreemap.org/font/0-255.pbf")

        assertEquals(TerrainRoute.AllowNetwork, route)
    }

    @Test
    fun `a glyph pbf under tiles openfreemap org fonts resolves to its fontstack and range`() {
        val route = TerrainRequestRouter.route("https://tiles.openfreemap.org/fonts/Noto%20Sans%20Regular/0-255.pbf")

        assertEquals(TerrainRoute.Glyph("Noto Sans Regular", "0-255"), route)
    }

    @Test
    fun `a glyph path with a malformed range is blocked`() {
        val route = TerrainRequestRouter.route("https://tiles.openfreemap.org/fonts/Noto%20Sans%20Regular/not-a-range.pbf")

        assertEquals(TerrainRoute.Block, route)
    }

    @Test
    fun `a glyph path with an extra segment is blocked`() {
        val route = TerrainRequestRouter.route("https://tiles.openfreemap.org/fonts/Noto/Sans/0-255.pbf")

        assertEquals(TerrainRoute.Block, route)
    }

    @Test
    fun `style json for the liberty theme resolves`() {
        val route = TerrainRequestRouter.route("https://tiles.openfreemap.org/styles/liberty")

        assertEquals(TerrainRoute.StyleJson("liberty"), route)
    }

    @Test
    fun `style json for the dark theme resolves`() {
        val route = TerrainRequestRouter.route("https://tiles.openfreemap.org/styles/dark")

        assertEquals(TerrainRoute.StyleJson("dark"), route)
    }

    @Test
    fun `an unknown style name is allowed to the network but not classified for local caching`() {
        val route = TerrainRequestRouter.route("https://tiles.openfreemap.org/styles/foo")

        assertEquals(TerrainRoute.AllowNetwork, route)
    }

    @Test
    fun `the planet tilejson resolves`() {
        val route = TerrainRequestRouter.route("https://tiles.openfreemap.org/planet")

        assertEquals(TerrainRoute.TileJson, route)
    }

    @Test
    fun `a vector tile behind the volatile planet snapshot segment resolves to its exact z x y`() {
        val route = TerrainRequestRouter.route("https://tiles.openfreemap.org/planet/20260802_080001_pt/9/267/178.pbf")

        assertEquals(TerrainRoute.VectorTile(9, 267, 178), route)
    }

    @Test
    fun `a vector tile zoom outside the supported range is allowed to the network but not cached`() {
        val route = TerrainRequestRouter.route("https://tiles.openfreemap.org/planet/20260802_080001_pt/23/0/0.pbf")

        assertEquals(TerrainRoute.AllowNetwork, route)
    }

    @Test
    fun `a vector tile x y outside 2 pow z is allowed to the network but not cached`() {
        // z=1 -> valid x/y range is 0..1
        val route = TerrainRequestRouter.route("https://tiles.openfreemap.org/planet/20260802_080001_pt/1/2/0.pbf")

        assertEquals(TerrainRoute.AllowNetwork, route)
    }

    @Test
    fun `a planet path without the pbf extension is allowed to the network but not cached`() {
        val route = TerrainRequestRouter.route("https://tiles.openfreemap.org/planet/20260802_080001_pt/9/267/178.json")

        assertEquals(TerrainRoute.AllowNetwork, route)
    }

    @Test
    fun `sprite json resolves with the full path as its opaque key`() {
        val route = TerrainRequestRouter.route("https://tiles.openfreemap.org/sprites/ofm_f384/ofm.json")

        assertEquals(TerrainRoute.Sprite("/sprites/ofm_f384/ofm.json"), route)
    }

    @Test
    fun `sprite png resolves`() {
        val route = TerrainRequestRouter.route("https://tiles.openfreemap.org/sprites/ofm_f384/ofm.png")

        assertEquals(TerrainRoute.Sprite("/sprites/ofm_f384/ofm.png"), route)
    }

    @Test
    fun `sprite 2x json resolves`() {
        val route = TerrainRequestRouter.route("https://tiles.openfreemap.org/sprites/ofm_f384/ofm@2x.json")

        assertEquals(TerrainRoute.Sprite("/sprites/ofm_f384/ofm@2x.json"), route)
    }

    @Test
    fun `sprite 2x png resolves`() {
        val route = TerrainRequestRouter.route("https://tiles.openfreemap.org/sprites/ofm_f384/ofm@2x.png")

        assertEquals(TerrainRoute.Sprite("/sprites/ofm_f384/ofm@2x.png"), route)
    }

    @Test
    fun `a lookalike host that merely starts with tiles openfreemap org is blocked`() {
        val route = TerrainRequestRouter.route("https://tiles.openfreemap.org.attacker.com/planet/20260802_080001_pt/9/267/178.pbf")

        assertEquals(TerrainRoute.Block, route)
    }

    @Test
    fun `a lookalike host that merely ends with the openfreemap name is blocked`() {
        val route = TerrainRequestRouter.route("https://evil-openfreemap.org.attacker.com/style.json")

        assertEquals(TerrainRoute.Block, route)
    }

    @Test
    fun `a lookalike host with openfreemap org as a subdomain of an attacker domain is blocked`() {
        val route = TerrainRequestRouter.route("https://openfreemap.org.evil.com/style.json")

        assertEquals(TerrainRoute.Block, route)
    }

    @Test
    fun `a different s3 bucket is blocked`() {
        val route = TerrainRequestRouter.route("https://s3.amazonaws.com/autre-bucket/terrarium/9/267/178.png")

        assertEquals(TerrainRoute.Block, route)
    }

    @Test
    fun `an unrelated host is blocked`() {
        val route = TerrainRequestRouter.route("https://example.com/")

        assertEquals(TerrainRoute.Block, route)
    }

    @Test
    fun `a malformed URL is blocked`() {
        val route = TerrainRequestRouter.route("not a url at all ::")

        assertEquals(TerrainRoute.Block, route)
    }

    @Test
    fun `bundled assets resolve to Asset`() {
        val route = TerrainRequestRouter.route("https://appassets.androidplatform.net/assets/maplibre-gl.js")

        assertEquals(TerrainRoute.Asset, route)
    }

    @Test
    fun `the track geojson endpoint resolves to TrackData`() {
        val route = TerrainRequestRouter.route("https://appassets.androidplatform.net/data/track.geojson")

        assertEquals(TerrainRoute.TrackData, route)
    }

    @Test
    fun `an unrecognized path on the asset host is blocked`() {
        val route = TerrainRequestRouter.route("https://appassets.androidplatform.net/data/other.json")

        assertEquals(TerrainRoute.Block, route)
    }

    @Test
    fun `the chunk manifest endpoint resolves to ChunkManifest`() {
        val route = TerrainRequestRouter.route("https://appassets.androidplatform.net/data/chunks.geojson")

        assertEquals(TerrainRoute.ChunkManifest, route)
    }

    @Test
    fun `a near-miss chunk manifest path is blocked`() {
        val route = TerrainRequestRouter.route("https://appassets.androidplatform.net/data/chunks.json")

        assertEquals(TerrainRoute.Block, route)
    }

    @Test
    fun `plain http toward openfreemap is blocked because only https is trusted`() {
        val route = TerrainRequestRouter.route("http://tiles.openfreemap.org/styles/liberty/style.json")

        assertEquals(TerrainRoute.Block, route)
    }
}
