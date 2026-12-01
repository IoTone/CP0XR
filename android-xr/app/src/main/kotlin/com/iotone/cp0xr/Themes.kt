package com.iotone.cp0xr

// The nine terminal themes. Colours are ARGB ints so this file stays free of
// Android imports and unit-tests on the JVM.

class TermTheme(
    val id: String,
    val name: String,
    val fg: Int,
    /** Screen backing; alpha below 255 lets the room show through. */
    val bg: Int,
    val cursor: Int,
    val frame: Int,
    /** Glow radius as a fraction of the cell width; 0 = none. */
    val glow: Float = 0f,
    val scanlines: Boolean = false,
    /** Map every terminal colour onto shades of [fg]. */
    val mono: Boolean = false,
    /** Dark text on a light backing: terminal colours are darkened. */
    val light: Boolean = false,
    val heavy: Boolean = false,
    /** Dark halo behind each letter, for text with no backing. */
    val halo: Boolean = false,
    val gridLines: Boolean = false,
    val round: Boolean = false,
    /** Real 3D letters instead of a panel (DepthView). */
    val spatial: Boolean = false,
) {
    /** Resolves a cell colour. [index] is an xterm-256 index. */
    fun color(index: Int, isDefault: Boolean, isFg: Boolean): Int {
        if (isDefault) return if (isFg) fg else bg
        val c = PALETTE[index and 255]
        if (mono) {
            val l = (0.35f + 0.65f * luma(c)).coerceIn(0f, 1f)
            return scale(fg, if (isFg) l else l * 0.35f)
        }
        return if (light) scale(c, 0.5f) else c
    }

    companion object {
        private fun rgb(r: Int, g: Int, b: Int) = (255 shl 24) or (r shl 16) or (g shl 8) or b
        fun luma(c: Int) = (0.299f * (c shr 16 and 255) + 0.587f * (c shr 8 and 255) + 0.114f * (c and 255)) / 255f
        fun scale(c: Int, k: Float) = (c and (255 shl 24)) or
            (((c shr 16 and 255) * k).toInt().coerceIn(0, 255) shl 16) or
            (((c shr 8 and 255) * k).toInt().coerceIn(0, 255) shl 8) or
            ((c and 255) * k).toInt().coerceIn(0, 255)

        /** xterm-256 with the CP0XR neon base 16 (same as the Lens). */
        val PALETTE: IntArray = IntArray(256).also { p ->
            val base = intArrayOf(
                0x0a1220, 0xff2a6d, 0x39ff88, 0xfcee0a, 0x2b8cff, 0xff4fd8, 0x05d9e8, 0xc8f4ff,
                0x4a5a78, 0xff6b9a, 0x8dffb8, 0xfff76b, 0x7ab8ff, 0xff9be8, 0x7df4ff, 0xffffff,
            )
            for (i in 0 until 16) p[i] = base[i] or (255 shl 24)
            val lv = intArrayOf(0, 95, 135, 175, 215, 255)
            var i = 16
            for (r in 0 until 6) for (g in 0 until 6) for (b in 0 until 6) p[i++] = rgb(lv[r], lv[g], lv[b])
            for (k in 0 until 24) { val v = 8 + k * 10; p[i++] = rgb(v, v, v) }
        }

        val ALL = listOf(
            TermTheme("neon", "NEON GRID", fg = 0xff5cffc8.toInt(), bg = 0xd9061222.toInt(), cursor = 0xffff2a6d.toInt(), frame = 0xff05d9e8.toInt(), glow = 0.35f),
            TermTheme("amber", "AMBER CRT", fg = 0xffffb000.toInt(), bg = 0xf01a0f02.toInt(), cursor = 0xffffb000.toInt(), frame = 0xff5a3c00.toInt(), glow = 0.5f, scanlines = true, mono = true, round = true),
            TermTheme("green", "GREEN PHOSPHOR", fg = 0xff39ff6a.toInt(), bg = 0xf0021207.toInt(), cursor = 0xff39ff6a.toInt(), frame = 0xff0c5a22.toInt(), glow = 0.5f, scanlines = true, mono = true, round = true),
            TermTheme("glass", "GLASS", fg = 0xffffffff.toInt(), bg = 0x00000000, cursor = 0xffffffff.toInt(), frame = 0x00000000, halo = true, heavy = true),
            TermTheme("day", "DAYLIGHT", fg = 0xff10151c.toInt(), bg = 0xfff6f7f4.toInt(), cursor = 0xff10151c.toInt(), frame = 0xfff6f7f4.toInt(), light = true, heavy = true),
            TermTheme("sun", "SUNSET", fg = 0xffff7ad9.toInt(), bg = 0xe61c0b38.toInt(), cursor = 0xffffe14d.toInt(), frame = 0xffff8a3d.toInt(), glow = 0.4f),
            TermTheme("blue", "BLUEPRINT", fg = 0xffffffff.toInt(), bg = 0xf00f3f9c.toInt(), cursor = 0xffffffff.toInt(), frame = 0xffcfe1ff.toInt(), gridLines = true),
            TermTheme("haz", "HAZARD", fg = 0xffffe600.toInt(), bg = 0xff000000.toInt(), cursor = 0xffffe600.toInt(), frame = 0xffffe600.toInt(), mono = true, heavy = true),
            TermTheme("depth", "DEPTH 3D", fg = 0xffc9fbff.toInt(), bg = 0x00000000, cursor = 0xffff2a6d.toInt(), frame = 0xff05d9e8.toInt(), spatial = true, halo = true, heavy = true),
        )
        fun byId(id: String?) = ALL.firstOrNull { it.id == id } ?: ALL[0]
    }
}
