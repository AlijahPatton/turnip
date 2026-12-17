package app.turnip

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import org.webrtc.SurfaceViewRenderer
import org.webrtc.VideoTrack

/** A call with one person: ringing, then their video full screen with yours in the corner, and the call buttons. */
class CallActivity : BaseActivity() {
    private lateinit var root: FrameLayout
    private lateinit var info: LinearLayout
    private lateinit var avatar: AvatarView
    private lateinit var name: TextView
    private lateinit var status: TextView
    private lateinit var controls: LinearLayout
    private var remoteView: SurfaceViewRenderer? = null
    private var remoteTrack: VideoTrack? = null
    private var localView: SurfaceViewRenderer? = null
    private var localTrack: VideoTrack? = null
    private var closing = false
    private val onRtc: () -> Unit = { render() }
    private val tick = object : Runnable {
        override fun run() { showStatus(); root.postDelayed(this, 1000) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (Rtc.call == Rtc.Call.NONE) { finish(); return }
        root = FrameLayout(this).apply { setBackgroundColor(0xFF000000.toInt()) }
        info = vertical().apply { gravity = Gravity.CENTER_HORIZONTAL; setPadding(dp(24), dp(90), dp(24), dp(24)) }
        avatar = AvatarView(this)
        info.addView(avatar, lp(dp(128), dp(128)))
        name = label("", 24f, Fonts.bold(this)).apply { gravity = Gravity.CENTER }
        info.addView(name, lp().margins(t = dp(18)))
        status = label("", 15f, Fonts.regular(this), Palette.TEXT_DIM).apply { gravity = Gravity.CENTER }
        info.addView(status, lp().margins(t = dp(6)))
        root.addView(info, flp(MATCH, WRAP, Gravity.TOP))
        controls = horizontal().apply { gravity = Gravity.CENTER; setPadding(dp(10), dp(14), dp(10), dp(34)) }
        root.addView(controls, flp(MATCH, WRAP, Gravity.BOTTOM))
        setContentView(root)
    }

    override fun onStart() { super.onStart(); Rtc.listen(onRtc); render(); root.post(tick) }
    override fun onStop() { super.onStop(); Rtc.unlisten(onRtc); root.removeCallbacks(tick) }

    override fun onDestroy() {
        remoteView?.let { Rtc.release(it, remoteTrack) }; localView?.let { Rtc.release(it, localTrack) }
        remoteView = null; localView = null
        super.onDestroy()
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (Rtc.call == Rtc.Call.LIVE) CallTools.enterPip(this)
    }

    override fun onPictureInPictureModeChanged(inPip: Boolean, newConfig: android.content.res.Configuration) {
        super.onPictureInPictureModeChanged(inPip, newConfig)
        controls.gone(inPip); localView?.gone(inPip || localTrack == null)
        info.scaleX = if (inPip) 0.5f else 1f; info.scaleY = info.scaleX
    }

    private fun showStatus() {
        status.text = when (Rtc.call) {
            Rtc.Call.OUTGOING -> if (Rtc.withVideo) "video calling..." else "calling..."
            Rtc.Call.INCOMING -> if (Rtc.withVideo) "wants to video call" else "is calling you"
            Rtc.Call.CONNECTING -> "connecting..."
            Rtc.Call.LIVE -> { val s = (System.currentTimeMillis() - Rtc.startedAt) / 1000; "%d:%02d".format(s / 60, s % 60) + if (Rtc.sharing) " · sharing your screen" else "" }
            Rtc.Call.NONE -> Rtc.lastEnd ?: "call ended"
        }
    }

    private fun render() {
        if (Rtc.call == Rtc.Call.NONE) {
            showStatus(); controls.removeAllViews(); bind()
            if (!closing) { closing = true; root.postDelayed({ finish() }, 1400) }
            return
        }
        val u = Rtc.other?.let { State.user(it) }
        avatar.user = u; name.text = u?.name ?: ""
        avatar.setOnLongClickListener { Rtc.other?.let { CallTools.volume(this, it) }; true }
        showStatus(); bind(); buttons()
    }

    /** Puts their video and yours on screen, or takes it off. */
    private fun bind() {
        val rt = if (Rtc.call == Rtc.Call.NONE) null else Rtc.other?.let { Rtc.remoteVideo(it) }
        if (rt !== remoteTrack) {
            remoteView?.let { v -> remoteTrack?.removeSink(v); v.clearImage() }
            remoteTrack = rt
            if (rt != null) {
                val v = remoteView ?: Rtc.renderer(this, true)?.also { remoteView = it; root.addView(it, 0, flp(MATCH, MATCH)) }
                v?.let { rt.addSink(it) }
            }
        }
        remoteView?.gone(rt == null)
        info.alpha = if (rt != null) 0f else 1f
        val lt = if (Rtc.call == Rtc.Call.NONE) null else Rtc.localVideo
        if (lt !== localTrack) {
            localView?.let { v -> localTrack?.removeSink(v); v.clearImage() }
            localTrack = lt
            if (lt != null) {
                val v = localView ?: Rtc.renderer(this, true)?.also {
                    localView = it; it.setZOrderMediaOverlay(true)
                    root.addView(it, flp(dp(108), dp(150), Gravity.TOP or Gravity.END).apply { setMargins(0, dp(36), dp(14), 0) })
                }
                v?.let { lt.addSink(it) }
            }
        }
        localView?.setMirror(Rtc.camOn && !Rtc.sharing && Rtc.front)
        localView?.gone(lt == null)
    }

    private fun buttons() {
        controls.removeAllViews()
        fun ctl(res: Int, desc: String, bg: Int, fg: Int = Palette.WHITE, size: Int = 56, f: () -> Unit) {
            controls.addView(iconButton(res, desc, fg, 26, size) { f() }.apply { background = pressable(oval(bg)) }, lp(dp(size), dp(size)).margins(l = dp(6), r = dp(6)))
        }
        if (Rtc.call == Rtc.Call.INCOMING) {
            ctl(R.drawable.ic_call_end, "decline", Palette.RED, size = 70) { Rtc.decline() }
            controls.addView(View(this), lp(dp(60), 1))
            ctl(if (Rtc.withVideo) R.drawable.ic_videocam else R.drawable.ic_call, "answer", Palette.GREEN, size = 70) { answer() }
            return
        }
        val off = 0x33FFFFFF
        ctl(if (Rtc.micOn) R.drawable.ic_mic else R.drawable.ic_mic_off, if (Rtc.micOn) "mute" else "unmute", if (Rtc.micOn) off else Palette.WHITE, if (Rtc.micOn) Palette.WHITE else 0xFF000000.toInt()) { Rtc.setMic(!Rtc.micOn) }
        ctl(if (Rtc.camOn) R.drawable.ic_videocam else R.drawable.ic_videocam_off, if (Rtc.camOn) "turn camera off" else "turn camera on", if (Rtc.camOn) Palette.WHITE else off, if (Rtc.camOn) 0xFF000000.toInt() else Palette.WHITE) { camera() }
        if (Rtc.camOn) ctl(R.drawable.ic_cameraswitch, "flip camera", off) { Rtc.flipCamera() }
        ctl(if (Rtc.sharing) R.drawable.ic_stop_screen_share else R.drawable.ic_screen_share, if (Rtc.sharing) "stop sharing" else "share screen", if (Rtc.sharing) Palette.WHITE else off, if (Rtc.sharing) 0xFF000000.toInt() else Palette.WHITE) { share(this) }
        ctl(R.drawable.ic_volume_up, if (Rtc.speaker) "use earpiece" else "use speaker", if (Rtc.speaker) Palette.WHITE else off, if (Rtc.speaker) 0xFF000000.toInt() else Palette.WHITE) { Rtc.setSpeaker(!Rtc.speaker) }
        if (android.os.Build.VERSION.SDK_INT >= 26 && prefs.pip) ctl(R.drawable.ic_picture_in_picture, "small window", off) { CallTools.enterPip(this) }
        ctl(R.drawable.ic_call_end, "hang up", Palette.RED) { Rtc.hangUp() }
    }

    private fun answer() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED ||
            (Rtc.withVideo && !prefs.callCameraOff && checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED)) {
            val want = if (Rtc.withVideo && !prefs.callCameraOff) arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA) else arrayOf(Manifest.permission.RECORD_AUDIO)
            requestPermissions(want, REQ_ANSWER); return
        }
        Rtc.accept(this)
    }

    private fun camera() {
        if (Rtc.camOn) { Rtc.stopCamera(); return }
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) { requestPermissions(arrayOf(Manifest.permission.CAMERA), REQ_CAM); return }
        Rtc.startCamera(this)?.let { toast(it) }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        when (requestCode) {
            REQ_ANSWER -> if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) Rtc.accept(this) else toast("turnip needs the microphone to answer calls")
            REQ_CAM -> if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) Rtc.startCamera(this)?.let { toast(it) } else toast("turnip needs the camera for video")
        }
    }

    @Deprecated("framework callback")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_SHARE) { if (resultCode == RESULT_OK && data != null) Rtc.startShare(this, data) else toast("screen sharing cancelled") }
    }

    companion object {
        private const val REQ_ANSWER = 61
        private const val REQ_CAM = 62
        const val REQ_SHARE = 63

        /** Starts or stops sharing the screen. Android asks first with its own box. */
        fun share(a: BaseActivity) {
            if (Rtc.sharing) { Rtc.stopShare(); return }
            val mpm = a.getSystemService(MediaProjectionManager::class.java)
            try { a.startActivityForResult(mpm.createScreenCaptureIntent(), REQ_SHARE) } catch (e: Exception) { a.toast("this phone can't share its screen") }
        }

        /** Calls someone from a chat, asking for the microphone (and camera) first. */
        fun start(a: BaseActivity, u: String, video: Boolean, reqCode: Int) {
            val need = ArrayList<String>()
            if (a.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) need.add(Manifest.permission.RECORD_AUDIO)
            if (video && !a.prefs.callCameraOff && a.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) need.add(Manifest.permission.CAMERA)
            if (need.isNotEmpty()) { a.requestPermissions(need.toTypedArray(), reqCode); return }
            Rtc.startCall(a, u, video)?.let { a.toast(it) }
        }
    }
}
