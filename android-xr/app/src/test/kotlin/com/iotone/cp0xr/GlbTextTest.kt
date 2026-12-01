package com.iotone.cp0xr

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class GlbTextTest {
    @Test fun verticalBarIsOneRect() {
        val r = rectsOf { x, y -> x in 4..5 && y in 2..17 }
        assertEquals(1, r.size)
        assertEquals(4, r[0].x0); assertEquals(6, r[0].x1); assertEquals(2, r[0].y0); assertEquals(18, r[0].y1)
    }

    @Test fun letterTCoversEveryLitPixelOnce() {
        val lit = { x: Int, y: Int -> (y in 2..3) || (x in 4..5 && y in 2..17) }
        val r = rectsOf(lit)
        val seen = Array(GLYPH_H) { IntArray(GLYPH_W) }
        for (q in r) for (y in q.y0 until q.y1) for (x in q.x0 until q.x1) seen[y][x]++
        for (y in 0 until GLYPH_H) for (x in 0 until GLYPH_W) assertEquals("($x,$y)", if (lit(x, y)) 1 else 0, seen[y][x])
    }

    @Test fun glbIsWellFormed() {
        val cell = Cell3(0, rectsOf { x, y -> x in 4..5 && y in 2..17 }, 0xff5cffc8.toInt(), 0.3f)
        val b = GlbText.row(listOf(cell), 45, 0.6f)!!
        val bb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0x46546C67, bb.getInt(0)); assertEquals(2, bb.getInt(4)); assertEquals(b.size, bb.getInt(8))
        val jsonLen = bb.getInt(12)
        assertEquals(0x4E4F534A, bb.getInt(16)); assertEquals(0, jsonLen % 4)
        val json = String(b, 20, jsonLen, Charsets.US_ASCII)
        val binLen = bb.getInt(20 + jsonLen)
        assertEquals(0x004E4942, bb.getInt(24 + jsonLen))
        assertEquals(b.size, 28 + jsonLen + binLen)
        // one box: a front face (4 vertices) and four sides (16), in two colours
        assertTrue(json.contains(""""count":4,"type":"VEC3""""))
        assertTrue(json.contains(""""count":16,"type":"VEC3""""))
        assertEquals(2, Regex("KHR_materials_unlit\":\\{\\}").findAll(json).count())
        assertTrue(json.contains(""""byteLength":${(4 + 16) * 24 + 30 * 4}}]"""))
    }

    @Test fun emptyRowHasNoModel() = assertNull(GlbText.row(emptyList(), 45, 0.6f))
}
