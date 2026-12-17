package app.turnip

import android.content.ComponentName
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager

/** Settings kept on this phone. Account settings (profile, privacy) live on the server instead. */
class Prefs private constructor(ctx: Context) {
    private val sp: SharedPreferences = ctx.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)

    init { if (sp.contains("server_url")) sp.edit().remove("server_url").apply() } // older versions kept a typed address

    private fun b(k: String, d: Boolean) = sp.getBoolean(k, d)
    private fun s(k: String, d: String) = sp.getString(k, d) ?: d
    fun set(k: String, v: Boolean) = sp.edit().putBoolean(k, v).apply()
    fun set(k: String, v: String) = sp.edit().putString(k, v).apply()
    fun bool(k: String, d: Boolean = false) = b(k, d)
    fun str(k: String, d: String = "") = s(k, d)

    // connection (the server address is built into the app and never shown)
    var token: String?
        get() = sp.getString("token", null)
        set(v) { sp.edit().putString("token", v).apply() }
    var lastUser: String
        get() = s("last_user", "")
        set(v) = set("last_user", v)

    // appearance
    val colorMode get() = b("color_mode", false)
    val theme get() = s("theme", "dark")               // dark | black | midnight | forest | plum | ocean | rose | sand
    /** moving banner backgrounds on profiles and servers that have them on */
    val animBanners get() = b("animate_banners", true) && motion != "off"
    val textScale: Float get() = when (s("text_size", "normal")) { "small" -> 0.9f; "large" -> 1.12f; "huge" -> 1.25f; else -> 1f }
    val compact get() = b("compact", false)
    val time24 get() = b("time24", false)
    val showAvatars get() = b("show_avatars", true)
    val reduceMotion get() = b("reduce_motion", false)
    /** turnip's own screen and pop-up animations: "turnip", "quick" or "off" */
    val motion get() = if (reduceMotion) "off" else s("motion", "turnip")
    val showBanners get() = b("show_banners", true)
    val roleColors get() = b("role_colors", true)
    val showBadges get() = b("show_badges", true)
    val roundAvatars get() = b("round_avatars", true)

    // chat
    val enterSends get() = b("enter_sends", false)
    val sendTyping get() = b("send_typing", true)
    val showTyping get() = b("show_typing", true)
    val showImages get() = b("show_images", true)
    val confirmDelete get() = b("confirm_delete", true)
    val showEdited get() = b("show_edited", true)
    val customEmojis get() = b("custom_emojis", true)
    val showStickers get() = b("show_stickers", true)
    val bigEmoji get() = b("big_emoji", true)
    val inviteLinks get() = b("invite_links", true)
    /** draw emoji everywhere with Twemoji instead of the phone's own emoji */
    val turnipEmoji get() = b("turnip_emoji", true)
    val animateStickers get() = b("animate_stickers", true) && motion != "off"
    /** the quick reactions shown when you long-press a message */
    val quickReactions: List<String> get() = s("quick_reactions", "👍 ❤️ 😂 😮 😢 🔥").split(' ').filter { it.isNotEmpty() }.take(6)
    val showReactions get() = b("show_reactions", true)
    /** open the photo editor after picking a picture */
    val photoEditor get() = b("photo_editor", true)
    /** The emoji picked most recently, newest first (up to 24). */
    val recentEmoji: List<String> get() = s("recent_emoji", "").split('\u0001').filter { it.isNotEmpty() }
    fun addRecentEmoji(e: String) = set("recent_emoji", (listOf(e) + recentEmoji.filter { it != e }).take(24).joinToString("\u0001"))

    // sounds
    /** turnip | bubbles | retro | chimes | off */
    val soundPack get() = s("sound_pack", "turnip")
    val soundVolume: Float get() = when (s("sound_volume", "normal")) { "soft" -> 0.35f; "loud" -> 1f; else -> 0.65f }
    val soundSent get() = b("sound_sent", true)
    val soundVoice get() = b("sound_voice", true)
    val soundCalls get() = b("sound_calls", true)

    // calls
    /** low | normal | high */
    val videoQuality get() = s("video_quality", "normal")
    val callCameraOff get() = b("call_camera_off", false)
    val frontCamera get() = b("front_camera", true)
    val allowCalls get() = b("allow_calls", true)

    // notifications
    val notifyDms get() = b("notify_dms", true)
    val notifyMentions get() = b("notify_mentions", true)
    val notifyAll get() = b("notify_all", false)
    val notifyRequests get() = b("notify_requests", true)
    val notifySound get() = b("notify_sound", true)
    val notifyVibrate get() = b("notify_vibrate", true)
    val notifyPreview get() = b("notify_preview", true)
    /** pop-ups inside turnip while it's open, instead of phone notifications */
    val inAppBanners get() = b("in_app_banners", true)
    val popupTop get() = s("popup_place", "top") == "top"
    val popupLong get() = s("popup_time", "normal") == "long"
    val popupSound get() = b("popup_haptic", true)
    val quietHours get() = b("quiet_hours", false)
    val quietFrom get() = s("quiet_from", "22").toIntOrNull() ?: 22
    val quietTo get() = s("quiet_to", "7").toIntOrNull() ?: 7
    fun inQuietHours(): Boolean {
        if (!quietHours) return false
        val h = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
        return if (quietFrom <= quietTo) h in quietFrom until quietTo else h >= quietFrom || h < quietTo
    }
    fun serverMuted(id: String) = b("mute_$id", false)
    fun channelMuted(id: String) = b("mute_ch_$id", false)
    var seenAnnounce: String
        get() = s("seen_announce", "")
        set(v) = set("seen_announce", v)
    /** the newest update notice the person closed, so it isn't shown again */
    var skippedUpdate: String
        get() = s("skipped_update", "")
        set(v) = set("skipped_update", v)
    val updateNotices get() = b("update_notices", true)
    /** the welcome tour, shown once on a new install */
    var seenTour: Boolean
        get() = b("seen_tour", false)
        set(v) = set("seen_tour", v)

    // advanced
    val devMode get() = b("dev_mode", false)

    // voice
    val startMuted get() = b("start_muted", false)
    val speakerphone get() = b("speakerphone", true)
    val noiseSuppression get() = b("noise_suppression", true)
    val echoCancel get() = b("echo_cancel", true)
    val autoGain get() = b("auto_gain", true)
    val keepScreenOn get() = b("keep_screen_on", true)
    /** share the sound playing on the phone along with the screen (Android 10 and newer) */
    val shareAudio get() = b("share_audio", true)
    /** keep a small call window when you leave the app */
    val pip get() = b("pip", true)
    /** voice channels: talk only while you hold the button */
    val pushToTalk get() = b("push_to_talk", false)
    /** how loud each person is for you, 0 to 2 (1 is normal) */
    fun volumeOf(u: String): Float = sp.getFloat("vol_$u", 1f)
    fun setVolume(u: String, v: Float) = sp.edit().putFloat("vol_$u", v).apply()

    companion object {
        /** The turnip server on Cloudflare, put in by the GitHub build. Stored scrambled, and never shown in the app. */
        internal val SERVER: String by lazy {
            val blob = BuildConfig.SERVER_BLOB; val mix = "turnip/sprout"
            String(ByteArray(blob.length / 2) { i -> ((blob.substring(i * 2, i * 2 + 2).toInt(16) xor mix[i % mix.length].code xor (i * 37)) and 0xFF).toByte() })
        }
        @Volatile private var inst: Prefs? = null
        fun get(ctx: Context): Prefs = inst ?: synchronized(this) { inst ?: Prefs(ctx).also { inst = it } }
    }
}

/**
 * Swaps the home screen icon. The manifest has two launcher entries pointing at the welcome screen:
 * LauncherWhite (the plain white turnip) and LauncherColor (purple and green). Only one is enabled.
 */
object IconSwitcher {
    private const val WHITE = "app.turnip.LauncherWhite"
    private const val COLOR = "app.turnip.LauncherColor"

    fun apply(ctx: Context, color: Boolean) {
        val pm = ctx.packageManager
        val on = ComponentName(ctx.packageName, if (color) COLOR else WHITE)
        val off = ComponentName(ctx.packageName, if (color) WHITE else COLOR)
        pm.setComponentEnabledSetting(on, PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP)
        pm.setComponentEnabledSetting(off, PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP)
    }
}
