package app.turnip

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView

/** Every setting, in sections. A section can be opened directly with the "section" extra. */
class SettingsActivity : BaseActivity() {
    private lateinit var body: LinearLayout
    private var section: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (prefs.token == null) return
        section = intent.getStringExtra("section")
        val root = vertical().apply { setBackgroundColor(Palette.BLACK) }
        root.addView(topBar(section?.let { titleOf(it) } ?: "settings"), lp())
        body = vertical().apply { setPadding(dp(14), dp(4), dp(14), dp(36)) }
        root.addView(ScrollView(this).apply { addView(body) }, lp(MATCH, 0, 1f))
        setContentView(root)
    }

    override fun onStart() { super.onStart(); render() }

    private val sections = listOf(
        "account" to Triple(R.drawable.ic_person, "my account", "profile, key, security question, sign out"),
        "appearance" to Triple(R.drawable.ic_palette, "appearance", "color mode, app icon, 8 themes, text size, animations"),
        "chat" to Triple(R.drawable.ic_chat, "chat", "sending, typing, pictures, timestamps"),
        "notifications" to Triple(R.drawable.ic_notifications, "notifications", "what pings you and how"),
        "privacy" to Triple(R.drawable.ic_shield, "privacy & safety", "status, friend requests, messages, blocked"),
        "voice" to Triple(R.drawable.ic_headphones, "voice", "mic, speaker, noise and echo"),
        "calls" to Triple(R.drawable.ic_videocam, "calls and video", "who can call you, camera, video quality"),
        "sounds" to Triple(R.drawable.ic_music_note, "sounds", "sound pack, volume, ringing"),
        "advanced" to Triple(R.drawable.ic_code, "advanced", "developer mode, saved pictures"),
        "connection" to Triple(R.drawable.ic_dns, "connection", "status and reconnect"),
        "about" to Triple(R.drawable.ic_info, "about", "version, licenses, terms"),
    )
    private fun titleOf(k: String) = sections.firstOrNull { it.first == k }?.second?.second ?: "settings"

    private fun render() {
        body.removeAllViews()
        when (section) {
            null -> main()
            "account" -> account()
            "appearance" -> appearance()
            "chat" -> chat()
            "notifications" -> notifications()
            "privacy" -> privacy()
            "voice" -> voice()
            "calls" -> calls()
            "sounds" -> sounds()
            "connection" -> connection()
            "advanced" -> advanced()
            "about" -> about()
        }
    }

    private fun open(k: String) = startActivity(Intent(this, SettingsActivity::class.java).putExtra("section", k))

    // ---- building blocks ----
    private fun header(t: String) = body.addView(label(t, 12f, Fonts.bold(this), Palette.TEXT_MUTED), lp().margins(l = dp(4), t = dp(22), b = dp(6)))

    private fun card(): LinearLayout = vertical().apply { background = rounded(Palette.PANEL, dp(14).toFloat()) }.also { body.addView(it, lp()) }

    private fun LinearLayout.item(res: Int?, title: String, sub: String? = null, color: Int = Palette.WHITE, end: View? = null, f: (() -> Unit)? = null): LinearLayout {
        if (childCount > 0) addView(View(this@SettingsActivity).apply { setBackgroundColor(Palette.DIVIDER) }, lp(MATCH, 1).margins(l = dp(if (res != null) 50 else 14)))
        val r = horizontal().apply { setPadding(dp(12), dp(if (prefs.compact) 9 else 13), dp(12), dp(if (prefs.compact) 9 else 13)); background = pressable(rounded(0, dp(14).toFloat())); isClickable = f != null; f?.let { g -> setOnClickListener { g() } } }
        if (res != null) r.addIcon(icon(res, color, 20, 26), 26, r = dp(12))
        val t = vertical()
        t.addView(label(title, 15f, Fonts.bold(this@SettingsActivity), color), lp())
        if (!sub.isNullOrEmpty()) t.addView(label(sub, 12.5f, Fonts.regular(this@SettingsActivity), Palette.TEXT_MUTED).apply { setLineSpacing(0f, 1.15f) }, lp().margins(t = dp(2)))
        r.addView(t, lp(0, WRAP, 1f))
        if (end != null) r.addView(end, lp(WRAP, WRAP).margins(l = dp(8)))
        else if (f != null) r.addIcon(icon(R.drawable.ic_chevron_right, Palette.TEXT_MUTED, 20, 24), 24)
        addView(r, lp())
        return r
    }

    private fun LinearLayout.toggle(res: Int?, title: String, sub: String?, key: String, def: Boolean, after: ((Boolean) -> Unit)? = null) {
        val sw = Switch(this@SettingsActivity).apply { isChecked = prefs.bool(key, def); isClickable = false; isFocusable = false }
        item(res, title, sub, end = sw) { sw.isChecked = !sw.isChecked; prefs.set(key, sw.isChecked); after?.invoke(sw.isChecked) }
    }

    private fun LinearLayout.choice(res: Int?, title: String, key: String, def: String, options: List<Pair<String, String>>, after: ((String) -> Unit)? = null) {
        val cur = prefs.str(key, def)
        val value = label(options.firstOrNull { it.first == cur }?.second ?: cur, 13f, Fonts.regular(this@SettingsActivity), Palette.TEXT_DIM)
        item(res, title, null, end = value) {
            dialog().setTitle(title).setSingleChoiceItems(options.map { it.second }.toTypedArray(), options.indexOfFirst { it.first == prefs.str(key, def) }) { d, i ->
                prefs.set(key, options[i].first); d.dismiss(); after?.invoke(options[i].first); render()
            }.show()
        }
    }

    // ---- pages ----
    private fun main() {
        val me = State.me
        val c = card()
        val top = horizontal().apply { setPadding(dp(14), dp(14), dp(14), dp(14)); isClickable = true; background = pressable(rounded(0, dp(14).toFloat())); setOnClickListener { startActivity(Intent(this@SettingsActivity, EditProfileActivity::class.java)) } }
        if (me != null) top.addView(AvatarView(this).apply { user = me; showStatus = true; overrideStatus = State.statusPref }, lp(dp(54), dp(54)))
        val t = vertical()
        t.addView(label(me?.name ?: prefs.lastUser, 18f, Fonts.bold(this)), lp())
        t.addView(label("@${me?.u ?: prefs.lastUser}", 13f, Fonts.mono(this), Palette.TEXT_DIM), lp().margins(t = dp(2)))
        top.addView(t, lp(0, WRAP, 1f).margins(l = dp(12)))
        top.addIcon(icon(R.drawable.ic_edit, Palette.WHITE, 20, 28), 28)
        c.addView(top, lp())
        header("settings")
        val list = card()
        for ((k, v) in sections) list.item(v.first, v.second, v.third) { open(k) }
        body.addView(label("turnip ${BuildConfig.VERSION_NAME}", 12f, Fonts.mono(this), Palette.TEXT_MUTED).apply { gravity = Gravity.CENTER }, lp().margins(t = dp(22)))
    }

    private fun account() {
        header("profile")
        val p = card()
        p.item(R.drawable.ic_brush, "customize my profile", "banner, colours, pattern, picture, pronouns and bio") { startActivity(Intent(this, EditProfileActivity::class.java)) }
        p.item(R.drawable.ic_person, "view my profile") { Sheets.profile(this, State.myName) }
        if (State.me?.isOwner == true) {
            header("turnip owner")
            card().item(R.drawable.ic_crown, "owner tools", "stats, badges, suspensions, explore and announcements", color = Palette.YELLOW) { startActivity(Intent(this, OwnerActivity::class.java)) }
        }
        header("security")
        val s = card()
        s.item(R.drawable.ic_help, "security question", if (State.hasQuestion) State.question ?: "set" else "not set · you can't get a new key without it") {
            startActivity(Intent(this, SecurityQuestionActivity::class.java))
        }
        s.item(R.drawable.ic_key, "get a new security key", "your old key stops working right away") {
            prompt("get a new key", "your current key", message = "type your current key to make a new one.", mono = true, ok = "next") { old ->
                val nk = Keys.newKey()
                Net.call("change_key", "oldKey" to old.trim(), "newKey" to nk) { _, err ->
                    if (err != null) toast(err) else startActivity(Intent(this, KeyActivity::class.java).putExtra(KeyActivity.EXTRA_KEY, nk).putExtra(KeyActivity.EXTRA_NEW, false))
                }
            }
        }
        header("sign out")
        val o = card()
        o.item(R.drawable.ic_logout, "log out", "you'll need your key to log back in") {
            confirm("log out?", "make sure you still have your security key.", "log out") {
                Voice.leave()
                Net.call("logout") { _, _ -> signOutLocal() }
            }
        }
        o.item(R.drawable.ic_logout, "log out everywhere else", "signs out your other phones") {
            confirm("log out everywhere else?", "your other devices will need your key to sign in again.", "log out others") {
                Net.call("logout_all") { _, err -> if (err != null) toast(err) else signOutLocal() }
            }
        }
        header("danger zone")
        card().item(R.drawable.ic_delete, "delete my account", "removes your profile, friends, servers you own and your DMs", color = Palette.RED) {
            prompt("delete your account?", "your security key", message = "this can't be undone. type your key to confirm.", mono = true, ok = "delete forever") { k ->
                Net.call("delete_account", "key" to k.trim()) { _, err -> if (err != null) toast(err) else { toast("account deleted"); prefs.lastUser = ""; signOutLocal() } }
            }
        }
    }

    private fun signOutLocal() {
        prefs.token = null; State.clear(); Net.disconnect(); goWelcome()
    }

    private fun appearance() {
        header("color")
        val c = card()
        c.toggle(R.drawable.ic_palette, "color mode", "purple and green accents. also switches the app icon to the colored turnip.", "color_mode", false) { on ->
            IconSwitcher.apply(this, on)
            toast(if (on) "color mode on. the app icon may take a moment to change." else "color mode off")
            Palette.apply(this); recreate()
        }
        val preview = horizontal().apply { gravity = Gravity.CENTER; setPadding(dp(12), dp(6), dp(12), dp(14)) }
        for ((res, name) in listOf(R.mipmap.ic_launcher to "white", R.mipmap.ic_launcher_color to "color")) {
            val on = (name == "color") == prefs.colorMode
            val v = vertical().apply { gravity = Gravity.CENTER_HORIZONTAL; setPadding(dp(10), dp(8), dp(10), dp(8)); background = rounded(if (on) Palette.PANEL_HI else 0, dp(12).toFloat(), if (on) Palette.ACCENT else 0, if (on) dp(2) else 0) }
            v.addView(android.widget.ImageView(this).apply { setImageResource(res) }, lp(dp(52), dp(52)))
            v.addView(label(name, 12f, Fonts.regular(this), Palette.TEXT_DIM), lp(WRAP, WRAP).margins(t = dp(4)))
            preview.addView(v, lp(WRAP, WRAP).margins(l = dp(8), r = dp(8)))
        }
        c.addView(preview, lp())
        c.choice(R.drawable.ic_dark_mode, "theme", "theme", "dark", Palette.THEMES.map { it.id to it.name }) { Palette.apply(this); recreate() }
        val sw = horizontal().apply { gravity = Gravity.CENTER; setPadding(dp(10), dp(2), dp(10), dp(14)) }
        for (th in Palette.THEMES) {
            val on = th.id == Palette.themeId
            sw.addView(View(this).apply {
                background = android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TL_BR, intArrayOf(th.panelHi, th.black)).apply {
                    shape = android.graphics.drawable.GradientDrawable.OVAL; setStroke(dp(if (on) 3 else 1), if (on) Palette.ACCENT else Palette.DIVIDER)
                }
                contentDescription = th.name; isClickable = true
                setOnClickListener { prefs.set("theme", th.id); Palette.apply(this@SettingsActivity); recreate() }
            }, lp(dp(30), dp(30)).margins(l = dp(4), r = dp(4)))
        }
        c.addView(sw, lp())
        header("text and layout")
        val t = card()
        t.choice(R.drawable.ic_format_size, "text size", "text_size", "normal", listOf("small" to "small", "normal" to "normal", "large" to "large", "huge" to "huge")) { recreate() }
        t.toggle(R.drawable.ic_text_fields, "compact mode", "fits more on screen", "compact", false) { recreate() }
        t.toggle(R.drawable.ic_schedule, "24-hour time", "13:45 instead of 1:45 PM", "time24", false)
        t.toggle(R.drawable.ic_person, "show profile pictures", null, "show_avatars", true)
        t.toggle(R.drawable.ic_mood, "round profile pictures", "turn off for rounded squares", "round_avatars", true)
        t.toggle(R.drawable.ic_visibility_off, "reduce motion", "stops the moving waves, sparkles and screen animations", "reduce_motion", false) { recreate() }
        header("motion")
        val mo = card()
        mo.choice(R.drawable.ic_celebration, "screen animations", "motion", "turnip", listOf("turnip" to "turnip (springy)", "quick" to "quick fades", "off" to "off")) { recreate() }
        mo.toggle(R.drawable.ic_motion_photos_on, "animated backgrounds", "profile and server banners that are set to move", "animate_banners", true)
        mo.toggle(R.drawable.ic_sticker, "moving stickers", "turnip's sticker packs play in chat", "animate_stickers", true)
        header("people and servers")
        val ps = card()
        ps.toggle(R.drawable.ic_image, "show banners", "profile and server banners", "show_banners", true)
        ps.toggle(R.drawable.ic_label, "role colours on names", null, "role_colors", true)
        ps.toggle(R.drawable.ic_crown, "show badges", "on profiles", "show_badges", true)
    }

    private fun chat() {
        header("sending")
        val s = card()
        s.toggle(R.drawable.ic_keyboard, "enter key sends", "turn off to make new lines with enter", "enter_sends", false)
        s.toggle(R.drawable.ic_forum, "show when i'm typing", "lets others see \"you're saying something...\"", "send_typing", true)
        s.toggle(R.drawable.ic_delete, "ask before deleting", null, "confirm_delete", true)
        header("reading")
        val r = card()
        r.toggle(R.drawable.ic_forum, "show when others are typing", null, "show_typing", true)
        r.toggle(R.drawable.ic_image, "show pictures in chat", "turn off to save data", "show_images", true)
        r.toggle(R.drawable.ic_edit, "show (edited) on changed messages", null, "show_edited", true)
        header("emojis, stickers and links")
        val e = card()
        e.toggle(R.drawable.ic_mood, "twemoji", "show every emoji in the flat Twemoji style, the same on every phone, even as you type", "turnip_emoji", true)
        e.toggle(R.drawable.ic_mood, "server emojis", "show :name: as the server's picture", "custom_emojis", true)
        e.toggle(R.drawable.ic_mood, "big emoji", "messages that are only emoji show larger", "big_emoji", true)
        e.toggle(R.drawable.ic_sticker, "show stickers", null, "show_stickers", true)
        e.toggle(R.drawable.ic_add_photo_alternate, "edit pictures before sending", "crop, filters, text and stickers. also for avatars, icons and banners", "photo_editor", true)
        e.toggle(R.drawable.ic_link, "tappable invite links", "turnip invite links in chat open a join popup", "invite_links", true)
        header("reactions")
        val re = card()
        re.toggle(R.drawable.ic_add_reaction, "show reactions", "the emoji people add under messages", "show_reactions", true)
        re.item(R.drawable.ic_add_reaction, "quick reactions", prefs.quickReactions.joinToString("  ")) {
            prompt("quick reactions", "up to 6 emoji, with spaces between them", prefs.quickReactions.joinToString(" ")) { t ->
                val list = t.trim().split(Regex("\\s+")).filter { it.isNotBlank() }.take(6)
                if (list.isEmpty()) toast("add at least one emoji") else { prefs.set("quick_reactions", list.joinToString(" ")); render() }
            }
        }
    }

    private fun notifications() {
        header("ping me for")
        val a = card()
        a.toggle(R.drawable.ic_chat, "direct messages", null, "notify_dms", true)
        a.toggle(R.drawable.ic_alternate_email, "mentions in servers", "when someone says @you or @everyone", "notify_mentions", true)
        a.toggle(R.drawable.ic_forum, "every server message", "can get noisy", "notify_all", false)
        a.toggle(R.drawable.ic_person_add, "friend requests", null, "notify_requests", true)
        header("how")
        val b = card()
        b.toggle(R.drawable.ic_volume_up, "sound", null, "notify_sound", true)
        b.toggle(R.drawable.ic_vibration, "vibrate", null, "notify_vibrate", true)
        b.toggle(R.drawable.ic_visibility_off, "show message text", "turn off to only show who it's from", "notify_preview", true)
        b.item(R.drawable.ic_settings, "phone notification settings", "allow or block turnip's notifications") {
            val i = if (android.os.Build.VERSION.SDK_INT >= 26) Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                else Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:$packageName"))
            try { startActivity(i) } catch (e: Exception) { toast("couldn't open settings") }
        }
        header("turnip pop-ups")
        val pu = card()
        pu.toggle(R.drawable.ic_notifications, "pop-ups inside turnip", "a turnip banner for new messages while the app is open", "in_app_banners", true)
        pu.choice(R.drawable.ic_arrow_up, "where pop-ups show", "popup_place", "top", listOf("top" to "top", "bottom" to "bottom"))
        pu.choice(R.drawable.ic_schedule, "how long they stay", "popup_time", "normal", listOf("normal" to "normal", "long" to "longer"))
        pu.toggle(R.drawable.ic_vibration, "tap when one shows", "a small buzz", "popup_haptic", true)
        pu.item(R.drawable.ic_celebration, "try a pop-up") { Popup.message("turnip", "this is how new messages show up while turnip is open.", State.me) {} }
        header("quiet hours")
        val q = card()
        q.toggle(R.drawable.ic_notifications_off, "quiet hours", "no sounds or phone notifications between these hours", "quiet_hours", false) { render() }
        val hours = (0..23).map { it.toString() to hourWord(it) }
        q.choice(R.drawable.ic_dark_mode, "from", "quiet_from", "22", hours)
        q.choice(R.drawable.ic_schedule, "until", "quiet_to", "7", hours)
        body.addView(label("notifications arrive while turnip is open or running in the background. set your status to do not disturb to mute them.", 12f, Fonts.regular(this), Palette.TEXT_MUTED).apply { setLineSpacing(0f, 1.2f) }, lp().margins(l = dp(4), t = dp(10)))
    }

    private fun privacy() {
        header("status")
        val st = card()
        st.item(R.drawable.ic_person, "my status", HomeActivity.statusWord(if (State.statusPref == "invisible") "offline" else State.statusPref) + if (State.statusPref == "invisible") " (invisible)" else "") { Sheets.status(this) }
        header("who can reach me")
        val w = card()
        w.item(R.drawable.ic_person_add, "friend requests", if (State.privacyRequests == "nobody") "nobody" else "everyone") {
            val opts = arrayOf("everyone", "nobody")
            dialog().setTitle("who can send you friend requests?").setSingleChoiceItems(opts, opts.indexOf(State.privacyRequests)) { d, i ->
                d.dismiss(); Net.call("privacy", "requests" to opts[i]) { r, e -> if (r != null) State.privacyRequests = opts[i]; if (e != null) toast(e); render() }
            }.show()
        }
        w.item(R.drawable.ic_chat, "direct messages", if (State.privacyDms == "everyone") "anyone" else "friends only") {
            val opts = arrayOf("friends", "everyone"); val names = arrayOf("friends only", "anyone")
            dialog().setTitle("who can message you?").setSingleChoiceItems(names, opts.indexOf(State.privacyDms)) { d, i ->
                d.dismiss(); Net.call("privacy", "dms" to opts[i]) { r, e -> if (r != null) State.privacyDms = opts[i]; if (e != null) toast(e); render() }
            }.show()
        }
        header("blocked · ${State.blocked.size}")
        val b = card()
        if (State.blocked.isEmpty()) b.item(R.drawable.ic_block, "no one's blocked", "block people from their profile")
        for (u in State.blocked) b.item(R.drawable.ic_block, State.user(u).name, "@$u", end = label("unblock", 13f, Fonts.bold(this), Palette.ACCENT)) {
            Net.call("unblock", "username" to u) { r, e -> if (r != null) State.blocked = r.getJSONArray("blocked").strings(); if (e != null) toast(e); render() }
        }
        header("on this phone")
        val p = card()
        p.item(R.drawable.ic_delete, "clear saved pictures and messages", "frees memory. they load again from the server.") {
            State.convs.clear(); toast("cleared")
        }
    }

    private fun voice() {
        header("joining")
        val j = card()
        j.toggle(R.drawable.ic_mic_off, "join muted", null, "start_muted", false)
        j.toggle(R.drawable.ic_volume_up, "use speaker", "turn off to use the earpiece", "speakerphone", true)
        j.toggle(R.drawable.ic_visibility_off, "keep screen on in voice", null, "keep_screen_on", true)
        j.toggle(R.drawable.ic_mic, "push to talk", "your mic is on only while you hold the talk button", "push_to_talk", false)
        body.addView(label("long-press someone in a voice chat or a call to make them louder or quieter, just for you.", 12f, Fonts.regular(this), Palette.TEXT_MUTED).apply { setLineSpacing(0f, 1.2f) }, lp().margins(l = dp(4), t = dp(8)))
        header("mic processing")
        val m = card()
        m.toggle(R.drawable.ic_mic, "noise suppression", "cuts background noise", "noise_suppression", true)
        m.toggle(R.drawable.ic_headphones, "echo cancellation", "stops others hearing themselves", "echo_cancel", true)
        m.toggle(R.drawable.ic_volume_up, "automatic volume", "evens out loud and quiet voices", "auto_gain", true)
        m.item(R.drawable.ic_mic, "microphone permission", "allow turnip to use the mic") {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        }
        body.addView(label("changes apply the next time you join a voice chat. voice works while turnip is open.", 12f, Fonts.regular(this), Palette.TEXT_MUTED).apply { setLineSpacing(0f, 1.2f) }, lp().margins(l = dp(4), t = dp(10)))
    }

    private fun calls() {
        header("calls")
        val c = card()
        c.toggle(R.drawable.ic_call, "let friends call me", "when off, or when you're on do not disturb, calls show you as busy", "allow_calls", true)
        c.toggle(R.drawable.ic_videocam_off, "start video calls with camera off", null, "call_camera_off", false)
        c.toggle(R.drawable.ic_cameraswitch, "use the front camera first", null, "front_camera", true)
        c.toggle(R.drawable.ic_picture_in_picture, "small call window", "keeps a video call or voice chat in a little window when you leave turnip (Android 8 and newer)", "pip", true)
        header("screen sharing")
        val sh = card()
        sh.toggle(R.drawable.ic_volume_up, "share sound too", "people hear videos and games you play while you share (Android 10 and newer). some apps don't allow it.", "share_audio", true)
        header("video")
        val v = card()
        v.choice(R.drawable.ic_aspect_ratio, "video quality", "video_quality", "normal", listOf("low" to "low (saves data)", "normal" to "normal", "high" to "high (720p)"))
        v.item(R.drawable.ic_videocam, "camera permission", "allow turnip to use the camera") {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        }
        header("how calls connect")
        val h = card()
        h.item(R.drawable.ic_dns, if (Rtc.relay) "call relay: on" else "call relay: not set up",
            if (Rtc.relay) "calls go through a relay when a network blocks direct connections." else "calls connect phone to phone. a few strict networks (some schools and offices) may block them.")
        body.addView(label("video and screen sharing go straight between phones, so they don't use the server's limits. calls work while turnip is open.", 12f, Fonts.regular(this), Palette.TEXT_MUTED).apply { setLineSpacing(0f, 1.2f) }, lp().margins(l = dp(4), t = dp(10)))
    }

    private fun sounds() {
        header("sound pack")
        val p = card()
        p.choice(R.drawable.ic_music_note, "sound pack", "sound_pack", "turnip", Sounds.PACKS) { Sounds.preload(this); Sounds.play(this, "message") }
        val row = horizontal().apply { setPadding(dp(12), dp(4), dp(12), dp(12)) }
        for (n in listOf("message", "mention", "sent", "join", "popup")) row.addView(label(n, 12.5f, Fonts.bold(this), Palette.TEXT_DIM).apply {
            setPadding(dp(10), dp(7), dp(10), dp(7)); background = pressable(rounded(Palette.CHIP, dp(14).toFloat())); isClickable = true
            setOnClickListener { Sounds.play(this@SettingsActivity, n) }
        }, lp(WRAP, WRAP).margins(r = dp(6)))
        p.addView(android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(row) }, lp())
        p.choice(R.drawable.ic_volume_up, "volume", "sound_volume", "normal", listOf("soft" to "soft", "normal" to "normal", "loud" to "loud")) { Sounds.play(this, "message") }
        header("play a sound when")
        val w = card()
        w.toggle(R.drawable.ic_send, "i send a message", null, "sound_sent", true)
        w.toggle(R.drawable.ic_headphones, "people join or leave my voice chat", null, "sound_voice", true)
        w.toggle(R.drawable.ic_call, "a call rings", null, "sound_calls", true)
        body.addView(label("message sounds play while turnip is open. phone notifications use your phone's notification sound.", 12f, Fonts.regular(this), Palette.TEXT_MUTED).apply { setLineSpacing(0f, 1.2f) }, lp().margins(l = dp(4), t = dp(10)))
    }

    private fun connection() {
        header("server")
        val c = card()
        val state = when (Net.state) { Net.St.READY -> "connected"; Net.St.OFFLINE -> Net.lastError ?: "offline"; else -> "connecting..." }
        c.item(R.drawable.ic_bolt, "status", state)
        c.item(R.drawable.ic_lock, "server address", "hidden. turnip only connects to its own server, and the server checks every request.")
        c.item(R.drawable.ic_refresh, "reconnect now") { Net.reconnectNow(this); toast("reconnecting..."); body.postDelayed({ render() }, 1500) }
    }

    private fun hourWord(h: Int): String = if (prefs.time24) String.format("%02d:00", h) else when (h) { 0 -> "12 AM"; 12 -> "12 PM"; in 1..11 -> "$h AM"; else -> "${h - 12} PM" }

    private fun advanced() {
        header("developer")
        val d = card()
        d.toggle(R.drawable.ic_code, "developer mode", "adds copy id and copy username to menus", "dev_mode", false)
        header("storage")
        val s = card()
        val kb = Assets.size(this) / 1024
        s.item(R.drawable.ic_image, "clear saved emojis, stickers and banners", if (kb > 0) "$kb KB on this phone" else "nothing saved") {
            val freed = Assets.clear(this) / 1024; toast("cleared $freed KB", Popup.Kind.OK); render()
        }
        header("security")
        val sec = card()
        sec.item(R.drawable.ic_lock, "how turnip keeps you safe", "tap to read") {
            dialog().setTitle("how turnip keeps you safe").setMessage(
                "the server checks every request: you have to be signed in, actions are limited per minute, and every change is checked against your roles.\n\n" +
                "turnip never asks for your email, phone number or real name. your key is the only way into your account, so keep it somewhere safe."
            ).setPositiveButton("ok", null).show()
        }
    }

    private fun about() {
        val top = vertical().apply { gravity = Gravity.CENTER_HORIZONTAL; setPadding(0, dp(20), 0, dp(6)) }
        top.addView(LogoView(this, 30f), lp(WRAP, WRAP).margins(t = dp(4)))
        top.addView(label("version ${BuildConfig.VERSION_NAME}", 12f, Fonts.mono(this), Palette.TEXT_MUTED), lp(WRAP, WRAP).margins(t = dp(8)))
        body.addView(top, lp())
        header("turnip")
        val tu = card()
        tu.item(R.drawable.ic_new_releases, "check for updates", "you have ${BuildConfig.VERSION_NAME}") { Updates.check(this) }
        tu.toggle(R.drawable.ic_notifications, "tell me about new versions", null, "update_notices", true)
        tu.item(R.drawable.ic_menu_book, "community guidelines", "what's okay on turnip") { Guide.guidelines(this) }
        tu.item(R.drawable.ic_waving_hand, "show the welcome tour again") { Guide.step(this, 0) }
        header("legal")
        val l = card()
        l.item(R.drawable.ic_info, "terms of service") { dialog().setTitle("terms of service").setMessage(Legal.TERMS).setPositiveButton("ok", null).show() }
        l.item(R.drawable.ic_lock, "privacy policy") { dialog().setTitle("privacy policy").setMessage(Legal.PRIVACY).setPositiveButton("ok", null).show() }
        l.item(R.drawable.ic_text_fields, "open source licenses", "fonts, icons and libraries") {
            dialog().setTitle("open source licenses").setMessage(
                "Atkinson Hyperlegible: SIL Open Font License 1.1, Braille Institute of America.\n\n" +
                "JetBrains Mono: SIL Open Font License 1.1, JetBrains.\n\n" +
                "Fira Code: SIL Open Font License 1.1, Nikita Prokopov and the Fira Code authors.\n\n" +
                "Material Symbols (Rounded): Apache License 2.0, Google.\n\n" +
                "OkHttp and Okio: Apache License 2.0, Square.\n\n" +
                "Twemoji (every emoji in turnip): CC-BY 4.0, Twitter, Inc. and other contributors, from the jdecked/twemoji project. graphics licensed under CC-BY 4.0: https://creativecommons.org/licenses/by/4.0/\n\n" +
                "Fluent Emoji (sticker art): MIT License, Microsoft Corporation. packaged by LobeHub (MIT).\n\n" +
                "emoji-datasource (emoji names and order): MIT License, Cal Henderson.\n\n" +
                "WebRTC (calls, video and screen sharing): BSD 3-Clause License, the WebRTC project authors.\n\n" +
                "stream-webrtc-android: Apache License 2.0, Stream.io.\n\n" +
                "turnip's sound packs were made for turnip.\n\n" +
                "the full license texts come with the app and are in the licenses folder of the source code."
            ).setPositiveButton("ok", null).show()
        }
    }
}
