package com.iotone.cp0xr

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Log
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random

/** Procedural sounds: no audio files. Pure math, so it unit-tests. */
object Synth {
    const val RATE = 44100

    class Tone(val hz: Float, val sec: Float, val gain: Float = 0.25f, val delay: Float = 0f, val noise: Boolean = false, val hzEnd: Float = 0f)

    fun render(tones: List<Tone>, rng: Random = Random(1)): ShortArray {
        val n = ((tones.maxOfOrNull { it.delay + it.sec } ?: 0f) * RATE).toInt() + 1
        val mix = FloatArray(n)
        for (t in tones) {
            val start = (t.delay * RATE).toInt()
            val len = (t.sec * RATE).toInt().coerceAtLeast(1)
            var phase = 0f
            for (i in 0 until len) {
                val k = i.toFloat() / len
                val env = t.gain * (0.001f / t.gain).pow(k) * minOf(1f, i / 40f) // short attack: no click
                val hz = if (t.hzEnd > 0f) t.hz * (t.hzEnd / t.hz).pow(k) else t.hz
                val s = if (t.noise) rng.nextFloat() * 2f - 1f else sin(phase)
                if (start + i < n) mix[start + i] += s * env
                phase += 2f * PI.toFloat() * hz / RATE
            }
        }
        return ShortArray(n) { (mix[it].coerceIn(-1f, 1f) * Short.MAX_VALUE).toInt().toShort() }
    }
}

enum class Cue(val tones: List<Synth.Tone>) {
    HOVER(listOf(Synth.Tone(1800f, 0.03f, 0.08f))),
    CLICK(listOf(Synth.Tone(1200f, 0.05f, 0.3f), Synth.Tone(0f, 0.02f, 0.2f, noise = true))),
    TICK(listOf(Synth.Tone(0f, 0.012f, 0.1f, noise = true), Synth.Tone(2400f, 0.015f, 0.05f))),
    BELL(listOf(Synth.Tone(880f, 0.5f, 0.3f), Synth.Tone(1760f, 0.3f, 0.12f))),
    START(listOf(Synth.Tone(440f, 0.12f), Synth.Tone(660f, 0.2f, delay = 0.1f))),
    LINK_UP(listOf(Synth.Tone(660f, 0.12f), Synth.Tone(990f, 0.25f, delay = 0.11f))),
    LINK_DOWN(listOf(Synth.Tone(660f, 0.12f), Synth.Tone(330f, 0.3f, delay = 0.11f))),
    FOUND(listOf(Synth.Tone(880f, 0.08f), Synth.Tone(1320f, 0.15f, delay = 0.08f))),
}

/** Plays cues on the media stream, the one reliably audible on the headset. */
object Audio {
    /** Terminal sounds (tick, bell) can be muted; button and link cues always play. */
    @Volatile var terminalSounds = true
    private val pool = Executors.newSingleThreadExecutor()
    private val cache = HashMap<Cue, ShortArray>()
    private var lastTick = 0L

    fun play(cue: Cue) {
        if ((cue == Cue.TICK || cue == Cue.BELL) && !terminalSounds) return
        if (cue == Cue.TICK) {
            val now = System.nanoTime()
            if (now - lastTick < 70_000_000L) return
            lastTick = now
        }
        pool.execute { emit(synchronized(cache) { cache.getOrPut(cue) { Synth.render(cue.tones) } }) }
    }

    /** The locator beep: pitch follows closeness. */
    fun locate(hz: Float) = pool.execute { emit(Synth.render(listOf(Synth.Tone(hz, 0.14f, 0.3f)))) }

    private fun emit(pcm: ShortArray) {
        runCatching {
            val track = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(Synth.RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setBufferSizeInBytes(pcm.size * 2)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()
            track.write(pcm, 0, pcm.size)
            track.notificationMarkerPosition = pcm.size
            track.setPlaybackPositionUpdateListener(object : AudioTrack.OnPlaybackPositionUpdateListener {
                override fun onMarkerReached(t: AudioTrack?) { runCatching { t?.release() } }
                override fun onPeriodicNotification(t: AudioTrack?) {}
            })
            track.play()
        }.onFailure { Log.i(TAG, "[audio] play failed: $it") }
    }
}
