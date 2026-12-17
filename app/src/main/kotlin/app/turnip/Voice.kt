package app.turnip

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.math.abs

/**
 * Voice chat: 16 kHz mono, 20 ms frames, mu-law (320 bytes a frame) over the same socket as chat.
 * Up to 3 frames go in one message (60 ms) to keep the server's message count low.
 * The server passes each message to everyone else in the channel. Works while the app is open.
 */
object Voice {
    private const val RATE = 16000
    private const val FRAME = 320 // samples per 20 ms
    private const val BATCH = 3 // frames per message

    var channelId: String? = null; private set
    var serverId: String? = null; private set
    var muted = false; private set
    var deafened = false; private set
    val remoteMuted = ConcurrentHashMap<String, Boolean>()
    val remoteDeaf = ConcurrentHashMap<String, Boolean>()
    /** last time (ms) each person was heard above a whisper; "me" for yourself */
    val speakingAt = ConcurrentHashMap<String, Long>()

    private val queues = ConcurrentHashMap<String, ConcurrentLinkedQueue<ShortArray>>()
    /** how loud each person is for you, set from their tile */
    val volumes = ConcurrentHashMap<String, Float>()
    fun setVolume(ctx: Context, u: String, v: Float) { volumes[u] = v; Prefs.get(ctx).setVolume(u, v); Rtc.applyVolume(u, v) }
    private var recThread: Thread? = null
    private var playThread: Thread? = null
    @Volatile private var running = false
    private var app: Context? = null
    private var savedMode = AudioManager.MODE_NORMAL
    private val main = Handler(Looper.getMainLooper())
    private val listeners = ArrayList<() -> Unit>()
    fun listen(l: () -> Unit) { listeners.add(l) }
    fun unlisten(l: () -> Unit) { listeners.remove(l) }
    private fun fire() = main.post { for (l in ArrayList(listeners)) l() }

    val active get() = channelId != null

    fun join(ctx: Context, cid: String, cb: (String?) -> Unit) {
        app = ctx.applicationContext
        Net.call("voice_join", "cid" to cid) { d, err ->
            if (d == null) { cb(err); return@call }
            channelId = cid; serverId = State.serverOfChannel(cid)?.id
            muted = Prefs.get(ctx).startMuted || Prefs.get(ctx).pushToTalk; deafened = false
            remoteMuted.clear(); remoteDeaf.clear()
            State.serverOfChannel(cid)?.voice?.get(cid)?.forEach { volumes[it] = Prefs.get(ctx).volumeOf(it) }
            start(ctx)
            sendState()
            fire(); cb(null)
        }
    }

    fun leave() {
        if (channelId == null) return
        Net.call("voice_leave")
        Rtc.leaveVideo()
        stop(); channelId = null; serverId = null; fire()
    }

    fun setMuted(m: Boolean) { muted = m; sendState(); fire() }
    fun setDeafened(d: Boolean) { deafened = d; if (d) muted = true; queues.clear(); sendState(); fire() }

    fun setSpeaker(on: Boolean) {
        val am = app?.getSystemService(AudioManager::class.java) ?: return
        @Suppress("DEPRECATION")
        am.isSpeakerphoneOn = on
    }

    private fun sendState() { if (channelId != null) Net.call("voice_state", "muted" to muted, "deaf" to deafened) }

    fun remoteState(u: String, m: Boolean, d: Boolean) { remoteMuted[u] = m; remoteDeaf[u] = d; fire() }

    /** called after a reconnect: join the same channel again */
    fun resync() {
        val cid = channelId ?: return
        val ctx = app ?: return
        Net.call("voice_join", "cid" to cid) { d, _ -> if (d == null) { stop(); channelId = null; serverId = null; fire() } else sendState() }
        if (!running) start(ctx)
    }

    fun onDisconnect() { queues.clear() }

    private fun start(ctx: Context) {
        if (running) return
        running = true
        val p = Prefs.get(ctx)
        val am = ctx.getSystemService(AudioManager::class.java)
        savedMode = am.mode
        am.mode = AudioManager.MODE_IN_COMMUNICATION
        @Suppress("DEPRECATION")
        am.isSpeakerphoneOn = p.speakerphone
        Net.onAudio = { name, data -> onFrame(name, data) }

        playThread = Thread({ playLoop() }, "turnip-voice-out").apply { start() }
        recThread = Thread({ recordLoop(p.noiseSuppression, p.echoCancel, p.autoGain) }, "turnip-voice-in").apply { start() }
    }

    private fun stop() {
        running = false
        Net.onAudio = null
        recThread?.join(500); playThread?.join(500)
        recThread = null; playThread = null
        queues.clear(); speakingAt.clear()
        app?.getSystemService(AudioManager::class.java)?.let {
            it.mode = savedMode
            @Suppress("DEPRECATION")
            it.isSpeakerphoneOn = false
        }
    }

    private fun onFrame(name: String, data: ByteArray) {
        if (deafened || !running || data.isEmpty() || data.size % FRAME != 0 || data.size > FRAME * BATCH) return
        val q = queues.getOrPut(name) { ConcurrentLinkedQueue() }
        for (f in 0 until data.size / FRAME) {
            val pcm = ShortArray(FRAME) { ulawDecode(data[f * FRAME + it]) }
            if (level(pcm) > 600) speakingAt[name] = System.currentTimeMillis()
            q.add(pcm)
        }
        while (q.size > 12) q.poll() // keep delay under about a quarter second
    }

    private fun recordLoop(ns: Boolean, aec: Boolean, agc: Boolean) {
        val min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = try {
            AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, FRAME * 8))
        } catch (e: Exception) { null }
        if (rec == null || rec.state != AudioRecord.STATE_INITIALIZED) { rec?.release(); return }
        val fx = ArrayList<android.media.audiofx.AudioEffect>()
        try {
            if (ns && NoiseSuppressor.isAvailable()) NoiseSuppressor.create(rec.audioSessionId)?.let { it.enabled = true; fx.add(it) }
            if (aec && AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(rec.audioSessionId)?.let { it.enabled = true; fx.add(it) }
            if (agc && AutomaticGainControl.isAvailable()) AutomaticGainControl.create(rec.audioSessionId)?.let { it.enabled = true; fx.add(it) }
        } catch (_: Exception) {}
        val buf = ShortArray(FRAME)
        val out = ByteArray(FRAME * BATCH)
        var n = 0
        try {
            rec.startRecording()
            while (running) {
                var got = 0
                while (got < FRAME && running) { val r = rec.read(buf, got, FRAME - got); if (r <= 0) break; got += r }
                if (got < FRAME) continue
                val mic = level(buf)
                if (!muted && mic > 600) speakingAt["me"] = System.currentTimeMillis()
                val screen = ScreenAudio.active && Rtc.call == Rtc.Call.NONE
                if (muted && screen) java.util.Arrays.fill(buf, 0)
                if (screen) ScreenAudio.mix(buf, FRAME, RATE)
                val lv = level(buf)
                if ((muted && !screen) || lv < 120) { // skip silence to save data, sending what's waiting first
                    if (n > 0) { Net.sendAudio(out.copyOf(n * FRAME)); n = 0 }
                    continue
                }
                for (i in 0 until FRAME) out[n * FRAME + i] = ulawEncode(buf[i])
                n++
                if (n == BATCH) { Net.sendAudio(out.copyOf()); n = 0 }
            }
        } catch (_: Exception) {
        } finally {
            try { rec.stop() } catch (_: Exception) {}
            rec.release(); fx.forEach { it.release() }
        }
    }

    private fun playLoop() {
        val min = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val track = try {
            if (Build.VERSION.SDK_INT >= 23) AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setAudioFormat(AudioFormat.Builder().setSampleRate(RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setBufferSizeInBytes(maxOf(min, FRAME * 2 * 4)).setTransferMode(AudioTrack.MODE_STREAM).build()
            else null
        } catch (e: Exception) { null } ?: return
        val mix = IntArray(FRAME)
        val out = ShortArray(FRAME)
        try {
            track.play()
            while (running) {
                java.util.Arrays.fill(mix, 0)
                var any = false
                for ((u, q) in queues) {
                    val f = q.poll() ?: continue; any = true
                    val v = volumes[u] ?: 1f
                    if (v == 1f) for (i in 0 until FRAME) mix[i] += f[i].toInt() else for (i in 0 until FRAME) mix[i] += (f[i] * v).toInt()
                }
                if (!any) { for (i in 0 until FRAME) out[i] = 0 } else for (i in 0 until FRAME) out[i] = mix[i].coerceIn(-32768, 32767).toShort()
                track.write(out, 0, FRAME) // blocks for about 20 ms, which paces the loop
            }
        } catch (_: Exception) {
        } finally {
            try { track.stop() } catch (_: Exception) {}
            track.release()
        }
    }

    private fun level(pcm: ShortArray): Int { var s = 0L; for (v in pcm) s += abs(v.toInt()); return (s / pcm.size).toInt() }

    private fun ulawEncode(sample: Short): Byte {
        var s = sample.toInt()
        val sign = if (s < 0) { s = -s; 0x80 } else 0
        if (s > 32635) s = 32635
        s += 0x84
        var exp = 7; var mask = 0x4000
        while (exp > 0 && (s and mask) == 0) { exp--; mask = mask shr 1 }
        val mant = (s shr (exp + 3)) and 0x0F
        return (sign or (exp shl 4) or mant).inv().toByte()
    }

    private fun ulawDecode(b: Byte): Short {
        val u = b.toInt().inv() and 0xFF
        val sign = u and 0x80; val exp = (u shr 4) and 7; val mant = u and 0x0F
        var s = ((mant shl 3) + 0x84) shl exp
        s -= 0x84
        return (if (sign != 0) -s else s).toShort()
    }
}
