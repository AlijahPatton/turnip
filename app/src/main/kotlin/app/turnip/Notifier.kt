package app.turnip

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build

/** Shows notifications for messages while the app is running (open or in the background). */
object Notifier {
    private const val CH_MSG = "messages"
    private const val CH_QUIET = "messages_quiet"
    private const val CH_REQ = "requests"
    private var made = false

    private fun setup(ctx: Context) {
        if (made || Build.VERSION.SDK_INT < 26) { made = true; return }
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH_MSG, "messages", NotificationManager.IMPORTANCE_HIGH))
        nm.createNotificationChannel(NotificationChannel(CH_QUIET, "messages (silent)", NotificationManager.IMPORTANCE_LOW).apply { setSound(null, null); enableVibration(false) })
        nm.createNotificationChannel(NotificationChannel(CH_REQ, "friend requests", NotificationManager.IMPORTANCE_DEFAULT))
        made = true
    }

    private fun allowed(ctx: Context) =
        Build.VERSION.SDK_INT < 33 || ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    private fun post(ctx: Context, id: Int, title: String, text: String, intent: Intent, channel: String) {
        if (!allowed(ctx)) return
        setup(ctx)
        val p = Prefs.get(ctx)
        val ch = if (channel == CH_MSG && !p.notifySound && !p.notifyVibrate) CH_QUIET else channel
        val pi = PendingIntent.getActivity(ctx, id, intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        @Suppress("DEPRECATION")
        val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(ctx, ch) else Notification.Builder(ctx).apply {
            var d = 0
            if (p.notifySound) d = d or Notification.DEFAULT_SOUND
            if (p.notifyVibrate) d = d or Notification.DEFAULT_VIBRATE
            setDefaults(d); setPriority(Notification.PRIORITY_HIGH)
        }
        b.setSmallIcon(R.drawable.ic_notification).setContentTitle(title).setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setAutoCancel(true).setContentIntent(pi)
        if (Palette.colorMode) b.setColor(Palette.TURNIP_PURPLE)
        ctx.getSystemService(NotificationManager::class.java).notify(id, b.build())
    }

    private fun body(ctx: Context, m: Msg): String {
        if (!Prefs.get(ctx).notifyPreview) return "new message"
        if (m.text.isNotBlank()) return m.text
        if (m.sticker != null) return "sent a sticker"
        return if (m.hasImg) "sent a picture" else "new message"
    }

    /** Do not disturb, or quiet hours: nothing pings. */
    private fun hushed(p: Prefs) = State.statusPref == "dnd" || p.inQuietHours()

    /** While turnip is open, messages show as turnip's own pop-up banner instead of a phone notification. */
    private fun inApp(p: Prefs, title: String, text: String, from: User, sound: String = "message", open: (BaseActivity) -> Unit): Boolean {
        if (!p.inAppBanners || Popup.current == null) return false
        Popup.message(title, text, from, open)
        Popup.current?.let { Sounds.play(it, sound) }
        return true
    }

    fun dm(ctx: Context, from: User, m: Msg) {
        val p = Prefs.get(ctx); if (!p.notifyDms || hushed(p)) return
        if (inApp(p, from.name, body(ctx, m), from) { it.startActivity(ChatActivity.dmIntent(it, from.u)) }) return
        post(ctx, ("dm" + from.u).hashCode(), from.name, body(ctx, m), ChatActivity.dmIntent(ctx, from.u), CH_MSG)
    }

    fun channel(ctx: Context, s: Server, ch: Channel?, from: User, m: Msg, mention: Boolean) {
        if (ch == null) return
        val p = Prefs.get(ctx); if (hushed(p)) return
        if ((p.serverMuted(s.id) || p.channelMuted(ch.id)) && !mention) return
        if (!(p.notifyAll || (mention && p.notifyMentions))) return
        if (inApp(p, "${from.name} in #${ch.name}", body(ctx, m), from, if (mention) "mention" else "message") { it.startActivity(ChatActivity.channelIntent(it, ch.id)) }) return
        post(ctx, ("ch" + ch.id).hashCode(), "${from.name} in #${ch.name}", (if (p.notifyPreview) "${s.name}: " else "") + body(ctx, m),
            ChatActivity.channelIntent(ctx, ch.id), CH_MSG)
    }

    fun request(ctx: Context, from: User) {
        val p = Prefs.get(ctx); if (!p.notifyRequests || hushed(p)) return
        if (inApp(p, "friend request", "${from.name} (@${from.u}) wants to be friends", from) { Sheets.profile(it, from.u) }) return
        post(ctx, ("rq" + from.u).hashCode(), "friend request", "${from.name} (@${from.u}) wants to be friends",
            Intent(ctx, HomeActivity::class.java).putExtra("tab", "received"), CH_REQ)
    }

    fun clear(ctx: Context, convId: String) {
        val key = if (convId.startsWith("dm:")) "dm" + convId.removePrefix("dm:").split("|").first { it != State.myName } else "ch" + convId.removePrefix("ch:")
        ctx.getSystemService(NotificationManager::class.java).cancel(key.hashCode())
    }
}
