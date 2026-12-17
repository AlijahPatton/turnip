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
import android.content.Intent
import org.webrtc.SurfaceViewRenderer
import org.webrtc.VideoTrack

/** Page 8 of the design: a voice channel with everyone's avatar and the call controls along the bottom. */
class VoiceActivity : BaseActivity() {
    private lateinit var cid: String
    private lateinit var title: TextView
    private lateinit var grid: GridLayout
    private lateinit var controls: LinearLayout
    private lateinit var topBar: LinearLayout
    private val avatars = HashMap<String, AvatarView>()
    private var speaker = true
    private val onState: (String) -> Unit = { t -> if (t == "voice" || t == "servers" || t == "profile") render() }
    private val onVoice: () -> Unit = { render() }
    private val onRtc: () -> Unit = { render() }
    /** Video views, kept between redraws so pictures don't blink. */
    private val videos = HashMap<String, Pair<SurfaceViewRenderer, VideoTrack>>()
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
        topBar = top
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
        State.listen(onState); Voice.listen(onVoice); Rtc.listen(onRtc)
        if (Voice.channelId == cid) Rtc.joinVideo(this, cid)
        render(); grid.post(pulse)
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (Voice.channelId == cid && (Rtc.camOn || Rtc.sharing || videos.isNotEmpty())) CallTools.enterPip(this)
    }

    override fun onPictureInPictureModeChanged(inPip: Boolean, newConfig: android.content.res.Configuration) {
        super.onPictureInPictureModeChanged(inPip, newConfig)
        controls.gone(inPip); topBar.gone(inPip)
    }

    override fun onStop() { super.onStop(); State.unlisten(onState); Voice.unlisten(onVoice); Rtc.unlisten(onRtc); grid.removeCallbacks(pulse) }

    override fun onDestroy() {
        for ((r, t) in videos.values) Rtc.release(r, t)
        videos.clear()
        super.onDestroy()
    }

    private fun videoOf(u: String): VideoTrack? =
        if (!Rtc.videoRoom(cid)) null else if (u == State.myName) Rtc.localVideo else Rtc.remoteVideo(u)

    /** The video view for [u] showing [t], made once and moved between redraws. */
    private fun videoView(u: String, t: VideoTrack): SurfaceViewRenderer? {
        val have = videos[u]
        if (have != null && have.second === t) { (have.first.parent as? android.view.ViewGroup)?.removeView(have.first); return have.first }
        val r = have?.first ?: Rtc.renderer(this, true) ?: return null
        have?.second?.removeSink(r)
        (r.parent as? android.view.ViewGroup)?.removeView(r)
        t.addSink(r); videos[u] = r to t
        return r
    }

    private fun camera() {
        if (Rtc.camOn) { Rtc.stopCamera(); return }
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) { requestPermissions(arrayOf(Manifest.permission.CAMERA), REQ_CAM); return }
        Rtc.joinVideo(this, cid)?.let { toast(it); return }
        Rtc.startCamera(this)?.let { toast(it) }
    }

    @Deprecated("framework callback")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == CallActivity.REQ_SHARE) {
            if (resultCode == RESULT_OK && data != null) { Rtc.joinVideo(this, cid); Rtc.startShare(this, data) } else toast("screen sharing cancelled")
        }
    }

    private fun joinNow() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC); return
        }
        Voice.join(this, cid) { err -> if (err != null) toast(err) else Rtc.joinVideo(this, cid) }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_MIC) {
            if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) joinNow()
            else toast("turnip needs the microphone for voice chat")
        }
        if (requestCode == REQ_CAM) {
            if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) camera() else toast("turnip needs the camera for video")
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
        for (u in videos.keys.toList()) if (videoOf(u) == null) { val (r, t) = videos.remove(u)!!; Rtc.release(r, t) }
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
            if (u != State.myName) tile.setOnLongClickListener { CallTools.volume(this, u); true }
            if (u != State.myName && (Voice.volumes[u] ?: 1f) != 1f) tile.addView(label("${((Voice.volumes[u] ?: 1f) * 100).toInt()}%", 11f, Fonts.monoBold(this), Palette.TEXT_MUTED), lp(WRAP, WRAP))
            avatars[u] = av
            val vt = videoOf(u)
            val vv = vt?.let { videoView(u, it) }
            if (vv != null) {
                tile.setPadding(dp(6), dp(6), dp(6), dp(10))
                vv.setMirror(u == State.myName && Rtc.camOn && !Rtc.sharing && Rtc.front)
                val w = if (people.size == 1) cellW * 2 - dp(24) else cellW - dp(24)
                tile.addView(vv, lp(w, w * 4 / 3))
            } else tile.addView(av, lp(dp(if (big) 110 else 76), dp(if (big) 110 else 76)))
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
            controls.addView(iconButton(res, desc, fg, 24, 50) { f() }.apply { background = pressable(oval(bg)) }, lp(dp(50), dp(50)).margins(l = dp(4), r = dp(4)))
        }
        if (!here) {
            val join = primaryButton(if (Voice.active) "switch to this voice chat" else "join voice")
            join.setOnClickListener { joinNow() }
            controls.addView(join, lp(MATCH, WRAP).margins(l = dp(8), r = dp(8)))
            return
        }
        ctl(R.drawable.ic_call_end, "leave", Palette.RED) { Voice.leave(); finish() }
        if (prefs.pushToTalk) {
            // hold to talk: the mic is on only while a finger is on the button
            val talk = label(if (Voice.muted) "hold to talk" else "talking", 14f, Fonts.bold(this), if (Voice.muted) Palette.WHITE else Palette.ON_ACCENT).apply {
                gravity = Gravity.CENTER; background = rounded(if (Voice.muted) Palette.PANEL_HI else Palette.ACCENT, dp(25).toFloat())
                contentDescription = "hold to talk"
                setOnTouchListener { v, e ->
                    when (e.actionMasked) {
                        android.view.MotionEvent.ACTION_DOWN -> { if (Voice.deafened) Voice.setDeafened(false); Voice.setMuted(false); v.performClick() }
                        android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> Voice.setMuted(true)
                    }
                    true
                }
            }
            controls.addView(talk, lp(dp(120), dp(50)).margins(l = dp(4), r = dp(4)))
        } else ctl(if (Voice.muted) R.drawable.ic_mic_off else R.drawable.ic_mic, if (Voice.muted) "unmute" else "mute", if (Voice.muted) Palette.WHITE else Palette.PANEL_HI, if (Voice.muted) Palette.BLACK else Palette.WHITE) {
            if (Voice.deafened) Voice.setDeafened(false)
            Voice.setMuted(!Voice.muted)
        }
        ctl(if (Voice.deafened) R.drawable.ic_headset_off else R.drawable.ic_headphones, if (Voice.deafened) "undeafen" else "deafen", if (Voice.deafened) Palette.WHITE else Palette.PANEL_HI, if (Voice.deafened) Palette.BLACK else Palette.WHITE) { Voice.setDeafened(!Voice.deafened) }
        ctl(if (Rtc.camOn) R.drawable.ic_videocam else R.drawable.ic_videocam_off, if (Rtc.camOn) "turn camera off" else "turn camera on", if (Rtc.camOn) Palette.WHITE else Palette.PANEL_HI, if (Rtc.camOn) Palette.BLACK else Palette.WHITE) { camera() }
        ctl(if (Rtc.sharing) R.drawable.ic_stop_screen_share else R.drawable.ic_screen_share, if (Rtc.sharing) "stop sharing" else "share screen", if (Rtc.sharing) Palette.WHITE else Palette.PANEL_HI, if (Rtc.sharing) Palette.BLACK else Palette.WHITE) {
            if (Rtc.call != Rtc.Call.NONE) toast("you're in a call") else CallActivity.share(this)
        }
        ctl(R.drawable.ic_more_vert, "more", Palette.PANEL_HI) {
            val items = arrayListOf("invite people", "voice settings", if (speaker) "use earpiece" else "use speaker")
            if (Rtc.camOn) items.add("flip camera")
            dialog().setItems(items.toTypedArray()) { _, i ->
                if (i == 2) { speaker = !speaker; Voice.setSpeaker(speaker); toast(if (speaker) "speaker on" else "earpiece"); render() }
                else if (i == 3) Rtc.flipCamera()
                else if (i == 0) { s.invite?.let { code -> (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager).setPrimaryClip(android.content.ClipData.newPlainText("invite", code)); toast("invite code copied") } }
                else startActivity(android.content.Intent(this, SettingsActivity::class.java).putExtra("section", "voice"))
            }.show()
        }
    }

    companion object { private const val REQ_MIC = 21; private const val REQ_CAM = 22 }
}
