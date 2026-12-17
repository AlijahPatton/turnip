package app.turnip

import android.content.Context
import android.os.Handler
import android.os.Looper
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** One WebSocket to the turnip server. All callbacks run on the main thread. */
object Net {
    enum class St { OFFLINE, CONNECTING, OPEN, READY }

    class Call(val t: String, val p: JSONObject, val cb: ((JSONObject?, String?) -> Unit)?, val needsAuth: Boolean)

    private val main = Handler(Looper.getMainLooper())
    private val client = OkHttpClient.Builder()
        .pingInterval(20, TimeUnit.SECONDS)
        .connectTimeout(10, TimeUnit.SECONDS)
        .build()
    private var ws: WebSocket? = null
    private var gen = 0
    private var nextId = 1
    private val pending = HashMap<Int, Call>()
    private val queue = ArrayList<Call>()
    private var backoff = 1000L
    private var app: Context? = null
    var state = St.OFFLINE; private set
    var lastError: String? = null; private set
    var wanted = false
    var onSignedOut: (() -> Unit)? = null
    var onAudio: ((String, ByteArray) -> Unit)? = null
    private val stateListeners = ArrayList<(St) -> Unit>()
    fun onState(l: (St) -> Unit) { stateListeners.add(l) }
    fun offState(l: (St) -> Unit) { stateListeners.remove(l) }

    fun init(ctx: Context) { if (app == null) app = ctx.applicationContext }

    fun url(ctx: Context): String {
        var u = Prefs.get(ctx).serverUrl.trim().trimEnd('/')
        if (u.isEmpty()) return ""
        if (!u.contains("://")) u = "https://$u"
        u = u.replaceFirst("https://", "wss://").replaceFirst("http://", "ws://")
        return if (u.endsWith("/ws")) u else "$u/ws"
    }

    private fun setState(s: St) { state = s; for (l in ArrayList(stateListeners)) l(s) }

    /** Opens the socket if there's a server address. Safe to call any time. */
    fun connect(ctx: Context) {
        init(ctx); wanted = true
        if (state != St.OFFLINE) return
        val u = url(ctx); if (u.isEmpty()) return
        val g = ++gen
        setState(St.CONNECTING)
        val req = try { Request.Builder().url(u).build() } catch (e: Exception) { lastError = "that server address doesn't look right"; setState(St.OFFLINE); failAll(lastError!!); return }
        ws = client.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) = main.post { if (g == gen) opened() }.let { }
            override fun onMessage(webSocket: WebSocket, text: String) = main.post { if (g == gen) message(text) }.let { }
            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                if (g != gen) return
                val b = bytes.toByteArray(); if (b.isEmpty()) return
                val n = b[0].toInt() and 0xFF; if (b.size < 1 + n) return
                val name = String(b, 1, n, Charsets.UTF_8)
                onAudio?.invoke(name, b.copyOfRange(1 + n, b.size))
            }
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null) }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = main.post { if (g == gen) closed(code, reason) }.let { }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = main.post { if (g == gen) closed(-1, t.message ?: "can't reach the server") }.let { }
        })
    }

    fun reconnectNow(ctx: Context) { disconnect(); connect(ctx) }

    fun disconnect() {
        wanted = false; gen++
        ws?.close(1000, null); ws = null
        if (state != St.OFFLINE) setState(St.OFFLINE)
        failAll("disconnected")
    }

    private fun failAll(err: String) {
        val all = pending.values.toList() + queue; pending.clear(); queue.clear()
        for (c in all) c.cb?.invoke(null, err)
    }

    private fun opened() {
        backoff = 1000L; lastError = null
        setState(St.OPEN)
        val ctx = app ?: return
        val token = Prefs.get(ctx).token
        if (token == null) { setState(St.READY); flush(); return }
        rawSend(Call("resume", JSONObject().put("token", token), { d, err ->
            if (d != null) { State.applyMe(d.getJSONObject("me")); setState(St.READY); flush(); sync() }
            else if (err != null && err.contains("session expired")) { Prefs.get(ctx).token = null; State.clear(); setState(St.READY); flush(); onSignedOut?.invoke() }
            else { setState(St.READY); flush() }
        }, false))
    }

    fun sync() {
        call("sync") { d, _ -> if (d != null) { State.applySync(d); Voice.resync() } }
    }

    private fun flush() { val q = ArrayList(queue); queue.clear(); for (c in q) rawSend(c) }

    private fun closed(code: Int, reason: String) {
        ws = null
        val wasReady = state == St.READY
        setState(St.OFFLINE)
        lastError = if (code == -1) reason else null
        // calls already sent can't be answered now
        val sent = pending.values.toList(); pending.clear()
        for (c in sent) c.cb?.invoke(null, "lost connection, try again")
        if (code == 4001 || code == 4002) {
            app?.let { Prefs.get(it).token = null }
            State.clear(); onSignedOut?.invoke()
        }
        Voice.onDisconnect()
        if (wanted) {
            val delay = if (wasReady) 500L else backoff
            backoff = (backoff * 2).coerceAtMost(30_000L)
            main.postDelayed({ if (wanted && state == St.OFFLINE) app?.let { connect(it) } }, delay)
        }
        if (!wanted || queue.isNotEmpty() && backoff > 4000) {
            val q = ArrayList(queue); queue.clear()
            for (c in q) c.cb?.invoke(null, lastError ?: "can't reach the server")
        }
    }

    private fun message(text: String) {
        val o = try { JSONObject(text) } catch (e: Exception) { return }
        if (o.has("re")) {
            val c = pending.remove(o.optInt("re")) ?: return
            if (o.optBoolean("ok")) c.cb?.invoke(o.optJSONObject("d") ?: JSONObject(), null)
            else c.cb?.invoke(null, o.optString("err", "something went wrong"))
            return
        }
        if (o.has("ev")) {
            val ctx = app ?: return
            if (o.getString("ev") == "slow_down") { android.widget.Toast.makeText(ctx, "slow down a little", android.widget.Toast.LENGTH_SHORT).show(); return }
            State.onEvent(o, ctx)
        }
    }

    private fun rawSend(c: Call) {
        val w = ws
        if (w == null || state == St.OFFLINE || state == St.CONNECTING) { queue.add(c); return }
        val id = nextId++
        if (c.cb != null) pending[id] = c
        w.send(JSONObject().put("id", id).put("t", c.t).put("p", c.p).toString())
    }

    /** Sends a request. If the socket isn't ready yet it waits for it. */
    fun call(t: String, p: JSONObject, cb: ((JSONObject?, String?) -> Unit)? = null) {
        val c = Call(t, p, cb, true)
        if (state != St.READY) {
            queue.add(c)
            if (state == St.OFFLINE) {
                val ctx = app
                if (ctx == null || url(ctx).isEmpty()) { queue.remove(c); cb?.invoke(null, "add a server address first"); return }
                connect(ctx)
            }
            return
        }
        rawSend(c)
    }

    fun call(t: String, vararg kv: Pair<String, Any?>, cb: ((JSONObject?, String?) -> Unit)? = null) {
        val p = JSONObject(); for ((k, v) in kv) p.put(k, v ?: JSONObject.NULL); call(t, p, cb)
    }

    fun sendAudio(bytes: ByteArray) { if (state == St.READY) ws?.send(bytes.toByteString()) }

    /** Opens a short-lived socket to see if an address is a turnip server. */
    fun probe(address: String, cb: (Boolean, String) -> Unit) {
        var u = address.trim().trimEnd('/')
        if (u.isEmpty()) { cb(false, "type an address"); return }
        if (!u.contains("://")) u = "https://$u"
        u = u.replaceFirst("https://", "wss://").replaceFirst("http://", "ws://")
        if (!u.endsWith("/ws")) u = "$u/ws"
        val req = try { Request.Builder().url(u).build() } catch (e: Exception) { cb(false, "that address doesn't look right"); return }
        var done = false
        fun finish(ok: Boolean, msg: String) = main.post { if (!done) { done = true; cb(ok, msg) } }
        client.newWebSocket(req, object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                val ok = try { JSONObject(text).optString("ev") == "hello" } catch (e: Exception) { false }
                finish(ok, if (ok) "connected" else "that isn't a turnip server"); webSocket.close(1000, null)
            }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { finish(false, "can't reach that address") }
        })
        main.postDelayed({ finish(false, "that address took too long to answer") }, 12_000)
    }
}
