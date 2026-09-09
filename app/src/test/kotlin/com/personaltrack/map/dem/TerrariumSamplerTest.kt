package com.personaltrack.map.dem

import android.graphics.Bitmap
import com.personaltrack.map.TileMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.roundToInt
import kotlin.math.sinh

/** Grenoble: the zoom and area the DEM downloader actually covers. */
private const val TEST_ZOOM = 12
private const val TEST_LAT = 45.1885
private const val TEST_LON = 5.7245
private const val TILE_SIZE = TerrariumSampler.TILE_SIZE
private const val TERRARIUM_OFFSET = 32768.0
private const val OPAQUE_ALPHA = 0xFF shl 24

/**
 * Robolectric because Terrarium tiles are PNGs and decoding one needs the real `BitmapFactory`;
 * native graphics makes that a genuine decode rather than a shadow that hands back empty pixels,
 * which would make every assertion below vacuous — and the same native path is what encodes the
 * fixtures, so the round trip exercises a real PNG rather than a shadow's placeholder.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TerrariumSamplerTest {
    private class FakeStore(private val tiles: Map<Triple<Int, Int, Int>, ByteArray>) : DemTileStoreApi {
        override fun tileBytes(
            z: Int,
            x: Int,
            y: Int,
        ): ByteArray? = tiles[Triple(z, x, y)]

        override fun contains(
            z: Int,
            x: Int,
            y: Int,
        ): Boolean = tiles.containsKey(Triple(z, x, y))

        override fun put(
            z: Int,
            x: Int,
            y: Int,
            data: ByteArray,
            areaId: Long,
        ) = Unit

        override fun registerOwnership(
            z: Int,
            x: Int,
            y: Int,
            areaId: Long,
        ) = Unit

        override fun areaSizeBytes(areaId: Long): Long = 0L

        override fun ownedTileCount(areaId: Long): Long = tiles.size.toLong()

        override fun ownedAreaIds(): Set<Long> = emptySet()

        override fun deleteArea(areaId: Long) = Unit
    }

    private val tileX = TileMath.lonToTileX(TEST_LON, TEST_ZOOM).toInt()
    private val tileY = TileMath.latToTileY(TEST_LAT, TEST_ZOOM).toInt()

    /** Encodes [height] (metres, per texel) into a Terrarium PNG: `R * 256 + G + B / 256 - 32768`. */
    private fun terrariumTile(height: (Int, Int) -> Double): ByteArray {
        val pixels =
            IntArray(TILE_SIZE * TILE_SIZE) { index ->
                val encoded = ((height(index % TILE_SIZE, index / TILE_SIZE) + TERRARIUM_OFFSET) * 256.0).roundToInt()
                OPAQUE_ALPHA or (encoded and 0xFFFFFF)
            }
        val bitmap = Bitmap.createBitmap(pixels, TILE_SIZE, TILE_SIZE, Bitmap.Config.ARGB_8888)
        return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    /** Longitude of the centre of global texel column [worldPx] at zoom [z] — inverse Web Mercator. */
    private fun lonOfTexel(
        z: Int,
        worldPx: Double,
    ): Double = (worldPx + 0.5) / ((1L shl z) * TILE_SIZE) * 360.0 - 180.0

    private fun latOfTexel(
        z: Int,
        worldPy: Double,
    ): Double = Math.toDegrees(atan(sinh(PI * (1.0 - 2.0 * (worldPy + 0.5) / ((1L shl z) * TILE_SIZE)))))

    private fun samplerOf(vararg tiles: Pair<Triple<Int, Int, Int>, ByteArray>) = TerrariumSampler(FakeStore(tiles.toMap()), TEST_ZOOM)

    @Test
    fun `a texel centre decodes to exactly the height encoded in its pixel`() {
        val tile = terrariumTile { x, _ -> 100.0 + x }
        val sampler = samplerOf(Triple(TEST_ZOOM, tileX, tileY) to tile)

        val elevation =
            sampler.elevationMslAt(
                latOfTexel(TEST_ZOOM, (tileY * TILE_SIZE + 128).toDouble()),
                lonOfTexel(TEST_ZOOM, (tileX * TILE_SIZE + 128).toDouble()),
            )

        assertEquals(228.0, elevation!!, 1e-4)
    }

    @Test
    fun `heights below sea level survive the Terrarium offset`() {
        val tile = terrariumTile { _, _ -> -42.5 }
        val sampler = samplerOf(Triple(TEST_ZOOM, tileX, tileY) to tile)

        assertEquals(-42.5, sampler.elevationMslAt(TEST_LAT, TEST_LON)!!, 1e-4)
    }

    @Test
    fun `a point between two texels is interpolated, not snapped`() {
        val tile = terrariumTile { x, _ -> 100.0 + x }
        val sampler = samplerOf(Triple(TEST_ZOOM, tileX, tileY) to tile)

        val elevation =
            sampler.elevationMslAt(
                latOfTexel(TEST_ZOOM, (tileY * TILE_SIZE + 128).toDouble()),
                lonOfTexel(TEST_ZOOM, tileX * TILE_SIZE + 128.5),
            )

        assertEquals(228.5, elevation!!, 1e-4)
    }

    @Test
    fun `interpolation crosses a tile boundary into the neighbouring tile`() {
        val sampler =
            samplerOf(
                Triple(TEST_ZOOM, tileX, tileY) to terrariumTile { _, _ -> 100.0 },
                Triple(TEST_ZOOM, tileX + 1, tileY) to terrariumTile { _, _ -> 200.0 },
            )

        // A quarter of a texel past the last texel centre of one tile: three quarters of the value
        // belongs to this tile, one quarter to the first texel of the next one.
        val elevation =
            sampler.elevationMslAt(
                latOfTexel(TEST_ZOOM, (tileY * TILE_SIZE + 128).toDouble()),
                lonOfTexel(TEST_ZOOM, (tileX + 1) * TILE_SIZE - 0.75),
            )

        assertEquals(125.0, elevation!!, 1e-4)
    }

    @Test
    fun `a missing neighbour tile clamps to the edge instead of dropping the sample`() {
        val sampler = samplerOf(Triple(TEST_ZOOM, tileX, tileY) to terrariumTile { _, _ -> 100.0 })

        // Same seam-crossing point as above, with the eastern tile never downloaded: the sample
        // falls back to this tile's edge texel instead of vanishing.
        val elevation =
            sampler.elevationMslAt(
                latOfTexel(TEST_ZOOM, (tileY * TILE_SIZE + 128).toDouble()),
                lonOfTexel(TEST_ZOOM, (tileX + 1) * TILE_SIZE - 0.75),
            )

        assertEquals(100.0, elevation!!, 1e-4)
    }

    @Test
    fun `a point outside every downloaded tile returns null`() {
        val sampler = samplerOf()

        assertNull(sampler.elevationMslAt(TEST_LAT, TEST_LON))
    }

    @Test
    fun `the highest stored zoom wins and a lower one is used when it is all there is`() {
        val sampler =
            samplerOf(
                Triple(TEST_ZOOM - 1, tileX shr 1, tileY shr 1) to terrariumTile { _, _ -> 42.0 },
            )

        assertEquals(42.0, sampler.elevationMslAt(TEST_LAT, TEST_LON)!!, 1e-4)
    }

    @Test
    fun `a zoom below the sampling floor is never probed`() {
        val sampler =
            samplerOf(
                Triple(TerrariumSampler.MIN_SAMPLE_ZOOM - 1, tileX shr 3, tileY shr 3) to terrariumTile { _, _ -> 42.0 },
            )

        assertNull(sampler.elevationMslAt(TEST_LAT, TEST_LON))
    }

    @Test
    fun `an undecodable tile is reported as no coverage rather than crashing`() {
        val sampler = samplerOf(Triple(TEST_ZOOM, tileX, tileY) to ByteArray(64) { 0 })

        assertNull(sampler.elevationMslAt(TEST_LAT, TEST_LON))
    }
}
