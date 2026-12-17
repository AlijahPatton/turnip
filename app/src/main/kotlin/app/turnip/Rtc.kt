package app.turnip

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.media.projection.MediaProjection
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.Camera1Enumerator
import org.webrtc.Camera2Enumerator
import org.webrtc.CameraVideoCapturer
import org.webrtc.DataChannel
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.MediaStreamTrack
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RendererCommon
import org.webrtc.RtpReceiver
import org.webrtc.RtpSender
import org.webrtc.RtpTransceiver
import org.webrtc.ScreenCapturerAndroid
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.SurfaceTextureHelper
import org.webrtc.SurfaceViewRenderer
import org.webrtc.VideoCapturer
import org.webrtc.VideoSource
import org.webrtc.VideoTrack
import org.webrtc.audio.JavaAudioDeviceModule

/**
 * Video calls and screen sharing over WebRTC. Phones send video straight to each other; the turnip
 * server only passes the setup notes ("rtc" requests) between people who are allowed to reach each other.
 *
 * One room at a time:
 *  - "dm:a|b": a call with a friend, with voice, camera and screen sharing.
 *  - "vc:<channel>": cameras and screens in a voice channel. Voice there still goes through the
 *    voice relay (Voice.kt); this only adds video between everyone who turns it on.
 * Of each pair, the person whose username sorts first makes the offer, so both never offer at once.
 */
object Rtc {
    enum class Call { NONE, OUTGOING, INCOMING, CONNECTING, LIVE }

    class Peer(val u: String) {
        var pc: PeerConnection? = null
        var videoSender: RtpSender? = null
        var audioSender: RtpSender? = null
        var remoteSet = false
        val pending = ArrayList<IceCandidate>()
        var track: VideoTrack? = null
        var audio: org.webrtc.AudioTrack? = null
        var connected = false
    }

    private val main = Handler(Looper.getMainLooper())
    private var app: Context? = null
    var egl: EglBase? = null; private set
    private var factory: PeerConnectionFactory? = null
    private var adm: JavaAudioDeviceModule? = null
    private var ice: List<PeerConnection.IceServer>? = null
    private var iceAt = 0L
    /** true when the server gave a relay (TURN), so calls also work on strict networks */
    var relay = false; private set

    var room: String? = null; private set
    val peers = LinkedHashMap<String, Peer>()

    // a call with one person
    var call = Call.NONE; private set
    var other: String? = null; private set
    var withVideo = false; private set
    var startedAt = 0L; private set
    var lastEnd: String? = null; private set

    // what this phone sends
    var micOn = true; private set
    var camOn = false; private set
    var sharing = false; private set
    var front = true; private set
    var speaker = true; private set
    private var audioSource: AudioSource? = null
    private var audioTrack: AudioTrack? = null
    private var camCapturer: VideoCapturer? = null
    private var camHelper: SurfaceTextureHelper? = null
    private var camSource: VideoSource? = null
    var camTrack: VideoTrack? = null; private set
    private var screenCapturer: ScreenCapturerAndroid? = null
    private var screenHelper: SurfaceTextureHelper? = null
    private var screenSource: VideoSource? = null
    var screenTrack: VideoTrack? = null; private set
    private var savedMode = AudioManager.MODE_NORMAL

    private val listeners = ArrayList<() -> Unit>()
    fun listen(l: () -> Unit) { listeners.add(l) }
    fun unlisten(l: () -> Unit) { listeners.remove(l) }
    private fun fire() = main.post { for (l in ArrayList(listeners)) l() }

    val inDmCall get() = call != Call.NONE
    fun videoRoom(cid: String) = room == "vc:$cid"
    /** the video this phone sends now: the shared screen, else the camera */
    val localVideo: VideoTrack? get() = screenTrack ?: camTrack

    // ---------- setup ----------
    private fun ensure(ctx: Context): Boolean {
        if (factory != null) return true
        return try {
            val c = ctx.applicationContext; app = c
            PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(c).createInitializationOptions())
            val e = EglBase.create(); egl = e
            val p = Prefs.get(c)
            val a = JavaAudioDeviceModule.builder(c).setSampleRate(48000)
                .setUseHardwareAcousticEchoCanceler(p.echoCancel).setUseHardwareNoiseSuppressor(p.noiseSuppression)
                // mixes the phone's own sound into the call while sharing the screen with sound
                .setAudioRecordDataCallback { _, channels, rate, buf -> if (call != Call.NONE && ScreenAudio.active) ScreenAudio.mix(buf, channels, rate) }
                .createAudioDeviceModule()
            adm = a
            factory = PeerConnectionFactory.builder()
                .setVideoEncoderFactory(DefaultVideoEncoderFactory(e.eglBaseContext, true, true))
                .setVideoDecoderFactory(DefaultVideoDecoderFactory(e.eglBaseContext))
                .setAudioDeviceModule(a)
                .createPeerConnectionFactory()
            true
        } catch (t: Throwable) { false }
    }

    /** The ways to reach the other phone: STUN always, plus a TURN relay when the server has one. Kept for an hour. */
    private fun withIce(f: () -> Unit) {
        val cached = ice
        if (cached != null && System.currentTimeMillis() - iceAt < 3_600_000) { f(); return }
        Net.call("rtc_ice") { d, _ ->
            val list = ArrayList<PeerConnection.IceServer>()
            d?.optJSONArray("ice")?.let { a ->
                for (o in a.objects()) {
                    val urls = o.optJSONArray("urls")?.strings() ?: listOfNotNull(o.str("urls"))
                    if (urls.isEmpty()) continue
                    val b = PeerConnection.IceServer.builder(urls)
                    o.str("username")?.let { b.setUsername(it) }; o.str("credential")?.let { b.setPassword(it) }
                    list.add(b.createIceServer())
                }
            }
            if (list.isEmpty()) list.add(PeerConnection.IceServer.builder(listOf("stun:stun.cloudflare.com:3478", "stun:stun.l.google.com:19302")).createIceServer())
            relay = d?.optBoolean("relay") == true
            ice = list; iceAt = System.currentTimeMillis(); f()
        }
    }

    private fun signal(to: String, kind: String, data: String? = null) {
        val r = room ?: return
        val p = JSONObject().put("room", r).put("to", to).put("kind", kind)
        if (data != null) p.put("data", data)
        main.post { Net.call("rtc", p) }
    }

    // ---------- calls with one person ----------
    /** Calls a friend. [video] starts with the camera on. Returns why not, or null. */
    fun startCall(a: BaseActivity, u: String, video: Boolean): String? {
        if (call != Call.NONE) return "you're already in a call"
        if (room != null) leaveVideo()
        if (!ensure(a)) return "calls don't work on this phone"
        if (Voice.active) Voice.leave()
        room = Keys.dmConv(State.myName, u); other = u; call = Call.OUTGOING; withVideo = video; lastEnd = null
        micOn = true; speaker = video; startAudio(a)
        if (video && !a.prefs.callCameraOff && a.checkSelfPermission(android.Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) startCamera(a)
        signal(u, "ring", JSONObject().put("video", video).toString())
        Sounds.startRing(a, false)
        val r = room
        main.postDelayed({ if (call == Call.OUTGOING && room == r) { signal(u, "end"); end("no answer") } }, 45_000)
        a.startActivity(Intent(a, CallActivity::class.java))
        fire(); return null
    }

    fun accept(a: BaseActivity) {
        val u = other ?: return
        if (call != Call.INCOMING) return
        Sounds.stopRing()
        call = Call.CONNECTING; micOn = true; speaker = withVideo
        startAudio(a)
        if (withVideo && !a.prefs.callCameraOff && a.checkSelfPermission(android.Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) startCamera(a)
        withIce { signal(u, "accept"); if (State.myName < u) offer(u) }
        fire()
    }

    fun decline() { other?.let { signal(it, "decline") }; end("declined") }
    fun hangUp() {
        if (room?.startsWith("vc:") == true) { leaveVideo(); return }
        other?.let { signal(it, "end") }; end("call ended")
    }

    private fun end(reason: String) {
        if (call == Call.NONE && room?.startsWith("dm:") != true) return
        Sounds.stopRing()
        val wasLive = call == Call.LIVE
        closeAll()
        call = Call.NONE; other = null; room = null; startedAt = 0; lastEnd = reason
        app?.let { if (wasLive || reason != "declined") Sounds.play(it, "call_end") }
        fire()
    }

    // ---------- video in voice channels ----------
    /** Turns on video for the voice channel you're in, and connects to everyone there who has it on too. */
    fun joinVideo(ctx: Context, cid: String): String? {
        if (Voice.channelId != cid) return "join the voice channel first"
        if (call != Call.NONE) return "you're in a call"
        if (room == "vc:$cid") return null
        if (!ensure(ctx)) return "video doesn't work on this phone"
        if (room != null) leaveVideo()
        room = "vc:$cid"
        val people = State.serverOfChannel(cid)?.voice?.get(cid) ?: emptyList()
        withIce { for (u in people) if (u != State.myName) signal(u, "media", "hello") }
        fire(); return null
    }

    fun leaveVideo() {
        val r = room ?: return
        if (!r.startsWith("vc:")) return
        for (u in peers.keys.toList()) signal(u, "end")
        closeAll(); room = null; fire()
    }

    /** Drops anyone who left the voice channel. */
    fun prune(people: Collection<String>) {
        if (room?.startsWith("vc:") != true) return
        var changed = false
        for (u in peers.keys.toList()) if (u !in people) { closePeer(u); changed = true }
        if (State.myName !in people) { closeAll(); room = null; changed = true }
        if (changed) fire()
    }

    // ---------- signals from the server ----------
    fun onSignal(ctx: Context, e: JSONObject) {
        val from = e.optString("from"); val r = e.optString("room"); val kind = e.optString("kind"); val data = e.str("data")
        if (from.isEmpty()) return
        if (r.startsWith("dm:")) {
            when (kind) {
                "ring" -> {
                    if (call != Call.NONE || room != null || !Prefs.get(ctx).allowCalls || State.statusPref == "dnd") {
                        Net.call("rtc", JSONObject().put("room", r).put("to", from).put("kind", "busy")); return
                    }
                    if (!ensure(ctx)) return
                    room = r; other = from; call = Call.INCOMING; lastEnd = null
                    withVideo = try { JSONObject(data ?: "{}").optBoolean("video") } catch (_: Exception) { false }
                    Sounds.startRing(ctx, true)
                    main.postDelayed({ if (call == Call.INCOMING && room == r) { end("missed"); Popup.say("missed call from ${State.user(from).name}", Popup.Kind.WARN) } }, 45_000)
                    ctx.startActivity(Intent(ctx, CallActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    fire(); return
                }
                "accept" -> if (r == room && call == Call.OUTGOING && from == other) {
                    Sounds.stopRing(); call = Call.CONNECTING; fire()
                    withIce { if (State.myName < from) offer(from) }
                    return
                }
                "decline", "busy", "end" -> if (r == room && from == other) {
                    end(when (kind) { "decline" -> "${State.user(from).name} can't talk right now"; "busy" -> "${State.user(from).name} is busy"; else -> "call ended" }); return
                }
            }
        } else if (r.startsWith("vc:")) {
            if (r != room) return
            when (kind) {
                "media" -> { if (!peers.containsKey(from)) withIce { if (State.myName < from) offer(from) else signal(from, "media", "back") }; return }
                "end" -> { closePeer(from); fire(); return }
            }
        }
        if (r != room) return
        when (kind) {
            "offer" -> withIce { answer(from, data ?: return@withIce) }
            "answer" -> peers[from]?.let { p ->
                p.pc?.setRemoteDescription(Sdp { p.remoteSet = true; flush(p) }, SessionDescription(SessionDescription.Type.ANSWER, data ?: return))
            }
            "ice" -> {
                val o = try { JSONObject(data ?: return) } catch (_: Exception) { return }
                val c = IceCandidate(o.optString("m"), o.optInt("i"), o.optString("c"))
                val p = peers[from] ?: return
                if (p.remoteSet) p.pc?.addIceCandidate(c) else p.pending.add(c)
            }
        }
    }

    // ---------- peer connections ----------
    private fun newPeer(u: String): Peer {
        peers[u]?.let { return it }
        val p = Peer(u)
        val cfg = PeerConnection.RTCConfiguration(ice ?: emptyList()).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
        }
        p.pc = factory?.createPeerConnection(cfg, object : PeerConnection.Observer {
            override fun onSignalingChange(s: PeerConnection.SignalingState?) {}
            override fun onIceConnectionChange(s: PeerConnection.IceConnectionState?) {}
            override fun onConnectionChange(s: PeerConnection.PeerConnectionState?) {
                main.post {
                    if (peers[u] !== p) return@post
                    when (s) {
                        PeerConnection.PeerConnectionState.CONNECTED -> {
                            p.connected = true
                            if (call == Call.CONNECTING && u == other) { call = Call.LIVE; startedAt = System.currentTimeMillis(); route() }
                            fire()
                        }
                        PeerConnection.PeerConnectionState.FAILED -> {
                            if (u == other && call != Call.NONE) end(if (relay) "the call dropped" else "couldn't connect. this network may need a call relay.")
                            else { closePeer(u); fire() }
                        }
                        else -> {}
                    }
                }
            }
            override fun onIceConnectionReceivingChange(b: Boolean) {}
            override fun onIceGatheringChange(s: PeerConnection.IceGatheringState?) {}
            override fun onIceCandidate(c: IceCandidate) {
                signal(u, "ice", JSONObject().put("c", c.sdp).put("m", c.sdpMid).put("i", c.sdpMLineIndex).toString())
            }
            override fun onIceCandidatesRemoved(c: Array<out IceCandidate>?) {}
            override fun onAddStream(s: MediaStream?) {}
            override fun onRemoveStream(s: MediaStream?) {}
            override fun onDataChannel(d: DataChannel?) {}
            override fun onRenegotiationNeeded() {}
            override fun onAddTrack(r: RtpReceiver?, s: Array<out MediaStream>?) {}
            override fun onTrack(t: RtpTransceiver) {
                val track = t.receiver.track()
                if (track is VideoTrack) main.post { if (peers[u] === p) { p.track = track; fire() } }
                if (track is org.webrtc.AudioTrack) main.post { if (peers[u] === p) { p.audio = track; app?.let { track.setVolume(Prefs.get(it).volumeOf(u) * 5.0) } } }
            }
        })
        peers[u] = p
        return p
    }

    private fun offer(u: String) {
        val p = newPeer(u); val pc = p.pc ?: return
        if (room?.startsWith("dm:") == true) {
            val t = pc.addTransceiver(MediaStreamTrack.MediaType.MEDIA_TYPE_AUDIO, RtpTransceiver.RtpTransceiverInit(RtpTransceiver.RtpTransceiverDirection.SEND_RECV))
            p.audioSender = t.sender; t.sender.setTrack(audioTrack, false)
        }
        val v = pc.addTransceiver(MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO, RtpTransceiver.RtpTransceiverInit(RtpTransceiver.RtpTransceiverDirection.SEND_RECV))
        p.videoSender = v.sender; v.sender.setTrack(localVideo, false)
        pc.createOffer(Sdp(created = { sdp ->
            pc.setLocalDescription(Sdp { signal(u, "offer", sdp.description) }, sdp)
        }), MediaConstraints())
    }

    private fun answer(u: String, sdp: String) {
        closePeer(u)
        val p = newPeer(u); val pc = p.pc ?: return
        pc.setRemoteDescription(Sdp {
            p.remoteSet = true
            for (t in pc.transceivers) {
                when (t.mediaType) {
                    MediaStreamTrack.MediaType.MEDIA_TYPE_AUDIO -> if (audioTrack != null) { t.direction = RtpTransceiver.RtpTransceiverDirection.SEND_RECV; t.sender.setTrack(audioTrack, false); p.audioSender = t.sender }
                    MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO -> { t.direction = RtpTransceiver.RtpTransceiverDirection.SEND_RECV; t.sender.setTrack(localVideo, false); p.videoSender = t.sender }
                    else -> {}
                }
            }
            pc.createAnswer(Sdp(created = { a -> pc.setLocalDescription(Sdp { signal(u, "answer", a.description); flush(p) }, a) }), MediaConstraints())
        }, SessionDescription(SessionDescription.Type.OFFER, sdp))
    }

    private fun flush(p: Peer) { val l = ArrayList(p.pending); p.pending.clear(); for (c in l) p.pc?.addIceCandidate(c) }

    private fun closePeer(u: String) {
        val p = peers.remove(u) ?: return
        try { p.pc?.dispose() } catch (_: Exception) {}
    }

    private fun closeAll() {
        for (u in peers.keys.toList()) closePeer(u)
        stopShare(); stopCamera()
        val hadAudio = audioTrack != null
        audioTrack?.dispose(); audioTrack = null; audioSource?.dispose(); audioSource = null
        if (hadAudio) app?.getSystemService(AudioManager::class.java)?.let { am -> if (am.mode == AudioManager.MODE_IN_COMMUNICATION) am.mode = savedMode; @Suppress("DEPRECATION") run { am.isSpeakerphoneOn = false } }
    }

    private fun setVideo(t: VideoTrack?) { for (p in peers.values) p.videoSender?.setTrack(t, false); fire() }

    // ---------- this phone's mic, camera and screen ----------
    private fun startAudio(ctx: Context) {
        val f = factory ?: return
        if (audioTrack == null) {
            val p = Prefs.get(ctx)
            audioSource = f.createAudioSource(MediaConstraints().apply {
                for ((k, v) in listOf("googNoiseSuppression" to p.noiseSuppression, "googEchoCancellation" to p.echoCancel, "googAutoGainControl" to p.autoGain, "googHighpassFilter" to p.noiseSuppression))
                    mandatory.add(MediaConstraints.KeyValuePair(k, v.toString()))
            })
            audioTrack = f.createAudioTrack("turnip-mic", audioSource).apply { setEnabled(micOn) }
        }
        val am = ctx.getSystemService(AudioManager::class.java)
        if (am.mode != AudioManager.MODE_IN_COMMUNICATION) { savedMode = am.mode; am.mode = AudioManager.MODE_IN_COMMUNICATION }
        route()
    }

    private fun route() { app?.getSystemService(AudioManager::class.java)?.let { @Suppress("DEPRECATION") run { it.isSpeakerphoneOn = speaker } } }

    fun setMic(on: Boolean) { micOn = on; audioTrack?.setEnabled(on); fire() }
    fun setSpeaker(on: Boolean) { speaker = on; route(); fire() }

    private fun size(ctx: Context): Triple<Int, Int, Int> = when (Prefs.get(ctx).videoQuality) {
        "low" -> Triple(480, 360, 15); "high" -> Triple(1280, 720, 30); else -> Triple(640, 480, 24)
    }

    fun startCamera(ctx: Context): String? {
        if (camTrack != null) return null
        val f = factory ?: return "video isn't ready"
        val e = egl ?: return "video isn't ready"
        return try {
            val en = if (Camera2Enumerator.isSupported(ctx)) Camera2Enumerator(ctx) else Camera1Enumerator(true)
            val names = en.deviceNames
            val want = Prefs.get(ctx).frontCamera
            val name = names.firstOrNull { if (want) en.isFrontFacing(it) else en.isBackFacing(it) } ?: names.firstOrNull() ?: return "no camera found"
            front = en.isFrontFacing(name)
            val cap = en.createCapturer(name, null)
            val helper = SurfaceTextureHelper.create("turnip-camera", e.eglBaseContext)
            val src = f.createVideoSource(false)
            cap.initialize(helper, ctx.applicationContext, src.capturerObserver)
            val (w, h, fps) = size(ctx); cap.startCapture(w, h, fps)
            camCapturer = cap; camHelper = helper; camSource = src
            camTrack = f.createVideoTrack("turnip-camera", src)
            camOn = true
            if (!sharing) setVideo(camTrack) else fire()
            null
        } catch (t: Throwable) { stopCamera(); "the camera didn't start" }
    }

    fun stopCamera() {
        try { camCapturer?.stopCapture() } catch (_: Exception) {}
        camCapturer?.dispose(); camCapturer = null
        val t = camTrack; camTrack = null
        if (!sharing && t != null) for (p in peers.values) p.videoSender?.setTrack(null, false)
        t?.dispose(); camSource?.dispose(); camSource = null; camHelper?.dispose(); camHelper = null
        camOn = false; fire()
    }

    fun flipCamera() {
        (camCapturer as? CameraVideoCapturer)?.switchCamera(object : CameraVideoCapturer.CameraSwitchHandler {
            override fun onCameraSwitchDone(isFront: Boolean) { main.post { front = isFront; fire() } }
            override fun onCameraSwitchError(err: String?) {}
        })
    }

    private var shareData: Intent? = null

    /** Starts sharing the screen with the permission Android gave ([data] from the screen capture box). */
    fun startShare(ctx: Context, data: Intent) {
        if (factory == null || room == null) return
        shareData = data
        ScreenShareService.started = { main.post { beginShare(ctx.applicationContext) } }
        val i = Intent(ctx, ScreenShareService::class.java)
        if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
    }

    private fun beginShare(ctx: Context) {
        val data = shareData ?: return; shareData = null
        val f = factory ?: return; val e = egl ?: return
        try {
            val cap = ScreenCapturerAndroid(data, object : MediaProjection.Callback() { override fun onStop() { main.post { stopShare() } } })
            val helper = SurfaceTextureHelper.create("turnip-screen", e.eglBaseContext)
            val src = f.createVideoSource(true)
            cap.initialize(helper, ctx, src.capturerObserver)
            val dm = ctx.resources.displayMetrics
            val sc = minOf(1f, 1280f / maxOf(dm.widthPixels, dm.heightPixels))
            cap.startCapture((dm.widthPixels * sc).toInt() / 2 * 2, (dm.heightPixels * sc).toInt() / 2 * 2, 15)
            screenCapturer = cap; screenHelper = helper; screenSource = src
            screenTrack = f.createVideoTrack("turnip-screen", src)
            sharing = true; setVideo(screenTrack)
            if (Prefs.get(ctx).shareAudio) cap.mediaProjection?.let { ScreenAudio.start(ctx, it) }
        } catch (t: Throwable) { stopShare(); Popup.say("screen sharing didn't start", Popup.Kind.ERROR) }
    }

    fun stopShare() {
        if (screenCapturer == null && !sharing) return
        ScreenAudio.stop()
        try { screenCapturer?.stopCapture() } catch (_: Exception) {}
        screenCapturer?.dispose(); screenCapturer = null
        val t = screenTrack; screenTrack = null; sharing = false
        for (p in peers.values) p.videoSender?.setTrack(camTrack, false)
        t?.dispose(); screenSource?.dispose(); screenSource = null; screenHelper?.dispose(); screenHelper = null
        app?.let { it.stopService(Intent(it, ScreenShareService::class.java)) }
        fire()
    }

    // ---------- showing video ----------
    /** Gets a video view ready. Call [release] on it when the screen closes. */
    fun renderer(ctx: Context, fill: Boolean): SurfaceViewRenderer? {
        val e = egl ?: return null
        return SurfaceViewRenderer(ctx).apply {
            init(e.eglBaseContext, null)
            setScalingType(if (fill) RendererCommon.ScalingType.SCALE_ASPECT_FILL else RendererCommon.ScalingType.SCALE_ASPECT_FIT)
            setEnableHardwareScaler(true)
        }
    }

    fun release(r: SurfaceViewRenderer, t: VideoTrack?) { try { t?.removeSink(r) } catch (_: Exception) {}; try { r.release() } catch (_: Exception) {} }

    /** The tracks someone is showing now, for the call and voice screens. */
    fun remoteVideo(u: String): VideoTrack? = peers[u]?.track

    /** WebRTC's volume runs 0 to 10; turnip's 1 (normal) is a little under half way. */
    fun applyVolume(u: String, v: Float) { try { peers[u]?.audio?.setVolume(v * 5.0) } catch (_: Exception) {} }

    private class Sdp(private val created: ((SessionDescription) -> Unit)? = null, private val set: (() -> Unit)? = null) : SdpObserver {
        override fun onCreateSuccess(s: SessionDescription) { val c = created ?: return; main.post { c(s) } }
        override fun onSetSuccess() { val s = set ?: return; main.post { s() } }
        override fun onCreateFailure(e: String?) {}
        override fun onSetFailure(e: String?) {}
    }
}

/**
 * Android needs a visible notification while a screen is shared. It runs only during sharing,
 * and stopping it ends the share.
 */
class ScreenShareService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        val builder = if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel("calls", "calls and screen sharing", NotificationManager.IMPORTANCE_LOW))
            Notification.Builder(this, "calls")
        } else @Suppress("DEPRECATION") Notification.Builder(this)
        val n: Notification = builder.setSmallIcon(R.drawable.ic_notification).setContentTitle("turnip is sharing your screen")
            .setContentText("open turnip to stop sharing").setOngoing(true).build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(7, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION) else startForeground(7, n)
        started?.invoke(); started = null
        return START_NOT_STICKY
    }

    override fun onDestroy() { super.onDestroy(); if (Rtc.sharing) Rtc.stopShare() }

    companion object { @Volatile var started: (() -> Unit)? = null }
}

