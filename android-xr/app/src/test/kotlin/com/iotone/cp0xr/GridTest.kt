package com.iotone.cp0xr

import org.junit.Assert.*
import org.junit.Test

class GridTest {
    private fun frame(cols: Int, rows: Int, cx: Int, cy: Int, flags: Int, sent: Map<Int, String>): ByteArray {
        val out = ArrayList<Byte>()
        fun u16(v: Int) { out.add((v and 255).toByte()); out.add((v shr 8).toByte()) }
        out.add('G'.code.toByte()); out.add(1)
        u16(cols); u16(rows); u16(cx); u16(cy); out.add(flags.toByte()); u16(sent.size)
        for ((y, text) in sent) {
            u16(y)
            for (x in 0 until cols) {
                u16(if (x < text.length) text[x].code else 32)
                out.add(2); out.add(0); out.add(ATTR_DEFAULT_BG.toByte())
            }
        }
        return out.toByteArray()
    }

    @Test fun firstFrameSizesTheScreen() {
        val g = Grid.EMPTY.apply(frame(4, 2, 1, 1, 1, mapOf(0 to "ab", 1 to "cd")))!!
        assertEquals(4, g.cols); assertEquals(2, g.rowCount)
        assertEquals('a'.code, g.char(0, 0)); assertEquals('d'.code, g.char(1, 1))
        assertEquals(2, g.fg(0, 0)); assertEquals(ATTR_DEFAULT_BG, g.attr(0, 0))
        assertTrue(g.cursorOn); assertFalse(g.bell)
        assertEquals(setOf(0, 1), g.changed)
    }

    @Test fun laterFrameKeepsUnsentRows() {
        val a = Grid.EMPTY.apply(frame(4, 2, 0, 0, 0, mapOf(0 to "ab", 1 to "cd")))!!
        val b = a.apply(frame(4, 2, 2, 1, 3, mapOf(1 to "xy")))!!
        assertEquals('a'.code, b.char(0, 0)); assertEquals('x'.code, b.char(0, 1))
        assertEquals(setOf(1), b.changed); assertTrue(b.bell)
        assertEquals(2, b.cx); assertEquals(1, b.cy)
        assertEquals('c'.code, a.char(0, 1)) // the old screen is untouched
    }

    @Test fun rejectsJunkAndTruncation() {
        assertNull(Grid.EMPTY.apply(byteArrayOf(1, 2, 3)))
        assertNull(Grid.EMPTY.apply(ByteArray(20)))
        val f = frame(4, 2, 0, 0, 0, mapOf(0 to "ab", 1 to "cd"))
        val g = Grid.EMPTY.apply(f.copyOf(f.size - 3))!! // second row cut short
        assertEquals(setOf(0), g.changed)
    }

    @Test fun joinUrl() {
        val u = JoinUrl.parse("https://a-b.trycloudflare.com/?t=0123abcdef\n")!!
        assertEquals("wss://a-b.trycloudflare.com/grid?t=0123abcdef", u.grid)
        assertEquals("https://a-b.trycloudflare.com/find?t=0123abcdef", u.find)
        assertEquals("ws://10.0.0.5:7681/grid?t=ab", JoinUrl.parse("http://10.0.0.5:7681/?t=ab")!!.grid)
        assertNull(JoinUrl.parse("https://example.com/"))
    }

    @Test fun closenessRisesWithSignal() {
        assertTrue(Closeness.bars(-45) > Closeness.bars(-75))
        assertTrue(Closeness.toneHz(-45) > Closeness.toneHz(-85))
        assertEquals(0, Closeness.bars(-100))
    }

    @Test fun dohAnswerIsParsed() {
        val json = """{"Status":0,"Question":[{"name":"a.trycloudflare.com","type":1}],"Answer":[{"name":"a.trycloudflare.com","type":1,"TTL":300,"data":"104.16.230.132"},{"name":"a.trycloudflare.com","type":1,"TTL":300,"data":"104.16.231.132"}]}"""
        assertEquals(listOf("104.16.230.132", "104.16.231.132"), dohAddresses(json))
        assertEquals(emptyList<String>(), dohAddresses("""{"Status":3,"Question":[{"name":"x","type":1}]}"""))
    }
}
