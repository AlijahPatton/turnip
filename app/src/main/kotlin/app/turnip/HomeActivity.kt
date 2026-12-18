package app.turnip

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** Pages 4 to 6 of the design: server rail, your home (friends and DMs) or a server's channels, and your profile bar. */
class HomeActivity : BaseActivity() {
    private var selected: String? = null // null = home, else server id
    private var tab = "all"
    private var filter = ""
    private lateinit var rail: LinearLayout
    private lateinit var main: FrameLayout
    private lateinit var profileBar: LinearLayout
    private lateinit var conn: TextView
    private val onState: (String) -> Unit = { t -> if (t in setOf("rel", "dms", "servers", "me", "presence", "profile", "voice", "sync")) refreshSoon() }
    private val onNet: (Net.St) -> Unit = { showConn() }
    private val onVoice: () -> Unit = { refreshSoon() }
    private var pendingRefresh = false
    private var searchField: android.widget.EditText? = null
    private var relist: (() -> Unit)? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (prefs.token == null) return
        selected = savedInstanceState?.getString("sel")
        tab = savedInstanceState?.getString("tab") ?: intent.getStringExtra("tab") ?: "all"

        val root = vertical().apply { setBackgroundColor(Palette.BLACK) }
        conn = label("connecting...", 12f, Fonts.bold(this), Palette.BLACK).apply {
            gravity = Gravity.CENTER; setPadding(0, dp(4), 0, dp(4)); setBackgroundColor(Palette.IDLE); gone()
            setOnClickListener { Net.reconnectNow(this@HomeActivity) }
        }
        root.addView(conn, lp())
        val body = horizontal().apply { gravity = Gravity.TOP }
        val railScroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false; setBackgroundColor(Palette.RAIL) }
        rail = vertical().apply { gravity = Gravity.CENTER_HORIZONTAL; setPadding(0, dp(10), 0, dp(10)) }
        railScroll.addView(rail, FrameLayout.LayoutParams(MATCH, WRAP))
        body.addView(railScroll, lp(dp(70), MATCH))
        main = FrameLayout(this)
        body.addView(main, lp(0, MATCH, 1f))
        root.addView(body, lp(MATCH, 0, 1f))
        profileBar = horizontal()
        root.addView(profileBar, lp())
        setContentView(root)
        askNotificationsOnce()
        handleInvite(intent)
    }

    /** Opens turnip://invite/<code> links: asks first, then joins. */
    private fun handleInvite(i: Intent?) {
        val data = i?.data ?: return
        if (data.scheme != "turnip" || data.host != "invite") return
        val code = Joins.codeFrom(data.lastPathSegment ?: return) ?: return
        i.data = null
        main.post {
            confirm("join with invite $code?", "you'll join the server this invite is for.", "join") { Joins.join(this, code = code) { sv -> if (sv != null) { selected = sv.id; refresh() } } }
        }
    }

    override fun onStart() {
        super.onStart()
        State.listen(onState); Net.onState(onNet); Voice.listen(onVoice)
        if (prefs.token != null) { Net.connect(this); if (State.synced) refresh() else Net.sync() }
        showConn(); refresh()
        if (prefs.token != null) window.decorView.post { Guide.tourOnce(this) }
    }

    override fun onStop() { super.onStop(); State.unlisten(onState); Net.offState(onNet); Voice.unlisten(onVoice) }

    override fun onSaveInstanceState(outState: Bundle) { super.onSaveInstanceState(outState); outState.putString("sel", selected); outState.putString("tab", tab) }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); intent.getStringExtra("tab")?.let { tab = it; selected = null; refresh() }; handleInvite(intent) }

    private fun showConn() {
        val st = Net.state
        conn.gone(st == Net.St.READY || prefs.token == null)
        conn.text = when (st) { Net.St.OFFLINE -> (Net.lastError ?: "offline") + " · tap to retry"; else -> "connecting..." }
    }

    private fun refreshSoon() { if (pendingRefresh) return; pendingRefresh = true; main.post { pendingRefresh = false; refresh() } }

    private fun refresh() {
        if (selected != null && !State.servers.containsKey(selected!!)) selected = null
        buildRail(); buildProfileBar()
        if (searchField?.hasFocus() == true && relist != null) { relist!!.invoke(); return }
        val scrollY = (main.getChildAt(0) as? ScrollView)?.scrollY ?: 0
        main.removeAllViews()
        if (selected == null) buildHome() else buildServer(State.servers[selected!!]!!)
        (main.getChildAt(0) as? ScrollView)?.let { s -> s.post { s.scrollTo(0, scrollY) } }
    }

    // ---- left rail ----
    private fun railItem(v: View, desc: String, onClick: () -> Unit) {
        v.contentDescription = desc
        v.isClickable = true
        v.setOnClickListener { onClick() }
        rail.addView(v, lp(dp(54), dp(54)).margins(b = dp(8)))
    }

    private fun buildRail() {
        rail.removeAllViews()
        val home = FrameLayout(this).apply {
            background = rounded(if (selected == null) Palette.PANEL_HI else Palette.PANEL, dp(if (selected == null) 16 else 27).toFloat())
            addView(TurnipMark(this@HomeActivity), flp(dp(26), dp(30), Gravity.CENTER))
        }
        railItem(home, "home") { selected = null; refresh() }
        rail.addView(View(this).apply { setBackgroundColor(Palette.DIVIDER) }, lp(dp(32), dp(2)).margins(b = dp(8)))
        for (s in State.servers.values) {
            val v = ServerIconView(this).apply {
                server = s; picked = this@HomeActivity.selected == s.id
                unread = s.channels.any { (State.unread["ch:${it.id}"] ?: 0) > 0 }
            }
            railItem(v, s.name) { selected = s.id; refresh() }
            v.setOnLongClickListener { serverMenu(s); true }
        }
        fun roundBtn(res: Int, desc: String, onClick: () -> Unit) {
            val f = FrameLayout(this).apply {
                background = pressable(oval(Palette.PANEL))
                addView(icon(res, Palette.WHITE, 24, 54), flp(MATCH, MATCH))
            }
            railItem(f, desc, onClick)
        }
        roundBtn(R.drawable.ic_explore, "explore servers") { startActivity(Intent(this, ExploreActivity::class.java)) }
        roundBtn(R.drawable.ic_add, "add a server") { addServer() }
        rail.addView(View(this), lp(MATCH, dp(12)))
        roundBtn(R.drawable.ic_settings, "settings") { startActivity(Intent(this, SettingsActivity::class.java)) }
    }

    // ---- home: friends and DMs ----
    private fun buildHome() {
        val col = vertical()
        val head = horizontal().apply { setPadding(dp(16), dp(14), dp(8), dp(6)) }
        val titles = vertical()
        titles.addView(LogoView(this, 22f), lp(WRAP, WRAP))
        titles.addView(label("your home", 13f, Fonts.regular(this), Palette.TEXT_DIM), lp(WRAP, WRAP).margins(t = dp(4)))
        head.addView(titles, lp(0, WRAP, 1f))
        head.addIcon(iconButton(R.drawable.ic_person_add, "add friend") { addFriend() })
        col.addView(head, lp())

        val tabs = listOf("all" to "all", "online" to "currently online", "offline" to "currently offline", "friends" to "friends", "sent" to "requests sent", "received" to "received")
        val strip = horizontal().apply { setPadding(dp(12), dp(6), dp(12), dp(8)) }
        val incoming = State.rel.values.count { it == "in" }
        for ((k, name) in tabs) {
            val on = tab == k
            val t = label(if (k == "received" && incoming > 0) "$name ($incoming)" else name, 13f, Fonts.bold(this), if (on) Palette.ON_ACCENT else Palette.WHITE).apply {
                setPadding(dp(12), dp(7), dp(12), dp(7))
                background = pressable(rounded(if (on) Palette.ACCENT else Palette.CHIP, dp(16).toFloat()))
                isClickable = true; setOnClickListener { tab = k; refresh() }
            }
            strip.addView(t, lp(WRAP, WRAP).margins(r = dp(6)))
        }
        col.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(strip) }, lp())

        val search = field("search friends and messages").apply { setText(filter); setSelection(filter.length) }
        val listBox = vertical()
        search.onChange { filter = it; list(listBox) }
        searchField = search; relist = { list(listBox) }
        col.addView(search, lp().margins(l = dp(12), r = dp(12), b = dp(6)))
        col.addView(listBox, lp())
        list(listBox)

        main.addView(ScrollView(this).apply { addView(col) }, FrameLayout.LayoutParams(MATCH, MATCH))
    }

    private fun list(box: LinearLayout) {
        box.removeAllViews()
        val f = filter.trim().lowercase()
        fun match(u: User) = f.isEmpty() || u.u.contains(f) || u.name.lowercase().contains(f)
        when (tab) {
            "all" -> {
                val convs = State.dmLast.entries.sortedByDescending { it.value.ts }.map { it.key }
                val friendsNoChat = State.friends().filter { it.u !in State.dmLast }.sortedBy { it.name.lowercase() }.map { it.u }
                val all = (convs + friendsNoChat).map { State.user(it) }.filter(::match)
                if (all.isEmpty()) empty(box, "no one here yet", "tap the add friend button up top to find people by username.")
                all.forEach { personRow(box, it, State.dmLast[it.u]) }
            }
            "online", "offline", "friends" -> {
                val fr = State.friends().filter(::match).filter { tab == "friends" || (tab == "online") == it.online }.sortedBy { it.name.lowercase() }
                if (fr.isEmpty()) empty(box, if (tab == "online") "no friends online" else if (tab == "offline") "nobody's offline" else "no friends yet", "add people by their username with the button up top.")
                fr.forEach { personRow(box, it, State.dmLast[it.u]) }
            }
            "sent", "received" -> {
                val want = if (tab == "sent") "out" else "in"
                val us = State.rel.filter { it.value == want }.keys.map { State.user(it) }.filter(::match)
                if (us.isEmpty()) empty(box, if (tab == "sent") "no requests sent" else "no requests", if (tab == "sent") "requests you send show up here until they're accepted." else "when someone adds you, you'll see it here.")
                us.forEach { requestRow(box, it, want == "in") }
            }
        }
        box.addView(View(this), lp(MATCH, dp(20)))
        if (searchField?.hasFocus() != true) Motion.stagger(box, 18)
    }

    private fun empty(box: LinearLayout, title: String, sub: String) {
        val v = vertical().apply { gravity = Gravity.CENTER_HORIZONTAL; setPadding(dp(24), dp(40), dp(24), dp(10)) }
        v.addView(icon(R.drawable.ic_group, Palette.TEXT_MUTED, 40, 56), lp(dp(56), dp(56)))
        v.addView(label(title, 15f, Fonts.bold(this)).apply { gravity = Gravity.CENTER }, lp().margins(t = dp(8)))
        v.addView(label(sub, 13f, Fonts.regular(this), Palette.TEXT_MUTED).apply { gravity = Gravity.CENTER }, lp().margins(t = dp(4)))
        box.addView(v, lp())
    }

    private fun rowBase(u: User): Pair<LinearLayout, LinearLayout> {
        val row = horizontal().apply {
            val pad = if (prefs.compact) 6 else 10
            setPadding(dp(14), dp(pad), dp(10), dp(pad))
            background = pressable(rounded(0, 0f))
            isClickable = true
        }
        if (prefs.showAvatars) row.addView(AvatarView(this).apply { user = u; showStatus = true }, lp(dp(if (prefs.compact) 36 else 44), dp(if (prefs.compact) 36 else 44)).margins(r = dp(12)))
        val texts = vertical()
        row.addView(texts, lp(0, WRAP, 1f))
        return row to texts
    }

    private fun personRow(box: LinearLayout, u: User, last: Msg?) {
        val (row, texts) = rowBase(u)
        val unread = State.unread[Keys.dmConv(State.myName, u.u)] ?: 0
        val nameLine = horizontal()
        nameLine.addView(label(u.name, 15f, Fonts.bold(this)).apply { setSingleLine(); ellipsize = TextUtils.TruncateAt.END }, lp(0, WRAP, 1f))
        if (u.bot) nameLine.addView(label("BOT", 10f, Fonts.monoBold(this), Palette.ON_ACCENT).apply { setPadding(dp(5), dp(2), dp(5), dp(2)); background = rounded(Palette.ACCENT, dp(4).toFloat()) }, lp(WRAP, WRAP).margins(l = dp(6)))
        texts.addView(nameLine, lp())
        val sub = when {
            last != null -> (if (last.from == State.myName) "you: " else "") + (last.text.ifBlank { Att.word(last) ?: if (last.hasImg) "a picture" else "" }) + " • " + Time.ago(last.ts)
            else -> statusWord(u.status)
        }
        texts.addView(label(sub, 13f, if (unread > 0) Fonts.bold(this) else Fonts.regular(this), if (unread > 0) Palette.WHITE else Palette.TEXT_DIM).apply { setSingleLine(); ellipsize = TextUtils.TruncateAt.END }, lp().margins(t = dp(2)))
        if (unread > 0) row.addView(label(if (unread > 99) "99+" else "$unread", 11f, Fonts.bold(this), Palette.WHITE).apply {
            gravity = Gravity.CENTER; setPadding(dp(6), dp(2), dp(6), dp(2)); background = rounded(Palette.RED, dp(10).toFloat())
        }, lp(WRAP, WRAP).margins(l = dp(6)))
        row.setOnClickListener { startActivity(ChatActivity.dmIntent(this, u.u)) }
        row.setOnLongClickListener { Sheets.profile(this, u.u); true }
        box.addView(row, lp())
    }

    private fun requestRow(box: LinearLayout, u: User, incoming: Boolean) {
        val (row, texts) = rowBase(u)
        texts.addView(label(u.name, 15f, Fonts.bold(this)), lp())
        texts.addView(label("@${u.u}", 13f, Fonts.mono(this), Palette.TEXT_DIM), lp().margins(t = dp(2)))
        if (incoming) row.addIcon(iconButton(R.drawable.ic_check, "accept", Palette.GREEN) {
            Net.call("friend_accept", "username" to u.u) { _, err -> if (err != null) toast(err) else toast("you're now friends with ${u.name}") }
        })
        row.addIcon(iconButton(R.drawable.ic_close, if (incoming) "decline" else "cancel request", Palette.TEXT_DIM) {
            Net.call("friend_remove", "username" to u.u) { _, err -> if (err != null) toast(err) }
        })
        row.setOnClickListener { Sheets.profile(this, u.u) }
        box.addView(row, lp())
    }

    private fun addFriend() {
        prompt("add a friend", "username", message = "type their username exactly, like alijahplayz.", ok = "send request") { t ->
            val n = t.trim().removePrefix("@").lowercase(); if (n.isEmpty()) return@prompt
            Net.call("friend_request", "username" to n) { d, err ->
                if (d == null) toast(err ?: "couldn't send that") else toast(if (d.optString("result") == "accepted") "you're now friends" else "request sent to @$n")
            }
        }
    }

    // ---- a server: banner and channels ----
    private fun buildServer(s: Server) {
        val col = vertical()
        val headBox = FrameLayout(this)
        headBox.addView(BannerView(this).apply { set(s.theme, s.pattern, s.banner, s.id, s.anim); fadeBottom = true }, flp(MATCH, MATCH))
        val banner = vertical().apply { setPadding(dp(16), dp(64), dp(12), dp(14)) }
        headBox.addView(banner, flp(MATCH, WRAP))
        val nameRow = horizontal()
        nameRow.addView(label(s.name, 20f, Fonts.bold(this), Palette.WHITE).apply { setSingleLine(); ellipsize = TextUtils.TruncateAt.END; setShadowLayer(10f, 0f, 1f, Palette.BLACK) }, lp(0, WRAP, 1f))
        nameRow.addIcon(iconButton(R.drawable.ic_more_vert, "server menu") { serverMenu(s) })
        banner.addView(nameRow, lp())
        val mine = s.owner == State.myName
        val info = horizontal()
        info.addIcon(icon(if (mine) R.drawable.ic_crown else R.drawable.ic_group, if (mine) Palette.YELLOW else Palette.WHITE, 16, 20), 20)
        info.addView(label((if (mine) "you own this server · " else "") + "${s.members.size} members · ${s.onlineCount()} online" + if (prefs.serverMuted(s.id)) " · muted" else "", 12f, Fonts.regular(this), Palette.WHITE).apply { setShadowLayer(8f, 0f, 1f, Palette.BLACK) }, lp(0, WRAP, 1f).margins(l = dp(4)))
        banner.addView(info, lp().margins(t = dp(4)))
        if (s.desc.isNotBlank()) banner.addView(label(s.desc, 13f, Fonts.regular(this), Palette.TEXT_DIM), lp().margins(t = dp(6)))
        col.addView(headBox, lp())

        val search = field("search users or channels").apply { setText(filter); setSelection(filter.length) }
        col.addView(search, lp().margins(l = dp(12), r = dp(12), t = dp(10), b = dp(4)))
        val chBox = vertical()
        col.addView(chBox, lp())

        fun fill() {
            chBox.removeAllViews()
            val f = filter.trim().lowercase()
            val actions = horizontal().apply { setPadding(dp(10), dp(4), dp(10), dp(4)) }
            fun act(res: Int, text: String, onClick: () -> Unit) {
                val a = horizontal().apply { setPadding(dp(10), dp(8), dp(12), dp(8)); background = pressable(rounded(Palette.CHIP, dp(18).toFloat())); isClickable = true; setOnClickListener { onClick() } }
                a.addIcon(icon(res, Palette.WHITE, 18, 22), 22)
                a.addView(label(text, 13f, Fonts.bold(this)), lp(WRAP, WRAP).margins(l = dp(6)))
                actions.addView(a, lp(WRAP, WRAP).margins(r = dp(8)))
            }
            if (s.can("create_invite")) act(R.drawable.ic_person_add, "invite") { invite(s) }
            act(R.drawable.ic_group, "members") { Sheets.members(this, s) }
            act(R.drawable.ic_settings, if (s.isMod) "server settings" else "server info") { startActivity(Intent(this, ServerSettingsActivity::class.java).putExtra("id", s.id)) }
            chBox.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(actions) }, lp().margins(b = dp(6)))

            for (ch in s.channels.filter { f.isEmpty() || it.name.contains(f) }) channelRow(chBox, s, ch)
            if (f.isNotEmpty()) {
                val people = s.members.map { State.user(it.u).copy(status = it.status) }.filter { it.u.contains(f) || it.name.lowercase().contains(f) }
                if (people.isNotEmpty()) chBox.addView(label("people", 12f, Fonts.bold(this), Palette.TEXT_MUTED), lp().margins(l = dp(16), t = dp(12), b = dp(4)))
                for (u in people) {
                    val r = horizontal().apply { setPadding(dp(16), dp(6), dp(12), dp(6)); background = pressable(rounded(0, 0f)); isClickable = true; setOnClickListener { Sheets.profile(this@HomeActivity, u.u, s) } }
                    r.addView(AvatarView(this).apply { user = u; showStatus = true }, lp(dp(30), dp(30)).margins(r = dp(10)))
                    r.addView(label(u.name, 14f, Fonts.bold(this)), lp(0, WRAP, 1f))
                    chBox.addView(r, lp())
                }
            } else {
                chBox.addView(label("nothing else <:|", 12f, Fonts.mono(this), Palette.TEXT_MUTED).apply { gravity = Gravity.CENTER }, lp().margins(t = dp(24), b = dp(24)))
            }
        }
        search.onChange { filter = it; fill() }
        searchField = search; relist = { fill() }
        fill()
        if (searchField?.hasFocus() != true) Motion.stagger(chBox, 18)
        main.addView(ScrollView(this).apply { addView(col) }, FrameLayout.LayoutParams(MATCH, MATCH))
    }

    private fun channelRow(box: LinearLayout, s: Server, ch: Channel) {
        val unread = State.unread["ch:${ch.id}"] ?: 0
        val row = horizontal().apply {
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = pressable(rounded(Palette.PANEL, dp(10).toFloat()))
            isClickable = true
        }
        row.addIcon(icon(if (ch.isVoice) R.drawable.ic_volume_up else R.drawable.ic_tag, if (unread > 0) Palette.WHITE else Palette.TEXT_DIM, 20, 26), 26)
        val t = vertical()
        t.addView(label(ch.name, 15f, Fonts.bold(this), if (unread > 0 || ch.isVoice) Palette.WHITE else Palette.TEXT_DIM), lp())
        val inVoice = s.voice[ch.id] ?: emptyList()
        val sub = if (ch.isVoice) (if (inVoice.isEmpty()) "no one's here" else "${inVoice.size} talking") else if (ch.topic.isNotBlank()) ch.topic else "${s.onlineCount()} online"
        t.addView(label(sub, 12f, Fonts.regular(this), Palette.TEXT_MUTED).apply { setSingleLine(); ellipsize = TextUtils.TruncateAt.END }, lp().margins(t = dp(2)))
        row.addView(t, lp(0, WRAP, 1f).margins(l = dp(8)))
        if (unread > 0) row.addView(View(this).apply { background = oval(Palette.WHITE) }, lp(dp(8), dp(8)))
        box.addView(row, lp().margins(l = dp(10), r = dp(10), t = dp(6)))
        if (ch.isVoice) for (u in inVoice) {
            val r = horizontal().apply { setPadding(dp(46), dp(4), dp(12), dp(4)) }
            val av = AvatarView(this).apply { user = State.user(u); speaking = (System.currentTimeMillis() - (Voice.speakingAt[if (u == State.myName) "me" else u] ?: 0)) < 400 }
            r.addView(av, lp(dp(24), dp(24)).margins(r = dp(8)))
            r.addView(label(State.user(u).name, 13f, Fonts.regular(this), Palette.TEXT_DIM), lp(0, WRAP, 1f))
            if (Voice.remoteMuted[u] == true) r.addIcon(icon(R.drawable.ic_mic_off, Palette.TEXT_MUTED, 16, 22), 22)
            if (Voice.remoteDeaf[u] == true) r.addIcon(icon(R.drawable.ic_headset_off, Palette.TEXT_MUTED, 16, 22), 22)
            box.addView(r, lp())
        }
        row.setOnClickListener {
            if (ch.isVoice) startActivity(Intent(this, VoiceActivity::class.java).putExtra("cid", ch.id))
            else startActivity(ChatActivity.channelIntent(this, ch.id))
        }
        row.setOnLongClickListener { ServerSettingsActivity.channelMenu(this, s, ch); true }
        if (!ch.isVoice && prefs.channelMuted(ch.id)) row.alpha = 0.55f
    }

    private fun serverMenu(s: Server) {
        val mine = s.owner == State.myName
        val muted = prefs.serverMuted(s.id)
        val items = mutableListOf<String>()
        if (s.can("create_invite")) items.add("invite people")
        items.add(if (s.isMod) "server settings" else "server info")
        items.add("members")
        items.add("mark as read")
        items.add(if (muted) "unmute server" else "mute server")
        if (!mine) items.add("leave server")
        if (!mine) items.add("report server")
        dialog().setTitle(s.name).setItems(items.toTypedArray()) { _, i ->
            when (items[i]) {
                "invite people" -> invite(s)
                "server settings", "server info" -> startActivity(Intent(this, ServerSettingsActivity::class.java).putExtra("id", s.id))
                "members" -> Sheets.members(this, s)
                "mark as read" -> { s.channels.forEach { State.unread.remove("ch:${it.id}") }; refresh() }
                "mute server", "unmute server" -> { prefs.set("mute_${s.id}", !muted); toast(if (muted) "${s.name} unmuted" else "${s.name} muted. you'll still hear about mentions."); refresh() }
                "report server" -> Reports.open(this, s.name, org.json.JSONObject().put("kind", "server").put("sid", s.id))
                "leave server" -> confirm("leave ${s.name}?", "you can join again with an invite.", "leave", true) {
                    Net.call("server_leave", "id" to s.id) { _, err -> if (err != null) toast(err) }
                }
            }
        }.show()
    }

    private fun invite(s: Server) {
        val code = s.invite ?: return
        val link = "turnip://invite/$code"
        val d = dialog().setTitle("invite people to ${s.name}")
            .setMessage("share this link. in turnip, people tap it in a chat, or type the code $code under add a server.\n\n$link")
            .setPositiveButton("copy link") { _, _ ->
                (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("turnip invite", link)); toast("invite copied", Popup.Kind.OK)
            }
            .setNeutralButton("share") { _, _ -> startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "join ${s.name} on turnip: $link (or type the code $code in turnip)"), "share invite")) }
        d.setNegativeButton("custom invites") { _, _ -> startActivity(Intent(this, ServerSettingsActivity::class.java).putExtra("id", s.id).putExtra("page", "invites")) }
        d.show()
    }

    private fun addServer() {
        dialog().setTitle("add a server").setItems(arrayOf("create my own server", "join with an invite", "explore public servers")) { _, i ->
            when (i) {
                0 -> prompt("create a server", "server name", "${State.me?.name ?: ""}'s server".trimStart('\''), message = "it gets a random look. you can change it in server settings.", ok = "create") { n ->
                    if (n.isBlank()) return@prompt
                    Net.call("server_create", "name" to n.trim()) { d, err ->
                        if (d == null) { toast(err ?: "couldn't create it", Popup.Kind.ERROR); return@call }
                        val sv = Server.from(d.getJSONObject("server")); State.servers[sv.id] = sv; selected = sv.id; refresh()
                        toast("${sv.name} is ready", Popup.Kind.OK)
                    }
                }
                1 -> prompt("join a server", "invite code or link", mono = true, ok = "join") { text ->
                    val code = Joins.codeFrom(text)
                    if (code == null) { toast("that doesn't look like an invite", Popup.Kind.WARN); return@prompt }
                    Joins.join(this, code = code) { sv -> if (sv != null) { selected = sv.id; refresh() } }
                }
                2 -> startActivity(Intent(this, ExploreActivity::class.java))
            }
        }.show()
    }

    // ---- profile bar (page 4: name, @handle, mic toggle, up arrow) ----
    private fun buildProfileBar() {
        val me = State.me ?: User(prefs.lastUser, prefs.lastUser)
        profileBar.removeAllViews()
        // grey like the rest of the app until you customize your profile
        val fg = Looks.textOver(me.theme)
        profileBar.background = Looks.gradient(me.theme)
        profileBar.setPadding(dp(12), dp(8), dp(6), dp(8))
        profileBar.addView(AvatarView(this).apply { user = me; showStatus = true; overrideStatus = State.statusPref.takeIf { Net.state == Net.St.READY } ?: "offline" }, lp(dp(40), dp(40)))
        val t = vertical().apply { isClickable = true; setOnClickListener { Sheets.profile(this@HomeActivity, me.u) } }
        val nl = horizontal()
        nl.addView(label(me.name, 15f, Fonts.bold(this), fg).apply { setSingleLine(); ellipsize = TextUtils.TruncateAt.END }, lp(WRAP, WRAP))
        if (me.isOwner) nl.addIcon(icon(R.drawable.ic_crown, if (me.theme == null) Palette.YELLOW else fg, 14, 20, "turnip owner"), 20, l = dp(4))
        t.addView(nl, lp())
        val handle = if (Voice.active) "in voice · ${State.serverOfChannel(Voice.channelId!!)?.channels?.firstOrNull { it.id == Voice.channelId }?.name ?: ""}" else "@${me.u}"
        t.addView(label(handle, 12f, Fonts.mono(this), colorWithAlpha(fg, 200)).apply { setSingleLine(); ellipsize = TextUtils.TruncateAt.END }, lp().margins(t = dp(2)))
        profileBar.addView(t, lp(0, WRAP, 1f).margins(l = dp(10)))
        if (Voice.active) {
            profileBar.addIcon(iconButton(R.drawable.ic_call_end, "leave voice", fg) { Voice.leave() })
            profileBar.addIcon(iconButton(if (Voice.muted) R.drawable.ic_mic_off else R.drawable.ic_mic, if (Voice.muted) "unmute" else "mute", fg) { Voice.setMuted(!Voice.muted) })
        } else {
            val muted = prefs.startMuted
            profileBar.addIcon(iconButton(if (muted) R.drawable.ic_mic_off else R.drawable.ic_mic, if (muted) "join voice unmuted" else "join voice muted", fg) {
                prefs.set("start_muted", !muted); toast(if (!muted) "you'll join voice chats muted" else "you'll join voice chats with your mic on"); buildProfileBar()
            })
        }
        profileBar.addIcon(iconButton(R.drawable.ic_chevron_right, "status and profile", fg) { Sheets.status(this) }.apply { rotation = -90f })
    }

    companion object {
        fun statusWord(s: String) = when (s) { "online" -> "online"; "idle" -> "idle"; "dnd" -> "do not disturb"; else -> "offline" }
    }
}
