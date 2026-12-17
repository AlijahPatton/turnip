package app.turnip

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** Page 8 of the design: a voice channel with everyone's avatar and the call controls along the bottom. */
class VoiceActivity : BaseActivity() {
    private lateinit var cid: String
    private lateinit var title: TextView
    private lateinit var grid: GridLayout
    private lateinit var controls: LinearLayout
    private val avatars = HashMap<String, AvatarView>()
    private var speaker = true
    private val onState: (String) -> Unit = { t -> if (t == "voice" || t == "servers" || t == "profile") render() }
    private val onVoice: () -> Unit = { render() }
    private val pulse = object : Runnable {
        override fun run() {
            val now = System.currentTimeMillis()
            for ((u, v) in avatars) v.speaking = Voice.channelId == cid && now - (Voice.speakingAt[if (u == State.myName) "me" else u] ?: 0) < 350
            grid.postDelayed(this, 120)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (prefs.token == null) return
        cid = intent.getStringExtra("cid") ?: run { finish(); return }
        speaker = prefs.speakerphone
        val root = vertical().apply { setBackgroundColor(Palette.BLACK) }
        val top = horizontal().apply { setPadding(dp(4), dp(6), dp(8), dp(6)) }
        top.addIcon(iconButton(R.drawable.ic_arrow_back, "back") { finish() })
        title = label("", 17f, Fonts.bold(this))
        top.addView(title, lp(0, WRAP, 1f).margins(l = dp(4)))
        top.addIcon(iconButton(R.drawable.ic_chat, "open chat") { State.serverOfChannel(cid)?.channels?.firstOrNull { !it.isVoice }?.let { startActivity(ChatActivity.channelIntent(this, it.id)) } })
        root.addView(top, lp())
        grid = GridLayout(this).apply { columnCount = 2; setPadding(dp(12), dp(12), dp(12), dp(12)); useDefaultMargins = false }
        root.addView(ScrollView(this).apply { addView(grid) }, lp(MATCH, 0, 1f))
        controls = horizontal().apply { gravity = Gravity.CENTER; setPadding(dp(12), dp(14), dp(12), dp(22)) }
        root.addView(controls, lp())
        setContentView(root)
        keepScreenOn(prefs.keepScreenOn)
    }

    override fun onStart() {
        super.onStart()
        State.listen(onState); Voice.listen(onVoice)
        render(); grid.post(pulse)
    }

    override fun onStop() { super.onStop(); State.unlisten(onState); Voice.unlisten(onVoice); grid.removeCallbacks(pulse) }

    private fun joinNow() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC); return
        }
        Voice.join(this, cid) { err -> if (err != null) toast(err) }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_MIC) {
            if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) joinNow()
            else toast("turnip needs the microphone for voice chat")
        }
    }

    private fun render() {
        val s = State.serverOfChannel(cid)
        val ch = s?.channels?.firstOrNull { it.id == cid }
        if (s == null || ch == null) { title.text = "voice chat"; return }
        val people = s.voice[cid] ?: emptyList()
        title.text = "${ch.name} - ${people.size} online"
        val here = Voice.channelId == cid

        grid.removeAllViews(); avatars.clear()
        val cellW = (resources.displayMetrics.widthPixels - dp(24)) / 2
        if (people.isEmpty()) {
            val v = vertical().apply { gravity = Gravity.CENTER_HORIZONTAL; setPadding(dp(16), dp(60), dp(16), dp(16)) }
            v.addView(icon(R.drawable.ic_headphones, Palette.TEXT_MUTED, 48, 64), lp(dp(64), dp(64)))
            v.addView(label("no one's here yet", 16f, Fonts.bold(this)).apply { gravity = Gravity.CENTER }, lp().margins(t = dp(10)))
            v.addView(label("join and your friends will see you in ${ch.name}.", 13f, Fonts.regular(this), Palette.TEXT_MUTED).apply { gravity = Gravity.CENTER }, lp().margins(t = dp(4)))
            grid.addView(v, GridLayout.LayoutParams().apply { width = cellW * 2; columnSpec = GridLayout.spec(0, 2) })
        }
        for (u in people) {
            val user = State.user(u)
            val tile = vertical().apply { gravity = Gravity.CENTER_HORIZONTAL; setPadding(dp(8), dp(16), dp(8), dp(14)); background = rounded(Palette.PANEL, dp(16).toFloat()) }
            val big = people.size <= 2
            val av = AvatarView(this).apply { this.user = user; isClickable = true; setOnClickListener { Sheets.profile(this@VoiceActivity, u) } }
            avatars[u] = av
            tile.addView(av, lp(dp(if (big) 110 else 76), dp(if (big) 110 else 76)))
            val nameRow = horizontal().apply { gravity = Gravity.CENTER }
            nameRow.addView(label(user.name, 14f, Fonts.bold(this)).apply { setSingleLine() }, lp(WRAP, WRAP))
            val m = if (u == State.myName) Voice.muted else Voice.remoteMuted[u] == true
            val d = if (u == State.myName) Voice.deafened else Voice.remoteDeaf[u] == true
            if (m) nameRow.addIcon(icon(R.drawable.ic_mic_off, Palette.RED, 16, 22), 22)
            if (d) nameRow.addIcon(icon(R.drawable.ic_headset_off, Palette.RED, 16, 22), 22)
            tile.addView(nameRow, lp().margins(t = dp(10)))
            val lpg = GridLayout.LayoutParams().apply {
                width = if (people.size == 1) cellW * 2 - dp(12) else cellW - dp(12); setMargins(dp(6), dp(6), dp(6), dp(6))
                if (people.size == 1) columnSpec = GridLayout.spec(0, 2)
            }
            grid.addView(tile, lpg)
        }

        controls.removeAllViews()
        fun ctl(res: Int, desc: String, bg: Int, fg: Int = Palette.WHITE, f: () -> Unit) {
            controls.addView(iconButton(res, desc, fg, 26, 58) { f() }.apply { background = pressable(oval(bg)) }, lp(dp(58), dp(58)).margins(l = dp(7), r = dp(7)))
        }
        if (!here) {
            val join = primaryButton(if (Voice.active) "switch to this voice chat" else "join voice")
            join.setOnClickListener { joinNow() }
            controls.addView(join, lp(MATCH, WRAP).margins(l = dp(8), r = dp(8)))
            return
        }
        ctl(R.drawable.ic_call_end, "leave", Palette.RED) { Voice.leave(); finish() }
        ctl(if (Voice.muted) R.drawable.ic_mic_off else R.drawable.ic_mic, if (Voice.muted) "unmute" else "mute", if (Voice.muted) Palette.WHITE else Palette.PANEL_HI, if (Voice.muted) Palette.BLACK else Palette.WHITE) {
            if (Voice.deafened) Voice.setDeafened(false)
            Voice.setMuted(!Voice.muted)
        }
        ctl(if (Voice.deafened) R.drawable.ic_headset_off else R.drawable.ic_headphones, if (Voice.deafened) "undeafen" else "deafen", if (Voice.deafened) Palette.WHITE else Palette.PANEL_HI, if (Voice.deafened) Palette.BLACK else Palette.WHITE) { Voice.setDeafened(!Voice.deafened) }
        ctl(R.drawable.ic_volume_up, if (speaker) "use earpiece" else "use speaker", if (speaker) Palette.PANEL_HI else Palette.CHIP) {
            speaker = !speaker; Voice.setSpeaker(speaker); toast(if (speaker) "speaker on" else "earpiece"); render()
        }
        ctl(R.drawable.ic_more_vert, "more", Palette.PANEL_HI) {
            dialog().setItems(arrayOf("invite people", "voice settings")) { _, i ->
                if (i == 0) { s.invite?.let { code -> (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager).setPrimaryClip(android.content.ClipData.newPlainText("invite", code)); toast("invite code copied") } }
                else startActivity(android.content.Intent(this, SettingsActivity::class.java).putExtra("section", "voice"))
            }.show()
        }
    }

    companion object { private const val REQ_MIC = 21 }
}
