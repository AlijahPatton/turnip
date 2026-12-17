package app.turnip

import org.json.JSONObject

/**
 * Everything the app knows about the signed-in account, kept up to date from the server.
 * Only touched on the main thread. Screens listen for topics ("rel", "dms", "servers", "conv:<id>", ...).
 */
object State {
    var me: User? = null
    var statusPref = "online"
    var hasQuestion = false
    var question: String? = null
    var privacyRequests = "everyone"
    var privacyDms = "friends"
    var blocked: List<String> = emptyList()

    val users = HashMap<String, User>()
    val rel = LinkedHashMap<String, String>()        // username -> friend | in | out
    val dmLast = HashMap<String, Msg>()              // other username -> last message
    val servers = LinkedHashMap<String, Server>()
    val convs = HashMap<String, Conv>()
    val typing = HashMap<String, HashMap<String, Long>>()
    val unread = HashMap<String, Int>()
    var openConv: String? = null
    var synced = false
    /** turnip's latest announcement from the app owner, shown once */
    var announce: JSONObject? = null
    /** the "a new turnip is out" notice the owner published, if any */
    var update: JSONObject? = null
    /** open reports waiting for the turnip owner */
    var openReports = 0

    class Conv { val msgs = ArrayList<Msg>(); var loaded = false; var more = false; var loading = false }

    private val listeners = ArrayList<(String) -> Unit>()
    fun listen(l: (String) -> Unit) { listeners.add(l) }
    fun unlisten(l: (String) -> Unit) { listeners.remove(l) }
    fun fire(topic: String) { for (l in ArrayList(listeners)) l(topic) }

    val myName get() = me?.u ?: ""
    fun user(u: String): User = users[u] ?: User(u, u)
    fun conv(id: String) = convs.getOrPut(id) { Conv() }
    fun serverOfChannel(cid: String) = servers.values.firstOrNull { s -> s.channels.any { it.id == cid } }

    fun clear() {
        me = null; users.clear(); rel.clear(); dmLast.clear(); servers.clear(); convs.clear(); typing.clear(); unread.clear()
        openConv = null; synced = false; blocked = emptyList()
    }

    fun applyMe(o: JSONObject) {
        val u = User.from(o); me = u; users[u.u] = u
        statusPref = o.optString("statusPref", "online")
        hasQuestion = o.optBoolean("hasQuestion", false)
        question = o.str("question")
        o.optJSONObject("privacy")?.let { privacyRequests = it.optString("requests", "everyone"); privacyDms = it.optString("dms", "friends") }
        blocked = o.optJSONArray("blocked")?.strings() ?: emptyList()
        fire("me")
    }

    fun applySync(d: JSONObject) {
        applyMe(d.getJSONObject("me"))
        rel.clear()
        d.getJSONArray("rel").objects().forEach { r -> val u = User.from(r.getJSONObject("user")); users[u.u] = u; rel[u.u] = r.getString("rel") }
        dmLast.clear()
        d.getJSONArray("dms").objects().forEach { x -> val u = User.from(x.getJSONObject("user")); users[u.u] = u; dmLast[x.getString("with")] = Msg.from(x.getJSONObject("last")) }
        servers.clear()
        d.getJSONArray("servers").objects().forEach { s -> val sv = Server.from(s); servers[sv.id] = sv }
        // refresh anything already open so nothing is missed while offline
        for ((id, c) in convs) if (c.loaded) { c.loaded = false; c.msgs.clear() }
        synced = true
        announce = d.optJSONObject("announce")
        fire("rel"); fire("dms"); fire("servers"); fire("sync")
        Popup.current?.let { showAnnouncement(it); showUpdate(it) }
    }

    /** Shows the owner's announcement once, as a turnip card. */
    fun showAnnouncement(a: BaseActivity) {
        val an = announce ?: return
        val id = an.optString("id"); if (id.isEmpty() || a.prefs.seenAnnounce == id || a !is HomeActivity) return
        a.prefs.seenAnnounce = id
        Popup.card(a, an.optString("title"), an.optString("text"), badge = R.drawable.ic_campaign)
    }

    /** Says a newer turnip is out, once per version, with a link to get it. */
    fun showUpdate(a: BaseActivity) {
        val u = update ?: return
        val v = u.optString("version"); if (v.isEmpty() || a !is HomeActivity || !a.prefs.updateNotices) return
        if (!Versions.newer(v, BuildConfig.VERSION_NAME) || a.prefs.skippedUpdate == v) return
        a.prefs.skippedUpdate = v
        Updates.card(a, u)
    }

    /** Changes one message in place, wherever it's loaded. */
    fun editMsg(convId: String, id: String, f: (Msg) -> Msg) {
        convs[convId]?.msgs?.let { l -> val i = l.indexOfFirst { it.id == id }; if (i >= 0) l[i] = f(l[i]) }
        if (convId.startsWith("dm:")) { val other = convId.removePrefix("dm:").split('|').firstOrNull { it != myName }; other?.let { o -> dmLast[o]?.takeIf { it.id == id }?.let { dmLast[o] = f(it) } } }
        fire("conv:$convId")
    }

    fun addMsg(convId: String, m: Msg) {
        val c = conv(convId)
        if (!c.loaded) return
        val i = c.msgs.indexOfFirst { it.id == m.id || (m.nonce != null && it.nonce == m.nonce) }
        if (i >= 0) c.msgs[i] = m else c.msgs.add(m)
    }

    fun onEvent(e: JSONObject, app: android.content.Context) {
        when (e.optString("ev")) {
            "presence" -> {
                val u = e.getString("u"); val st = e.getString("status")
                users[u]?.let { users[u] = it.copy(status = st) }
                if (u == myName) me = users[u]
                for ((id, s) in servers) if (s.members.any { it.u == u }) servers[id] = s.copy(members = s.members.map { if (it.u == u) it.copy(status = st) else it })
                fire("presence"); fire("rel"); fire("dms"); fire("servers")
            }
            "profile" -> {
                val u = User.from(e.getJSONObject("user")); users[u.u] = u
                if (u.u == myName) { me = u; fire("me") }
                fire("profile"); fire("rel"); fire("dms")
            }
            "rel" -> {
                val u = e.getString("u"); val r = e.str("rel")
                e.optJSONObject("user")?.let { users[u] = User.from(it) }
                val before = rel[u]
                if (r == null) rel.remove(u) else rel[u] = r
                if (r == "in" && before != "in") Notifier.request(app, user(u))
                fire("rel")
            }
            "dm" -> {
                val other = e.getString("with"); val m = Msg.from(e.getJSONObject("msg"))
                val id = Keys.dmConv(myName, other)
                addMsg(id, m); dmLast[other] = m
                typing[id]?.remove(m.from)
                if (m.from != myName && openConv != id) { unread[id] = (unread[id] ?: 0) + 1; Notifier.dm(app, user(other), m) }
                fire("conv:$id"); fire("dms"); fire("typing:$id")
            }
            "ch_msg" -> {
                val cid = e.getString("cid"); val m = Msg.from(e.getJSONObject("msg")); val id = "ch:$cid"
                addMsg(id, m); typing[id]?.remove(m.from)
                if (m.from != myName && openConv != id) {
                    unread[id] = (unread[id] ?: 0) + 1
                    servers[e.getString("sid")]?.let { s -> Notifier.channel(app, s, s.channels.firstOrNull { it.id == cid }, user(m.from), m, mentionsMe(m.text)) }
                }
                fire("conv:$id"); fire("servers"); fire("typing:$id")
            }
            "msg_deleted" -> {
                val id = e.getString("conv"); convs[id]?.msgs?.removeAll { it.id == e.getString("id") }; fire("conv:$id")
            }
            "msg_edited" -> {
                val id = e.getString("conv"); val m = Msg.from(e.getJSONObject("msg"))
                convs[id]?.msgs?.let { l -> val i = l.indexOfFirst { it.id == m.id }; if (i >= 0) l[i] = m }
                fire("conv:$id")
            }
            "typing" -> {
                val id = e.getString("conv"); typing.getOrPut(id) { HashMap() }[e.getString("u")] = System.currentTimeMillis()
                fire("typing:$id")
            }
            "server" -> { val s = Server.from(e.getJSONObject("server")); servers[s.id] = s; fire("servers") }
            "server_removed" -> { servers.remove(e.getString("id")); fire("servers") }
            "voice" -> {
                val sid = e.getString("sid"); val cid = e.getString("cid"); val list = e.getJSONArray("users").strings()
                val before = servers[sid]?.voice?.get(cid) ?: emptyList()
                servers[sid]?.let { s -> servers[sid] = s.copy(voice = s.voice + (cid to list)) }
                if (Voice.active && Voice.channelId == cid && Prefs.get(app).soundVoice) {
                    val me = myName
                    if (list.any { it != me && it !in before }) Sounds.play(app, "join")
                    else if (before.any { it != me && it !in list }) Sounds.play(app, "leave")
                }
                if (Rtc.videoRoom(cid)) Rtc.prune(list)
                fire("voice"); fire("servers")
            }
            "msg_reacts" -> editMsg(e.getString("conv"), e.getString("id")) { it.copy(reacts = Msg.reactsFrom(e.optJSONObject("reacts"))) }
            "msg_pinned" -> {
                val on = e.optJSONObject("pinned") != null
                editMsg(e.getString("conv"), e.getString("id")) { it.copy(pinned = on) }
                fire("pins:${e.getString("conv")}")
            }
            "msg_poll" -> { val p = Poll.from(e.getJSONObject("poll")); editMsg(e.getString("conv"), e.getString("id")) { it.copy(poll = p) } }
            "hello", "update" -> { update = e.optJSONObject("update"); Popup.current?.let { showUpdate(it) } }
            "reports" -> { val n = e.optInt("open"); if (n > openReports) Popup.say("someone sent a report. see it on the owner page.", Popup.Kind.WARN); openReports = n; fire("reports") }
            "announce" -> { announce = e.optJSONObject("announce"); Popup.current?.let { showAnnouncement(it) } }
            "rtc" -> Rtc.onSignal(app, e)
            "voice_state" -> { Voice.remoteState(e.getString("u"), e.optBoolean("muted"), e.optBoolean("deaf")); fire("voice") }
        }
    }

    fun mentionsMe(text: String): Boolean {
        val me = myName; if (me.isEmpty()) return false
        return Regex("@(everyone|${Regex.escape(me)})\\b", RegexOption.IGNORE_CASE).containsMatchIn(text)
    }

    fun typingNames(convId: String): List<String> {
        val now = System.currentTimeMillis()
        return typing[convId]?.filter { now - it.value < 6000 && it.key != myName }?.keys?.toList() ?: emptyList()
    }

    fun friends() = rel.filter { it.value == "friend" }.keys.map { user(it) }
}
