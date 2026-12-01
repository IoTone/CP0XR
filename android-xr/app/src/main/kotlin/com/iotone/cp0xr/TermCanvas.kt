package com.iotone.cp0xr

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext

/** Cell proportions of the terminal: twice as tall as wide, like the Lens. */
const val CELL_ASPECT = 2f

/** Margin around the cells, as a fraction of the screen's width. */
const val SCREEN_PAD = 0.018f

fun Grid.aspect(): Float = if (cols == 0) 2.25f else cols / (rowCount * CELL_ASPECT)

/** A screen made from plain text lines, for previews and messages. */
fun gridOf(cols: Int, lines: List<String>, cursor: Boolean = true): Grid {
    val rows = lines.map { line ->
        ByteArray(cols * 5).also { b ->
            val prompt = line.indexOf(":~$")
            for (x in 0 until cols) {
                val ch = if (x < line.length) line[x].code else 32
                b[x * 5] = ch.toByte(); b[x * 5 + 1] = (ch shr 8).toByte()
                if (x < prompt) { b[x * 5 + 2] = 6; b[x * 5 + 4] = ATTR_DEFAULT_BG.toByte() }
                else b[x * 5 + 4] = (ATTR_DEFAULT_FG or ATTR_DEFAULT_BG).toByte()
            }
        }
    }
    return Grid(cols, rows.size, rows, lines.last().length.coerceAtMost(cols - 1), rows.size - 1, cursor, false, emptySet(), 0)
}

/** Draws [grid] in [theme], filling the canvas. [dim] fades it (link down). */
@Composable
fun TermCanvas(grid: Grid, theme: TermTheme, modifier: Modifier = Modifier, dim: Boolean = false) {
    val assets = LocalContext.current.assets
    val regular = remember { runCatching { Typeface.createFromAsset(assets, "GoMono.ttf") }.getOrDefault(Typeface.MONOSPACE) }
    val bold = remember { runCatching { Typeface.createFromAsset(assets, "GoMono-Bold.ttf") }.getOrDefault(Typeface.MONOSPACE) }
    val paint = remember { Paint(Paint.ANTI_ALIAS_FLAG) }
    val chars = remember { CharArray(1) }

    Canvas(modifier) {
        val pad = size.width * SCREEN_PAD
        val radius = if (theme.round) size.width * 0.05f else size.width * 0.012f
        val bg = Color(theme.bg)
        if (bg.alpha > 0f) drawRoundRect(bg, cornerRadius = CornerRadius(radius))
        if (theme.gridLines) {
            val step = size.width / 18f
            val line = Color(1f, 1f, 1f, 0.14f)
            var x = step
            while (x < size.width) { drawLine(line, Offset(x, 0f), Offset(x, size.height)); x += step }
            var y = step
            while (y < size.height) { drawLine(line, Offset(0f, y), Offset(size.width, y)); y += step }
        }
        if (Color(theme.frame).alpha > 0f) {
            val w = size.width * 0.005f
            drawRoundRect(Color(theme.frame), Offset(w / 2, w / 2), Size(size.width - w, size.height - w), CornerRadius(radius), style = Stroke(w))
        }
        if (grid.cols == 0) return@Canvas

        // Cells keep their proportions; a screen that does not fill the
        // frame (the Cardputer has not resized yet, or cannot) is centred.
        val cw = minOf((size.width - 2 * pad) / grid.cols, (size.height - 2 * pad) / grid.rowCount / CELL_ASPECT)
        val ch = cw * CELL_ASPECT
        val ox = (size.width - cw * grid.cols) / 2f
        val oy = (size.height - ch * grid.rowCount) / 2f
        paint.typeface = regular
        paint.textSize = 100f
        val adv = paint.measureText("M")
        val textSize = minOf(100f * cw / adv, ch * 0.84f)
        paint.textSize = textSize
        val fm = paint.fontMetrics
        val base = (ch - (fm.descent - fm.ascent)) / 2f - fm.ascent
        val alpha = if (dim) 90 else 255
        val canvas = drawContext.canvas.nativeCanvas

        for (y in 0 until grid.rowCount) {
            for (x in 0 until grid.cols) {
                val attr = grid.attr(x, y)
                var fg = theme.color(grid.fg(x, y), attr and ATTR_DEFAULT_FG != 0, true)
                var bgc = theme.color(grid.bg(x, y), attr and ATTR_DEFAULT_BG != 0, false)
                var filled = attr and ATTR_DEFAULT_BG == 0
                if (attr and ATTR_REVERSE != 0) { val t = fg; fg = if (filled) bgc else (0xff000000.toInt()); bgc = t; filled = true }
                if (grid.cursorOn && x == grid.cx && y == grid.cy) { bgc = theme.cursor; fg = if (theme.light) 0xffffffff.toInt() else 0xff000000.toInt(); filled = true }
                val left = ox + x * cw
                val top = oy + y * ch
                if (filled) {
                    paint.clearShadowLayer()
                    paint.color = bgc; paint.alpha = alpha
                    canvas.drawRect(left, top, left + cw + 0.5f, top + ch + 0.5f, paint)
                }
                val code = grid.char(x, y)
                if (code == 32 || code == 0) continue
                paint.typeface = if (theme.heavy || attr and ATTR_BOLD != 0) bold else regular
                paint.isUnderlineText = attr and ATTR_UNDERLINE != 0
                paint.color = fg; paint.alpha = alpha
                when {
                    filled -> paint.clearShadowLayer()
                    theme.halo -> paint.setShadowLayer(cw * 0.45f, 0f, cw * 0.06f, 0xff000000.toInt())
                    theme.glow > 0f -> paint.setShadowLayer(cw * theme.glow, 0f, 0f, fg)
                    else -> paint.clearShadowLayer()
                }
                chars[0] = code.toChar()
                // Centre each glyph in its cell, so fallback fonts keep the grid.
                val w = paint.measureText(chars, 0, 1)
                canvas.drawText(chars, 0, 1, left + (cw - w) / 2f, top + base, paint)
                if (theme.halo && !filled) canvas.drawText(chars, 0, 1, left + (cw - w) / 2f, top + base, paint)
            }
        }
        paint.clearShadowLayer()
        if (theme.scanlines) {
            val step = ch / 6f
            val line = Color(0f, 0f, 0f, 0.28f)
            var y = 0f
            while (y < size.height) { drawRect(line, Offset(0f, y), Size(size.width, step * 0.3f)); y += step }
        }
    }
}
