package com.iotone.cp0xr

// The /grid stream from cp0xr (format in cmd/cp0xr/grid.go): the server runs
// the terminal emulator and sends changed rows as cells of 5 bytes
// (u16 character, u8 fg, u8 bg, u8 attr). Pure Kotlin, so it unit-tests.

const val ATTR_REVERSE = 1
const val ATTR_UNDERLINE = 2
const val ATTR_BOLD = 4
const val ATTR_DEFAULT_FG = 32
const val ATTR_DEFAULT_BG = 64

/** One immutable terminal screen. [rows] holds cols*5 bytes per row. */
class Grid(
    val cols: Int,
    val rowCount: Int,
    val rows: List<ByteArray>,
    val cx: Int,
    val cy: Int,
    val cursorOn: Boolean,
    /** True when the terminal bell rang since the previous frame. */
    val bell: Boolean,
    /** Rows that changed in the frame that produced this screen. */
    val changed: Set<Int>,
    val serial: Long,
) {
    fun char(x: Int, y: Int): Int { val o = x * 5; val r = rows[y]; return (r[o].toInt() and 255) or ((r[o + 1].toInt() and 255) shl 8) }
    fun fg(x: Int, y: Int): Int = rows[y][x * 5 + 2].toInt() and 255
    fun bg(x: Int, y: Int): Int = rows[y][x * 5 + 3].toInt() and 255
    fun attr(x: Int, y: Int): Int = rows[y][x * 5 + 4].toInt() and 255

    /** Applies one binary frame; returns null if it is not a /grid frame. */
    fun apply(b: ByteArray): Grid? {
        if (b.size < 13 || b[0] != 'G'.code.toByte() || b[1].toInt() != 1) return null
        fun u16(o: Int) = (b[o].toInt() and 255) or ((b[o + 1].toInt() and 255) shl 8)
        val c = u16(2); val r = u16(4)
        if (c == 0 || r == 0 || c > 500 || r > 200) return null
        val rowBytes = c * 5
        val next = if (c == cols && r == rowCount) rows.toMutableList() else MutableList(r) { blankRow(c) }
        val changed = HashSet<Int>()
        var n = u16(11); var o = 13
        while (n-- > 0 && o + 2 + rowBytes <= b.size) {
            val y = u16(o); o += 2
            if (y < r) { next[y] = b.copyOfRange(o, o + rowBytes); changed.add(y) }
            o += rowBytes
        }
        val flags = b[10].toInt()
        return Grid(c, r, next, u16(6), u16(8), flags and 1 != 0, flags and 2 != 0, changed, serial + 1)
    }

    companion object {
        val EMPTY = Grid(0, 0, emptyList(), 0, 0, false, false, emptySet(), 0)
        private fun blankRow(cols: Int) = ByteArray(cols * 5).also {
            for (x in 0 until cols) { it[x * 5] = 32; it[x * 5 + 4] = (ATTR_DEFAULT_FG or ATTR_DEFAULT_BG).toByte() }
        }
    }
}

/** https://host/?t=TOKEN -> wss://host/grid?t=TOKEN (and the /find URL). */
class JoinUrl private constructor(val host: String, val token: String, val secure: Boolean) {
    val grid get() = (if (secure) "wss" else "ws") + "://$host/grid?t=$token"
    val find get() = (if (secure) "https" else "http") + "://$host/find?t=$token"
    fun size(cols: Int, rows: Int) = (if (secure) "https" else "http") + "://$host/size?t=$token&cols=$cols&rows=$rows"
    val join get() = (if (secure) "https" else "http") + "://$host/?t=$token"

    companion object {
        private val RE = Regex("""^(https?)://([^/?#]+)/?\?t=([0-9a-f]+)""")
        fun parse(s: String): JoinUrl? = RE.find(s.trim())?.let { JoinUrl(it.groupValues[2], it.groupValues[3], it.groupValues[1] == "https") }
    }
}

/** Signal strength as closeness. BLE gives no direction, only rough range. */
object Closeness {
    /** 0..5 bars for an RSSI in dBm. */
    fun bars(rssi: Int): Int = when {
        rssi >= -50 -> 5
        rssi >= -60 -> 4
        rssi >= -70 -> 3
        rssi >= -80 -> 2
        rssi >= -92 -> 1
        else -> 0
    }
    fun label(rssi: Int): String = when (bars(rssi)) {
        5 -> "WITHIN REACH"
        4 -> "VERY CLOSE"
        3 -> "SAME ROOM"
        2 -> "NEARBY"
        else -> "FAR AWAY"
    }
    /** Pitch of the locator tone: higher when closer. */
    fun toneHz(rssi: Int): Float = 330f + (rssi.coerceIn(-95, -40) + 95) * 16f
}

/** IPv4 addresses in a DNS-over-HTTPS JSON answer (application/dns-json). */
fun dohAddresses(json: String): List<String> =
    Regex(""""type"\s*:\s*1\s*,[^}]*"data"\s*:\s*"(\d{1,3}(?:\.\d{1,3}){3})"""").findAll(json.substringAfter("\"Answer\"", "")).map { it.groupValues[1] }.toList()
