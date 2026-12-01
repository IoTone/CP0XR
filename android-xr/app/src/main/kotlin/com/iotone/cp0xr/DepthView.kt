package com.iotone.cp0xr

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.util.Log
import androidx.xr.runtime.Session
import androidx.xr.runtime.SessionCreateSuccess
import androidx.xr.runtime.math.Pose
import androidx.xr.runtime.math.Quaternion
import androidx.xr.runtime.math.Vector3
import androidx.xr.scenecore.GltfModel
import androidx.xr.scenecore.GltfModelEntity
import androidx.xr.scenecore.Space
import androidx.xr.scenecore.SpatialCapability
import androidx.xr.scenecore.scene
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

/**
 * The Depth theme: the terminal as real 3D letters, with no panel.
 *
 * Each row is one GLB model built in memory (GlbText) and swapped when the
 * row changes. The row with the cursor sits nearest; rows further from it
 * step back, so the scrollback recedes. Bold text is twice as thick.
 *
 * Rows float in front of the panel's (clear) screen area. They are placed in
 * activity space, where the panel opens; they do not follow a dragged panel.
 */
class DepthView(private val activity: Activity, private val scope: CoroutineScope) {
    private class Shown(val model: GltfModel, val entity: GltfModelEntity) // both kept: the runtime still uses the model

    private class Frame(val grid: Grid, val theme: TermTheme, val widthM: Float, val centerY: Float)
    private val input = MutableStateFlow<Frame?>(null)
    private var job: Job? = null
    private var shown = arrayOfNulls<Shown>(0)
    private var hashes = LongArray(0)
    private var serial = 0
    private val glyphs = HashMap<Int, List<PxRect>>()
    private val bitmap = Bitmap.createBitmap(GLYPH_W, GLYPH_H, Bitmap.Config.ALPHA_8)
    private val canvas = Canvas(bitmap)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = runCatching { Typeface.createFromAsset(activity.assets, "GoMono-Bold.ttf") }.getOrDefault(Typeface.MONOSPACE)
        textSize = 100f
        textSize = 100f * GLYPH_W / measureText("M")
        color = -1
    }
    private val pixels = ByteArray(GLYPH_W * GLYPH_H)

    /** Whether this session can draw 3D content right now. */
    fun available(): Boolean = session()?.let {
        runCatching { it.scene.spatialCapabilities.contains(SpatialCapability.SPATIAL_3D_CONTENT) }.getOrDefault(false)
    } ?: false

    private fun session(): Session? = runCatching { (Session.create(activity) as? SessionCreateSuccess)?.session }.getOrNull()

    /**
     * Shows [grid] as 3D text [widthM] metres wide, centred [centerY] metres
     * above the panel's centre; call again whenever anything changes.
     */
    fun show(grid: Grid, theme: TermTheme, widthM: Float, centerY: Float) {
        input.value = Frame(grid, theme, widthM, centerY)
        if (job == null) job = scope.launch(Dispatchers.Main) {
            // A StateFlow keeps only the newest screen, so while a slow model
            // load runs, the screens in between are skipped, not queued.
            input.collect { v -> if (v != null) runCatching { draw(v.grid, v.theme, v.widthM, v.centerY) }.onFailure { Log.i(TAG, "[depth] DRAW_FAILED $it") } }
        }
    }

    fun hide() {
        if (job == null && shown.isEmpty()) return
        job?.cancel(); job = null
        input.value = null
        for (s in shown) runCatching { s?.entity?.parent = null }
        shown = arrayOfNulls(0); hashes = LongArray(0)
        Log.i(TAG, "[depth] HIDDEN")
    }

    private suspend fun draw(grid: Grid, theme: TermTheme, widthM: Float, centerY: Float) {
        val s = session() ?: return
        if (grid.rowCount != shown.size) {
            for (old in shown) runCatching { old?.entity?.parent = null }
            shown = arrayOfNulls(grid.rowCount); hashes = LongArray(grid.rowCount)
            Log.i(TAG, "[depth] SCREEN ${grid.cols}x${grid.rowCount} width=${widthM}m 3d=${available()}")
        }
        val cw = widthM / grid.cols
        val ch = cw * CELL_ASPECT
        for (y in 0 until grid.rowCount) {
            val cursorX = if (grid.cursorOn && grid.cy == y) grid.cx else -1
            val h = grid.rows[y].contentHashCode().toLong() * 31 + cursorX + (widthM * 1000).toLong() * 7919 + grid.cols * 131 + theme.id.hashCode()
            if (h != hashes[y] || (shown[y] == null && hashes[y] == 0L)) {
                val t0 = System.nanoTime()
                val bytes = withContext(Dispatchers.Default) { GlbText.row(cells(grid, y, theme, cursorX), grid.cols, widthM) }
                val next = if (bytes == null) null else {
                    val m = GltfModel.create(s, bytes, "cp0xr-row-$y-${serial++}.glb")
                    val e = GltfModelEntity.create(s, m)
                    e.parent = s.scene.activitySpace
                    Shown(m, e)
                }
                next?.entity?.setPose(pose(grid, y, ch, centerY), Space.ACTIVITY)
                runCatching { shown[y]?.entity?.parent = null }
                shown[y] = next
                hashes[y] = h
                val ms = (System.nanoTime() - t0) / 1_000_000
                if (ms > 40) Log.i(TAG, "[depth] ROW $y ${bytes?.size ?: 0} bytes in $ms ms")
            }
        }
        // The cursor row is nearest; every row steps back with its distance from it.
        for (y in 0 until grid.rowCount) shown[y]?.entity?.setPose(pose(grid, y, ch, centerY), Space.ACTIVITY)
    }

    private fun pose(grid: Grid, y: Int, ch: Float, centerY: Float): Pose {
        val away = minOf(abs(grid.cy - y), MAX_STEPS)
        val z = PANEL_GAP_M + if (away == 0) FRONT_M else -STEP_M * away
        val bottom = centerY - grid.rowCount * ch / 2f
        return Pose(Vector3(0f, bottom + (grid.rowCount - 1 - y) * ch, z), Quaternion.Identity)
    }

    private fun cells(grid: Grid, y: Int, theme: TermTheme, cursorX: Int): List<Cell3> {
        val out = ArrayList<Cell3>()
        for (x in 0 until grid.cols) {
            val attr = grid.attr(x, y)
            if (x == cursorX) { out.add(Cell3(x, FULL, theme.cursor, 1.6f)); continue }
            val code = grid.char(x, y)
            if (code == 32 || code == 0) continue
            val color = theme.color(grid.fg(x, y), attr and ATTR_DEFAULT_FG != 0, true)
            out.add(Cell3(x, glyphs.getOrPut(code) { raster(code) }, color, if (attr and ATTR_BOLD != 0) 1.4f else 0.7f))
        }
        return out
    }

    private fun raster(code: Int): List<PxRect> {
        bitmap.eraseColor(0)
        val fm = paint.fontMetrics
        val text = String(Character.toChars(code))
        val w = paint.measureText(text)
        canvas.drawText(text, (GLYPH_W - w) / 2f, (GLYPH_H - (fm.descent - fm.ascent)) / 2f - fm.ascent, paint)
        bitmap.copyPixelsToBuffer(java.nio.ByteBuffer.wrap(pixels))
        return rectsOf { x, y -> (pixels[y * GLYPH_W + x].toInt() and 255) > 96 }
    }

    companion object {
        private val FULL = listOf(PxRect(0, 1, GLYPH_W, GLYPH_H - 1))
        private const val FRONT_M = 0.10f  // the cursor row comes this far forward
        private const val STEP_M = 0.035f  // each row away from it steps back this far
        private const val MAX_STEPS = 8    // rows further away than this share the back layer
        private const val PANEL_GAP_M = 0.32f // the back layer stays this far in front of the panel
    }
}
