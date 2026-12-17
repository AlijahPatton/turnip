package app.turnip

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.os.Build
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The sound playing on the phone (videos, games, music), captured while the screen is shared
 * and mixed into what the mic sends. Android 10 and newer, and only from apps that allow it.
 */
object ScreenAudio {
    @Volatile private var rec: AudioRecord? = null
    @Volatile private var rate = 0
    private var tmp = ShortArray(0)
    val active get() = rec != null

    @SuppressLint("MissingPermission") // only called during a call or voice chat, which needs the mic
    fun start(ctx: Context, projection: MediaProjection) {
        if (Build.VERSION.SDK_INT < 29 || rec != null) return
        val r = if (Rtc.call != Rtc.Call.NONE) 48000 else 16000
        try {
            val cfg = AudioPlaybackCaptureConfiguration.Builder(projection)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN).build()
            val fmt = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(r).setChannelMask(AudioFormat.CHANNEL_IN_MONO).build()
            val min = AudioRecord.getMinBufferSize(r, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val a = AudioRecord.Builder().setAudioPlaybackCaptureConfig(cfg).setAudioFormat(fmt).setBufferSizeInBytes(maxOf(min, r / 5 * 2)).build()
            if (a.state != AudioRecord.STATE_INITIALIZED) { a.release(); return }
            a.startRecording()
            rate = r; rec = a
        } catch (_: Throwable) { }
    }

    fun stop() {
        val a = rec ?: return
        rec = null
        try { a.stop() } catch (_: Exception) {}
        a.release()
    }

    /** Adds the phone's sound into [n] mono samples of mic audio. */
    fun mix(buf: ShortArray, n: Int, sampleRate: Int) {
        val a = rec ?: return
        if (sampleRate != rate || Build.VERSION.SDK_INT < 23) return
        if (tmp.size < n) tmp = ShortArray(n)
        val got = try { a.read(tmp, 0, n, AudioRecord.READ_NON_BLOCKING) } catch (_: Exception) { 0 }
        for (i in 0 until got.coerceAtMost(n)) buf[i] = (buf[i] + tmp[i] * 0.8f).toInt().coerceIn(-32768, 32767).toShort()
    }

    /** The same for WebRTC's 16-bit buffer, which may be stereo. */
    fun mix(bb: ByteBuffer, channels: Int, sampleRate: Int) {
        val a = rec ?: return
        if (sampleRate != rate || Build.VERSION.SDK_INT < 23) return
        val sb = bb.duplicate().order(ByteOrder.nativeOrder()).asShortBuffer()
        val frames = sb.remaining() / channels.coerceAtLeast(1)
        if (tmp.size < frames) tmp = ShortArray(frames)
        val got = try { a.read(tmp, 0, frames, AudioRecord.READ_NON_BLOCKING) } catch (_: Exception) { 0 }
        val start = sb.position()
        for (f in 0 until got.coerceAtMost(frames)) for (c in 0 until channels) {
            val i = start + f * channels + c
            sb.put(i, (sb.get(i) + tmp[f] * 0.8f).toInt().coerceIn(-32768, 32767).toShort())
        }
    }
}
