package app.turnip

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.SoundPool

/**
 * turnip's own sounds, in four packs made for turnip (assets/sounds/<pack>/<name>.ogg):
 * message, mention, sent, popup, join, leave, call_end and ring (a loop).
 */
object Sounds {
    val PACKS = listOf("turnip" to "turnip (marimba)", "bubbles" to "bubbles", "retro" to "retro (8-bit)", "chimes" to "chimes", "off" to "no sounds")
    private val NAMES = listOf("message", "mention", "sent", "popup", "join", "leave", "call_end")

    private var pool: SoundPool? = null
    private var pack = ""
    private val ids = HashMap<String, Int>()
    private val ready = HashSet<Int>()
    private val waiting = HashMap<Int, Float>()
    private var ring: MediaPlayer? = null

    /** Loads the chosen pack so the first sound plays straight away. */
    fun preload(ctx: Context) { val p = Prefs.get(ctx).soundPack; if (p != "off") load(ctx.applicationContext, p) }

    private fun load(ctx: Context, name: String) {
        if (pack == name && pool != null) return
        pool?.release(); ids.clear(); ready.clear(); waiting.clear()
        val sp = SoundPool.Builder().setMaxStreams(4).setAudioAttributes(
            AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
        ).build()
        sp.setOnLoadCompleteListener { p, id, status ->
            if (status != 0) return@setOnLoadCompleteListener
            ready.add(id); waiting.remove(id)?.let { v -> p.play(id, v, v, 1, 0, 1f) }
        }
        for (n in NAMES) try { ctx.assets.openFd("sounds/$name/$n.ogg").use { ids[n] = sp.load(it, 1) } } catch (_: Exception) {}
        pool = sp; pack = name
    }

    /** Plays one sound from the chosen pack, unless sounds are off. [pack] previews another pack. */
    fun play(ctx: Context, name: String, pack: String? = null) {
        val p = Prefs.get(ctx)
        val which = pack ?: p.soundPack
        if (which == "off") return
        load(ctx.applicationContext, which)
        val id = ids[name] ?: return
        val v = p.soundVolume
        if (id in ready) pool?.play(id, v, v, 1, 0, 1f) else waiting[id] = v
    }

    /** The call ring, looping until [stopRing]. Incoming calls ring like a phone; outgoing ones play it softly. */
    fun startRing(ctx: Context, incoming: Boolean) {
        stopRing()
        val p = Prefs.get(ctx)
        if (!p.soundCalls) return
        val which = if (p.soundPack == "off") "turnip" else p.soundPack
        try {
            val mp = MediaPlayer()
            ctx.assets.openFd("sounds/$which/ring.ogg").use { mp.setDataSource(it.fileDescriptor, it.startOffset, it.length) }
            mp.setAudioAttributes(AudioAttributes.Builder()
                .setUsage(if (incoming) AudioAttributes.USAGE_NOTIFICATION_RINGTONE else AudioAttributes.USAGE_VOICE_COMMUNICATION_SIGNALLING)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
            mp.isLooping = true
            val v = if (incoming) 1f else 0.35f
            mp.setVolume(v, v)
            mp.prepare(); mp.start(); ring = mp
        } catch (_: Exception) {}
    }

    fun stopRing() { ring?.let { try { it.stop() } catch (_: Exception) {}; it.release() }; ring = null }
}
