package com.iotone.cp0xr

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.pow

// 3D text for the Depth theme. Each character is a small bitmap; every lit
// rectangle of it becomes a solid box, and one terminal row becomes one GLB
// model built in memory. Pure Kotlin, so it unit-tests on the JVM.

const val GLYPH_W = 10
const val GLYPH_H = 20

/** A lit rectangle of a glyph bitmap, in pixels from the top-left; x1/y1 exclusive. */
class PxRect(val x0: Int, val y0: Int, val x1: Int, var y1: Int)

/** Greedy cover of a GLYPH_W x GLYPH_H bitmap: runs that repeat on the next row merge. */
fun rectsOf(lit: (x: Int, y: Int) -> Boolean): List<PxRect> {
    val done = ArrayList<PxRect>()
    var open = ArrayList<PxRect>()
    for (y in 0 until GLYPH_H) {
        val next = ArrayList<PxRect>()
        var x = 0
        while (x < GLYPH_W) {
            if (!lit(x, y)) { x++; continue }
            val x0 = x
            while (x < GLYPH_W && lit(x, y)) x++
            val same = open.firstOrNull { it.x0 == x0 && it.x1 == x && it.y1 == y }
            if (same != null) { same.y1 = y + 1; next.add(same) } else next.add(PxRect(x0, y, x, y + 1))
        }
        for (r in open) if (r !in next) done.add(r)
        open = next
    }
    done.addAll(open)
    return done
}

/** One cell of a row: its lit rectangles, colour (ARGB) and depth in cell widths. */
class Cell3(val x: Int, val rects: List<PxRect>, val color: Int, val depth: Float)

object GlbText {
    private class Mesh { val pos = ArrayList<Float>(); val nrm = ArrayList<Float>(); val idx = ArrayList<Int>() }

    /**
     * Builds the GLB for one row. The row spans [widthM] metres for [cols]
     * cells, centred on x = 0, with y from 0 (bottom) to one cell height and
     * z from 0 (back) toward the viewer. Returns null for an empty row.
     */
    fun row(cells: List<Cell3>, cols: Int, widthM: Float): ByteArray? {
        if (cells.isEmpty()) return null
        val cw = widthM / cols
        val ch = cw * CELL_ASPECT
        val meshes = LinkedHashMap<Int, Mesh>() // key: colour of the faces
        for (c in cells) {
            val front = meshes.getOrPut(c.color or (255 shl 24)) { Mesh() }
            val side = meshes.getOrPut(TermTheme.scale(c.color or (255 shl 24), 0.3f)) { Mesh() }
            val d = c.depth * cw
            for (r in c.rects) {
                val x0 = -widthM / 2 + (c.x + r.x0.toFloat() / GLYPH_W) * cw
                val x1 = -widthM / 2 + (c.x + r.x1.toFloat() / GLYPH_W) * cw
                val y1 = ch * (1f - r.y0.toFloat() / GLYPH_H)
                val y0 = ch * (1f - r.y1.toFloat() / GLYPH_H)
                quad(front, 0f, 0f, 1f, x0, y0, d, x1, y0, d, x1, y1, d, x0, y1, d)
                quad(side, -1f, 0f, 0f, x0, y0, 0f, x0, y0, d, x0, y1, d, x0, y1, 0f)
                quad(side, 1f, 0f, 0f, x1, y0, d, x1, y0, 0f, x1, y1, 0f, x1, y1, d)
                quad(side, 0f, 1f, 0f, x0, y1, d, x1, y1, d, x1, y1, 0f, x0, y1, 0f)
                quad(side, 0f, -1f, 0f, x0, y0, 0f, x1, y0, 0f, x1, y0, d, x0, y0, d)
            }
        }
        return glb(meshes)
    }

    private fun quad(m: Mesh, nx: Float, ny: Float, nz: Float, vararg v: Float) {
        val base = m.pos.size / 3
        for (f in v) m.pos.add(f)
        repeat(4) { m.nrm.add(nx); m.nrm.add(ny); m.nrm.add(nz) }
        for (i in intArrayOf(0, 1, 2, 0, 2, 3)) m.idx.add(base + i)
    }

    private fun lin(c: Int, shift: Int) = ((c shr shift and 255) / 255.0).pow(2.2)

    private fun glb(meshes: Map<Int, Mesh>): ByteArray {
        val binSize = meshes.values.sumOf { it.pos.size * 4 + it.nrm.size * 4 + it.idx.size * 4 }
        val bin = ByteBuffer.allocate(binSize).order(ByteOrder.LITTLE_ENDIAN)
        val views = StringBuilder(); val accessors = StringBuilder(); val prims = StringBuilder(); val mats = StringBuilder()
        var n = 0
        for ((color, m) in meshes) {
            val v = n * 3
            var o = bin.position()
            for (f in m.pos) bin.putFloat(f)
            views.append("""{"buffer":0,"byteOffset":$o,"byteLength":${m.pos.size * 4},"target":34962},""")
            o = bin.position()
            for (f in m.nrm) bin.putFloat(f)
            views.append("""{"buffer":0,"byteOffset":$o,"byteLength":${m.nrm.size * 4},"target":34962},""")
            o = bin.position()
            for (i in m.idx) bin.putInt(i)
            views.append("""{"buffer":0,"byteOffset":$o,"byteLength":${m.idx.size * 4},"target":34963},""")
            val mn = FloatArray(3) { Float.MAX_VALUE }; val mx = FloatArray(3) { -Float.MAX_VALUE }
            for (i in m.pos.indices) { val k = i % 3; mn[k] = minOf(mn[k], m.pos[i]); mx[k] = maxOf(mx[k], m.pos[i]) }
            val count = m.pos.size / 3
            accessors.append("""{"bufferView":$v,"componentType":5126,"count":$count,"type":"VEC3","min":[${mn.joinToString(",")}],"max":[${mx.joinToString(",")}]},""")
            accessors.append("""{"bufferView":${v + 1},"componentType":5126,"count":$count,"type":"VEC3"},""")
            accessors.append("""{"bufferView":${v + 2},"componentType":5125,"count":${m.idx.size},"type":"SCALAR"},""")
            prims.append("""{"attributes":{"POSITION":$v,"NORMAL":${v + 1}},"indices":${v + 2},"material":$n},""")
            val rgb = "${lin(color, 16)},${lin(color, 8)},${lin(color, 0)}"
            // Letters shine by their own colour: unlit where supported, emissive otherwise.
            mats.append("""{"pbrMetallicRoughness":{"baseColorFactor":[$rgb,1],"metallicFactor":0,"roughnessFactor":1},"emissiveFactor":[$rgb],"doubleSided":true,"extensions":{"KHR_materials_unlit":{}}},""")
            n++
        }
        fun StringBuilder.list() = toString().trimEnd(',')
        var json = """{"asset":{"version":"2.0","generator":"cp0xr"},"extensionsUsed":["KHR_materials_unlit"],"scene":0,"scenes":[{"nodes":[0]}],"nodes":[{"mesh":0}],""" +
            """"meshes":[{"primitives":[${prims.list()}]}],"materials":[${mats.list()}],"accessors":[${accessors.list()}],"bufferViews":[${views.list()}],"buffers":[{"byteLength":$binSize}]}"""
        while (json.length % 4 != 0) json += " "
        val jb = json.toByteArray(Charsets.US_ASCII)
        val pad = (4 - binSize % 4) % 4
        val out = ByteBuffer.allocate(12 + 8 + jb.size + 8 + binSize + pad).order(ByteOrder.LITTLE_ENDIAN)
        out.putInt(0x46546C67).putInt(2).putInt(out.capacity())
        out.putInt(jb.size).putInt(0x4E4F534A).put(jb)
        out.putInt(binSize + pad).putInt(0x004E4942).put(bin.array())
        return out.array()
    }
}
