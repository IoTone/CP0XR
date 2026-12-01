package com.iotone.cp0xr

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import androidx.xr.compose.platform.LocalSpatialCapabilities
import androidx.xr.runtime.Session
import androidx.xr.runtime.SessionCreateSuccess
import androidx.xr.scenecore.scene
import androidx.xr.compose.spatial.Subspace
import androidx.xr.compose.subspace.SpatialPanel
import androidx.xr.compose.subspace.layout.SubspaceModifier
import androidx.xr.compose.subspace.layout.height
import androidx.xr.compose.subspace.layout.movable
import androidx.xr.compose.subspace.layout.resizable
import androidx.xr.compose.unit.DpVolumeSize
import kotlinx.coroutines.delay
import androidx.xr.compose.subspace.layout.width

// Jetpack XR lays panels out at about 1151 dp to the metre.
private const val DP_PER_M = 1151f
private const val CELL_DP = 0.60f * DP_PER_M / 45f                 // one column: 45 fill 0.60 m
private val TEXT = floatArrayOf(0.5f, 0.6f, 0.7f, 0.8f, 0.9f, 1f, 1.2f, 1.4f) // text size steps
private const val MIN_W = 740f; private const val MAX_W = 1629f     // panel, dp; the maximum is what
private const val MIN_H = 330f; private const val MAX_H = 869f      // the Aura fills, and is re-learned
private const val DEFAULT_W = 742f                                  // 45 x 10 at normal text size
private const val DEFAULT_H = 490f
private const val SCREEN_UP_DP = 16f // the screen's centre sits this far above the panel's

private val MINT = Color(0xff5cffc8)
private val CYAN = Color(0xff05d9e8)
private val MAGENTA = Color(0xffff2a6d)
private val BACKING = Color(0xe6061222)
private val INK = Color(0xff04131c)

class MainActivity : ComponentActivity() {
    private lateinit var link: Link
    private lateinit var depth: DepthView

    private val askBluetooth = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        Log.i(TAG, "[perm] BLUETOOTH $result")
        link.permissionTick.value++
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        link = Link(applicationContext, lifecycleScope)
        depth = DepthView(this, lifecycleScope)
        val prefs = getSharedPreferences("cp0xr", Context.MODE_PRIVATE)
        // Development only: `am start ... --es url <join URL>` skips Bluetooth,
        // `--es theme <id>` picks a theme.
        if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) {
            intent.getStringExtra("url")?.let { u ->
                Log.i(TAG, "[link] DEBUG_URL")
                prefs.edit().putString("url", u).putString("name", "debug").commit()
            }
            intent.getStringExtra("theme")?.let { prefs.edit().putString("theme", it).commit() }
        }
        Audio.terminalSounds = prefs.getBoolean("sound", true)
        Audio.play(Cue.START)
        link.start()
        if (!link.ble.hasPermission()) askBluetooth.launch(Ble.PERMISSIONS)

        setContent {
            var text by remember { mutableIntStateOf(prefs.getInt("text3", 5).coerceIn(0, TEXT.lastIndex)) }
            var home by remember { mutableIntStateOf(0) }
            var theme by remember { mutableStateOf(TermTheme.byId(prefs.getString("theme", null))) }
            // The largest frame the system fills with content; learned below.
            var limitW by remember { mutableFloatStateOf(prefs.getFloat("limit_w", MAX_W).coerceIn(MIN_W, MAX_W)) }
            var limitH by remember { mutableFloatStateOf(prefs.getFloat("limit_h", MAX_H).coerceIn(MIN_H, MAX_H)) }
            var panelW by remember { mutableFloatStateOf(prefs.getFloat("w", DEFAULT_W).coerceIn(MIN_W, limitW)) }
            var panelH by remember { mutableFloatStateOf(prefs.getFloat("h", DEFAULT_H).coerceIn(MIN_H, limitH)) }
            val phase by link.phase.collectAsState()
            val density = LocalDensity.current
            val spatial = LocalSpatialCapabilities.current.isSpatialUiEnabled
            // The Depth theme draws real 3D letters when the session can show
            // 3D content; otherwise the same colours are drawn flat.
            val depth3d = theme.spatial && spatial && LocalSpatialCapabilities.current.isContent3dEnabled
            val ui: @Composable () -> Unit = {
                // The system draws panel content only up to a certain size; a
                // frame dragged beyond it would show an empty border. When the
                // content comes out smaller than the frame, pull the frame in.
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    val cw = maxWidth.value; val chh = maxHeight.value
                    LaunchedEffect(cw, chh, panelW, panelH) {
                        if (spatial && (cw < panelW - 2f || chh < panelH - 2f)) {
                            delay(300) // let a drag settle
                            Log.i(TAG, "[panel] CONTENT_LIMIT ${cw.toInt()}x${chh.toInt()} dp, frame was ${panelW.toInt()}x${panelH.toInt()}")
                            // Remember it as the frame's maximum, so it cannot be dragged past again.
                            if (cw < panelW - 2f) limitW = cw.coerceAtLeast(MIN_W)
                            if (chh < panelH - 2f) limitH = chh.coerceAtLeast(MIN_H)
                            panelW = minOf(panelW, limitW)
                            panelH = minOf(panelH, limitH)
                            prefs.edit().putFloat("w", panelW).putFloat("h", panelH).putFloat("limit_w", limitW).putFloat("limit_h", limitH).apply()
                        }
                    }
                App(link, prefs, depth, CELL_DP * TEXT[text], theme, depth3d,
                    onTheme = { t -> theme = t; prefs.edit().putString("theme", t.id).apply(); Log.i(TAG, "[theme] ${t.id}") },
                    onAllow = { askBluetooth.launch(Ble.PERMISSIONS) },
                    onText = { d -> text = (text + d).coerceIn(0, TEXT.lastIndex); prefs.edit().putInt("text3", text).apply() },
                    onRecenter = { home++; Log.i(TAG, "[panel] RECENTER") })
                }
            }
            LaunchedEffect(spatial) {
                Log.i(TAG, "[panel] spatialUi=$spatial")
                // The manifest's full-space start mode is honoured only on a
                // cold launch from the launcher; ask again on other paths.
                if (!spatial) runCatching {
                    (Session.create(this@MainActivity) as? SessionCreateSuccess)?.session?.scene?.requestFullSpace()
                    Log.i(TAG, "[panel] FULL_SPACE_REQUESTED")
                }.onFailure { Log.i(TAG, "[panel] FULL_SPACE_REFUSED $it") }
            }
            if (spatial) {
                Subspace {
                    // Recreating the panel returns it to where the app opened.
                    key(home) {
                        // 3D letters are placed where the panel opens and do
                        // not follow it, so the panel stays put while they show.
                        val live3d = depth3d && phase == Phase.LIVE
                        SpatialPanel(
                            SubspaceModifier.width(panelW.dp).height(panelH.dp)
                                .let { if (live3d) it else it.movable() }
                                // Dragging a corner changes how many columns and
                                // rows fit; the text keeps its size.
                                .resizable(DpVolumeSize(MIN_W.dp, MIN_H.dp, 0.dp), DpVolumeSize(limitW.dp, limitH.dp, 0.dp), false) { e ->
                                    with(density) {
                                        panelW = e.size.width.toDp().value.coerceIn(MIN_W, limitW)
                                        panelH = e.size.height.toDp().value.coerceIn(MIN_H, limitH)
                                    }
                                    prefs.edit().putFloat("w", panelW).putFloat("h", panelH).apply()
                                },
                        ) { ui() }
                    }
                }
            } else {
                Box(Modifier.fillMaxSize().background(Color(0xff0b1220)), contentAlignment = Alignment.Center) { ui() }
            }
        }
    }
}

private val STATUS_H = 44.dp
private val BAR_H = 76.dp

@Composable
private fun App(
    link: Link, prefs: android.content.SharedPreferences, depth: DepthView, cellDp: Float,
    theme: TermTheme, depth3d: Boolean, onTheme: (TermTheme) -> Unit,
    onAllow: () -> Unit, onText: (Int) -> Unit, onRecenter: () -> Unit,
) {
    val assets = LocalContext.current.assets
    val mono = remember { FontFamily(Font("GoMono.ttf", assets), Font("GoMono-Bold.ttf", assets, FontWeight.Bold)) }
    val phase by link.phase.collectAsState()
    val grid by link.grid.collectAsState()
    val device by link.device.collectAsState()
    val rssi by link.rssi.collectAsState()
    val finding by link.finding.collectAsState()
    val hz by link.hz.collectAsState()
    val note by link.note.collectAsState()
    var picking by remember { mutableStateOf(false) }
    var sound by remember { mutableStateOf(Audio.terminalSounds) }
    val label = TextStyle(fontFamily = mono, fontSize = 15.sp, letterSpacing = 1.sp)
    // In live 3D the letters are DepthView's models; the panel keeps only the
    // status line and the control bar.
    val hideScreen = depth3d && phase == Phase.LIVE && !picking

    Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        // ---- status line -------------------------------------------------
        Row(Modifier.height(STATUS_H - 10.dp).clip(RoundedCornerShape(50)).background(BACKING).padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.size(12.dp).clip(CircleShape).background(if (phase == Phase.LIVE) MINT else MAGENTA))
            BasicText("CP0XR // " + when (phase) {
                Phase.PERMISSION -> "BLUETOOTH NEEDED"
                Phase.SCANNING -> "LOOKING FOR CARDPUTER"
                Phase.LINKING -> "FOUND $device · LINKING".replace("FOUND  ·", "REJOINING ·")
                Phase.LIVE -> "LINK UP · $device"
                Phase.DOWN -> "LINK DOWN · RETRYING"
            }, style = label.copy(color = if (phase == Phase.LIVE) MINT else MAGENTA))
            if (finding) {
                val r = rssi
                Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    val bars = r?.let(Closeness::bars) ?: 0
                    for (i in 1..5) Box(Modifier.width(7.dp).height((5 + i * 4).dp).background(if (i <= bars) MINT else Color(0xff3a4658)))
                }
                BasicText(if (r == null) "LISTENING…" else Closeness.label(r), style = label.copy(color = Color.White))
            } else if (phase == Phase.LIVE) {
                BasicText("${grid.cols}×${grid.rowCount} · $hz Hz", style = label.copy(color = Color(0xffc8f4ff), fontSize = 12.sp))
            }
        }

        // ---- screen ------------------------------------------------------
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            // The frame decides the terminal's size: as many cells as fit.
            val pad = maxWidth.value * SCREEN_PAD
            val cols = ((maxWidth.value - 2 * pad) / cellDp).toInt().coerceIn(20, 200)
            val rows = ((maxHeight.value - 2 * pad) / (cellDp * CELL_ASPECT)).toInt().coerceIn(5, 60)
            LaunchedEffect(cols, rows) { delay(400); link.wantSize(cols, rows) }
            LaunchedEffect(depth3d, grid, phase, cellDp, picking) {
                if (depth3d && phase == Phase.LIVE && grid.cols > 0 && !picking)
                    depth.show(grid, theme, grid.cols * cellDp / DP_PER_M, SCREEN_UP_DP / DP_PER_M)
                else depth.hide()
            }
            if (!hideScreen) when {
                picking -> ThemePicker(theme, label) { t -> picking = false; onTheme(t) }
                phase == Phase.LIVE || (phase == Phase.DOWN && grid.cols > 0) -> {
                    TermCanvas(grid, theme, Modifier.fillMaxSize(), dim = phase == Phase.DOWN)
                    if (phase == Phase.DOWN) BasicText("LINK DOWN · TRYING AGAIN",
                        Modifier.fillMaxWidth().background(MAGENTA).padding(10.dp),
                        style = label.copy(color = Color.Black, fontWeight = FontWeight.Bold, fontSize = 20.sp, textAlign = TextAlign.Center))
                }
                else -> Message(phase, device, note, label)
            }
        }

        // ---- control bar -------------------------------------------------
        Row(Modifier.height(BAR_H - 10.dp).clip(RoundedCornerShape(50)).background(BACKING).padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (phase == Phase.PERMISSION) Pill("ALLOW BLUETOOTH", label, primary = true, onClick = onAllow)
            Pill("RESCAN", label) { link.rescan() }
            Pill(if (finding) "STOP" else "FIND", label, active = finding) { link.find() }
            Pill("RECENTER", label, onClick = onRecenter)
            Pill("TEXT −", label) { onText(-1) }
            Pill("TEXT +", label) { onText(1) }
            Pill("THEME", label, active = picking) { picking = !picking }
            Pill(if (sound) "SOUND ON" else "SOUND OFF", label) {
                sound = !sound; Audio.terminalSounds = sound
                prefs.edit().putBoolean("sound", sound).apply()
            }
        }
    }
}

@Composable
private fun Message(phase: Phase, device: String, note: String, label: TextStyle) {
    val (big, sub) = if (note.isNotEmpty() && phase == Phase.SCANNING) "CANNOT REACH THE CARDPUTER" to note else when (phase) {
        Phase.PERMISSION -> "ALLOW BLUETOOTH TO FIND YOUR CARDPUTER" to "CP0XR uses Bluetooth only to read the join address."
        Phase.LINKING -> (if (device.isEmpty()) "REJOINING" else "FOUND $device") to "Opening the terminal stream…"
        Phase.DOWN -> "LINK DOWN" to "Trying again…"
        else -> "LOOKING FOR YOUR CARDPUTER" to "On the Cardputer, open CP0XR.\nAlready running? Type  cp0xr ble"
    }
    Column(Modifier.fillMaxSize().clip(RoundedCornerShape(10.dp)).background(BACKING).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterVertically), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(22.dp).clip(CircleShape).background(MAGENTA))
        BasicText(big, style = label.copy(color = MINT, fontSize = 26.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center))
        BasicText(sub, style = label.copy(color = Color(0xffc8f4ff), fontSize = 16.sp, textAlign = TextAlign.Center))
    }
}

private val SAMPLE = listOf("pi@Czero:~$ ls", "cp0xr  notes.md", "pi@Czero:~$ ")

@Composable
private fun ThemePicker(current: TermTheme, label: TextStyle, onPick: (TermTheme) -> Unit) {
    val sample = remember { gridOf(18, SAMPLE) }
    Column(Modifier.fillMaxSize().clip(RoundedCornerShape(10.dp)).background(BACKING).padding(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        for (row in TermTheme.ALL.chunked(3)) {
            Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (t in row) {
                    val src = remember { MutableInteractionSource() }
                    val hover by src.collectIsHoveredAsState()
                    LaunchedEffect(hover) { if (hover) Audio.play(Cue.HOVER) }
                    Box(Modifier.weight(1f).fillMaxSize().clip(RoundedCornerShape(8.dp))
                        .background(if (hover) Color.White else if (t === current) MINT else Color(0xff24344f))
                        .hoverable(src).clickable(src, null) { Audio.play(Cue.CLICK); onPick(t) }.padding(4.dp)) {
                        // a mid-grey stand-in for the room, so clear themes read
                        Box(Modifier.fillMaxSize().clip(RoundedCornerShape(5.dp)).background(Color(0xff4b4f58)))
                        TermCanvas(sample, t, Modifier.fillMaxSize().padding(3.dp))
                        BasicText(t.name, Modifier.align(Alignment.BottomEnd).background(Color(0xcc000000)).padding(horizontal = 5.dp, vertical = 1.dp),
                            style = label.copy(color = Color.White, fontSize = 11.sp))
                    }
                }
            }
        }
    }
}

/** A solid pill button: lights white on hover, flashes on press, and clicks. */
@Composable
private fun Pill(text: String, label: TextStyle, active: Boolean = false, primary: Boolean = false, onClick: () -> Unit) {
    val src = remember { MutableInteractionSource() }
    val hover by src.collectIsHoveredAsState()
    val pressed by src.collectIsPressedAsState()
    LaunchedEffect(hover) { if (hover) Audio.play(Cue.HOVER) }
    val fill = when {
        pressed -> MAGENTA
        hover -> Color.White
        active || primary -> MINT
        else -> CYAN
    }
    Box(Modifier.height(56.dp).clip(RoundedCornerShape(50)).background(fill)
        .hoverable(src).clickable(src, null) { Audio.play(Cue.CLICK); onClick() }
        .padding(horizontal = 14.dp), contentAlignment = Alignment.Center) {
        BasicText(text, style = label.copy(color = INK, fontWeight = FontWeight.Bold, fontSize = 13.sp), maxLines = 1)
    }
}
