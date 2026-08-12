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
    fun `glyphs openfreemap org is allowed`() {
        val route = TerrainRequestRouter.route("https://glyphs.openfreemap.org/font/0-255.pbf")

        assertEquals(TerrainRoute.AllowNetwork, route)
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
    fun `plain http toward openfreemap is blocked because only https is trusted`() {
        val route = TerrainRequestRouter.route("http://tiles.openfreemap.org/styles/liberty/style.json")

        assertEquals(TerrainRoute.Block, route)
    }
}
