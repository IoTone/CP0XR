package com.iotone.cp0xr

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

enum class Phase { PERMISSION, SCANNING, LINKING, LIVE, DOWN }

/**
 * The whole join flow, with no user input: try the last address, else scan
 * for the Cardputer over BLE, read its join URL, hold the /grid WebSocket
 * open, and retry when it drops.
 */
class Link(context: Context, private val scope: CoroutineScope) {
    private val prefs = context.getSharedPreferences("cp0xr", Context.MODE_PRIVATE)
    val ble = Ble(context)
    private val plain = OkHttpClient.Builder().connectTimeout(8, TimeUnit.SECONDS).build()

    // A quick tunnel's name is brand new. A resolver that was asked a moment
    // too early (the Wi-Fi router's, usually) remembers "no such name" for
    // minutes, so when the system lookup fails, ask Cloudflare's resolver
    // directly over HTTPS.
    private val dns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            try {
                return Dns.SYSTEM.lookup(hostname)
            } catch (e: UnknownHostException) {
                val found = runCatching {
                    val req = Request.Builder().url("https://1.1.1.1/dns-query?name=$hostname&type=A").header("accept", "application/dns-json").build()
                    plain.newCall(req).execute().use { r -> dohAddresses(r.body?.string() ?: "") }
                }.getOrDefault(emptyList())
                Log.i(TAG, "[link] DNS_FALLBACK $hostname -> ${found.size} address(es)")
                if (found.isEmpty()) throw e
                return found.map { InetAddress.getByName(it) }
            }
        }
    }
    private val http = OkHttpClient.Builder().dns(dns).pingInterval(20, TimeUnit.SECONDS).connectTimeout(10, TimeUnit.SECONDS).build()

    val phase = MutableStateFlow(Phase.SCANNING)
    val grid = MutableStateFlow(Grid.EMPTY)
    val device = MutableStateFlow(prefs.getString("name", "") ?: "")
    /** Latest signal strength in dBm, or null when the Cardputer is not advertising. */
    val rssi = MutableStateFlow<Int?>(null)
    val finding = MutableStateFlow(false)
    /** A problem the wearer can act on, shown under the status; empty when none. */
    val note = MutableStateFlow("")
    /** Screen updates received in the last second. */
    val hz = MutableStateFlow(0)
    /** Bumped by the activity when the Bluetooth permission is granted. */
    val permissionTick = MutableStateFlow(0)

    private var url: JoinUrl? = null
    private var main: Job? = null
    private var findJob: Job? = null
    private var frames = 0
    @Volatile private var wanted: Pair<Int, Int>? = null

    /**
     * Asks the Cardputer for a terminal of this size (what fits the frame).
     * A cp0xr without /size ignores it and the screen is shown as it is.
     */
    fun wantSize(cols: Int, rows: Int) {
        wanted = cols to rows
        if (phase.value == Phase.LIVE) sendSize()
    }

    private fun sendSize() {
        val u = url ?: return
        val (c, r) = wanted ?: return
        scope.launch(Dispatchers.IO) {
            runCatching {
                http.newCall(Request.Builder().url(u.size(c, r)).post(ByteArray(0).toRequestBody()).build()).execute().use {
                    Log.i(TAG, "[size] ASKED ${c}x$r http=${it.code}")
                }
            }.onFailure { Log.i(TAG, "[size] FAILED $it") }
        }
    }

    fun start(tryLast: Boolean = true) {
        main?.cancel()
        main = scope.launch(Dispatchers.Default) { run(tryLast) }
        scope.launch(Dispatchers.Default) { while (true) { delay(1000); hz.value = frames; frames = 0 } }
    }

    /** RESCAN: forget the address and look for a Cardputer again. */
    fun rescan() {
        Log.i(TAG, "[link] RESCAN")
        prefs.edit().remove("url").apply()
        main?.cancel()
        main = scope.launch(Dispatchers.Default) { run(false) }
    }

    private fun set(p: Phase) { if (phase.value != p) { Log.i(TAG, "[link] $p"); phase.value = p } }

    private suspend fun run(tryLastFirst: Boolean) {
        var tryLast = tryLastFirst
        while (true) {
            val rejoin: JoinUrl? = if (tryLast) prefs.getString("url", null)?.let(JoinUrl::parse) else null
            var u = rejoin
            tryLast = false
            if (u != null) {
                Log.i(TAG, "[link] QUICK_REJOIN ${u.host}")
                set(Phase.LINKING)
            } else {
                if (!ble.hasPermission()) {
                    set(Phase.PERMISSION)
                    val seen = permissionTick.value
                    permissionTick.first { it != seen }
                    continue
                }
                set(Phase.SCANNING)
                val s = ble.scan().first()
                rssi.value = s.rssi
                device.value = s.name
                Log.i(TAG, "[link] FOUND ${s.name} rssi=${s.rssi}")
                Audio.play(Cue.FOUND)
                set(Phase.LINKING)
                val text = withTimeoutOrNull(15_000) { ble.readUrl(s.device) }
                u = text?.let(JoinUrl::parse)
                if (u == null) {
                    Log.i(TAG, "[link] NO_URL from ${s.name}: ${text ?: "read failed"}")
                    delay(2000)
                    continue
                }
                if (u.host.startsWith("127.") || u.host.startsWith("localhost")) {
                    // The Cardputer could not open a tunnel and offers only itself.
                    Log.i(TAG, "[link] UNREACHABLE_URL ${u.host}")
                    note.value = "The Cardputer has no tunnel.\nCheck its Wi-Fi, then start CP0XR on it again."
                    set(Phase.SCANNING)
                    delay(8000)
                    continue
                }
                prefs.edit().putString("url", u.join).putString("name", s.name).apply()
            }
            // An address just read from the Cardputer is fresh: its tunnel may
            // need a few seconds to come up, so keep trying it. A remembered
            // address that fails is stale: go and scan at once.
            val fresh = url == null && rejoin == null
            url = u
            var everOpened = false
            var misses = 0
            val allowed = if (fresh) 8 else 1
            while (misses < allowed || (everOpened && misses < 3)) {
                val opened = socket(u)
                if (opened) {
                    everOpened = true
                    misses = 0
                    set(Phase.DOWN)
                    Audio.play(Cue.LINK_DOWN)
                } else {
                    misses++
                    if (!everOpened && misses >= allowed) break
                }
                delay(3000)
            }
            if (!everOpened) prefs.edit().remove("url").apply()
            url = null
        }
    }

    /** Holds one WebSocket until it closes. Returns whether it ever opened. */
    private suspend fun socket(u: JoinUrl): Boolean = suspendCancellableCoroutine { cont ->
        var opened = false
        val ws = http.newWebSocket(Request.Builder().url(u.grid).build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                opened = true
                note.value = ""
                set(Phase.LIVE)
                sendSize()
                Audio.play(Cue.LINK_UP)
            }
            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                val was = grid.value
                val next = was.apply(bytes.toByteArray()) ?: return
                if (next.cols != was.cols || next.rowCount != was.rowCount) Log.i(TAG, "[grid] SCREEN ${next.cols}x${next.rowCount}")
                grid.value = next
                frames++
                if (next.bell) Audio.play(Cue.BELL) else if (next.changed.isNotEmpty()) Audio.play(Cue.TICK)
            }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                Log.i(TAG, "[link] CLOSED $code $reason")
                if (cont.isActive) cont.resume(opened)
            }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                Log.i(TAG, "[link] FAILED ${t.javaClass.simpleName}: ${t.message} http=${response?.code}")
                if (cont.isActive) cont.resume(opened)
            }
        })
        cont.invokeOnCancellation { ws.cancel() }
    }

    /**
     * FIND: ask the Cardputer to flash its screen (and advertise again), then
     * listen for 20 s and report closeness, with a beep whose pitch rises as
     * you get nearer.
     */
    fun find() {
        if (finding.value) { stopFind(); return }
        finding.value = true
        rssi.value = null // a stale reading must not beep
        findJob = scope.launch(Dispatchers.Default) {
            val u = url
            if (u != null) launch(Dispatchers.IO) {
                runCatching {
                    http.newCall(Request.Builder().url(u.find).post(ByteArray(0).toRequestBody()).build()).execute().use {
                        Log.i(TAG, "[find] FLASH http=${it.code}")
                    }
                }.onFailure { Log.i(TAG, "[find] FLASH_FAILED $it") }
            }
            if (ble.hasPermission()) launch { ble.scan().collect { rssi.value = it.rssi } }
            else Log.i(TAG, "[find] NO_PERMISSION closeness unavailable")
            withTimeoutOrNull(20_000) {
                while (true) {
                    val r = rssi.value
                    if (r != null) Audio.locate(Closeness.toneHz(r))
                    delay(if (r == null) 700 else (900 - Closeness.bars(r) * 130).toLong())
                }
            }
            stopFind()
        }
    }

    private fun stopFind() {
        findJob?.cancel()
        finding.value = false
        Log.i(TAG, "[find] STOPPED")
    }
}
