package app.turnip

import android.content.Context
import android.media.AudioAttributes
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.Build

/**
 * turnip has no sound effects of its own. The only sound is an incoming call,
 * which rings with the phone's own ringtone (Settings > calls > ring for calls).
 */
object Sounds {
    private var ring: Ringtone? = null

    fun startRing(ctx: Context, incoming: Boolean) {
        stopRing()
        if (!incoming || !Prefs.get(ctx).soundCalls) return
        try {
            val r = RingtoneManager.getRingtone(ctx.applicationContext, RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)) ?: return
            r.audioAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
            if (Build.VERSION.SDK_INT >= 28) r.isLooping = true
            r.play(); ring = r
        } catch (_: Exception) {}
    }

    fun stopRing() { try { ring?.stop() } catch (_: Exception) {}; ring = null }
}
