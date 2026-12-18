package app.turnip

import android.app.Dialog
import android.content.Intent
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject

/** A bot as Discover, profiles and settings show it. */
data class BotCmd(val name: String, val desc: String, val args: String)

data class BotInfo(
    val u: String, val name: String, val desc: String, val color: String, val avatar: String?, val official: Boolean, val kind: String,
    val owner: String, val perms: List<String>, val commands: List<BotCmd>, val listed: Boolean, val servers: Int,
    val authorized: Boolean, val mine: Boolean, val full: JSONObject?,
) {
    val user get() = User(u, name, desc, color, avatar, "online", bot = true, official = official)
    companion object {
        fun cmds(a: JSONArray?) = a?.objects()?.map { BotCmd(it.optString("name"), it.optString("desc"), it.optString("args")) } ?: emptyList()
        fun from(o: JSONObject) = BotInfo(
            o.getString("u"), o.optString("name", o.getString("u")), o.optString("desc"), o.optString("color", "#9CA3AF"), o.str("avatar"),
            o.optBoolean("official"), o.optString("kind", "custom"), o.optString("owner"), o.optJSONArray("perms")?.strings() ?: emptyList(),
            cmds(o.optJSONArray("commands")), o.optBoolean("listed"), o.optInt("servers"), o.optBoolean("authorized"), o.optBoolean("mine"), o.optJSONObject("full"),
        )
    }
}

/**
 * Bots: turnip's four official ones (turnip, turns, sprout and radish) and the ones people make.
 * A bot has to be authorized before it can DM you, and added to a server (with the permissions you
 * pick) before it does anything there. Every bot has a manual you can save as a PDF.
 */
object Bots {
    /** What each permission lets a bot do, in plain words. */
    val PERM_WORDS = linkedMapOf(
        "send_messages" to "send messages",
        "read_messages" to "read messages in the server, for commands, auto-mod, levels and keyword replies",
        "manage_messages" to "delete messages (auto-mod and /purge)",
        "manage_roles" to "give and take roles, never ones with moderator powers",
        "manage_channels" to "change channels: slow mode, lock and unlock",
    )
    /** Roles a bot is allowed to hand out: nothing beyond what every member gets. */
    private val SAFE = setOf("send_messages", "attach_files", "use_stickers", "speak", "create_invite")
    fun safeRoles(s: Server) = s.roles.filter { r -> r.perms.all { it in SAFE } }

    fun badge(a: BaseActivity, official: Boolean, small: Boolean = false): View = a.horizontal().apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(a.dp(if (small) 4 else 5), a.dp(1), a.dp(if (small) 4 else 6), a.dp(1)); background = rounded(Palette.ACCENT, a.dp(4).toFloat())
        if (official) addIcon(a.icon(R.drawable.ic_check, Palette.ON_ACCENT, if (small) 9 else 11, if (small) 11 else 13), if (small) 11 else 13)
        addView(a.label(if (official) "BOT" else "APP", if (small) 9.5f else 10f, Fonts.monoBold(a), Palette.ON_ACCENT), lp(WRAP, WRAP).margins(l = if (official) a.dp(2) else 0))
    }

    /** A bot's profile: what it does, its commands, and buttons to authorize it, add it to a server or get its manual. */
    fun sheet(a: BaseActivity, u: String, serverId: String? = null) {
        Net.call("bot_info", "u" to u) { d, err ->
            if (d == null) { Errors.show(a, err, "couldn't load that bot"); return@call }
            val b = BotInfo.from(d.getJSONObject("bot"))
            val servers = d.optJSONArray("servers")?.objects() ?: emptyList()
            val box = a.vertical().apply { setPadding(a.dp(18), a.dp(6), a.dp(18), a.dp(18)) }
            lateinit var dlg: Dialog
            val top = a.horizontal().apply { gravity = Gravity.CENTER_VERTICAL }
            top.addView(AvatarView(a).apply { user = b.user }, lp(a.dp(64), a.dp(64)))
            val names = a.vertical()
            val nr = a.horizontal().apply { gravity = Gravity.CENTER_VERTICAL }
            nr.addView(a.label(b.name, 21f, Fonts.bold(a)).apply { setSingleLine(); ellipsize = TextUtils.TruncateAt.END }, lp(WRAP, WRAP))
            nr.addView(badge(a, b.official), lp(WRAP, WRAP).margins(l = a.dp(6)))
            names.addView(nr, lp())
            names.addView(a.label("@${b.u} · " + (if (b.official) "made by turnip" else "made by @${b.owner}") + if (b.servers > 0) " · in ${b.servers} servers" else "", 12.5f, Fonts.mono(a), Palette.TEXT_DIM).apply { maxLines = 2 }, lp().margins(t = a.dp(2)))
            top.addView(names, lp(0, WRAP, 1f).margins(l = a.dp(12)))
            box.addView(top, lp())
            if (b.desc.isNotBlank()) box.addView(a.label(b.desc, 14f, Fonts.regular(a)).apply { setLineSpacing(0f, 1.2f) }, lp().margins(t = a.dp(12)))

            fun head(t: String) = box.addView(a.label(t, 12f, Fonts.bold(a), Palette.TEXT_MUTED), lp().margins(t = a.dp(14), b = a.dp(4)))
            if (b.perms.isNotEmpty() && b.kind != "helper") {
                head("in a server it asks to")
                for (p in b.perms) box.addView(a.label("· " + (PERM_WORDS[p] ?: p), 13f, Fonts.regular(a), Palette.TEXT_DIM), lp().margins(t = a.dp(2)))
            }
            if (b.commands.isNotEmpty()) {
                head("commands")
                for (c in b.commands.take(10)) box.addView(cmdLine(a, c), lp().margins(t = a.dp(3)))
                if (b.commands.size > 10) box.addView(a.label("and ${b.commands.size - 10} more in the manual", 12.5f, Fonts.regular(a), Palette.TEXT_MUTED), lp().margins(t = a.dp(3)))
            }

            val acts = a.vertical()
            fun btn(text: String, primary: Boolean, f: () -> Unit) {
                val v = if (primary) a.primaryButton(text) else a.secondaryButton(text)
                v.setOnClickListener { f() }
                acts.addView(v, lp().margins(t = a.dp(8)))
            }
            if (b.mine) btn("edit your bot", true) { dlg.dismiss(); a.startActivity(Intent(a, BotEditActivity::class.java).putExtra("u", b.u)) }
            if (!b.authorized) btn("authorize ${b.name}", !b.mine) {
                consentPersonal(a, b) { dlg.dismiss(); sheet(a, u, serverId) }
            } else btn("message ${b.name}", false) { dlg.dismiss(); a.startActivity(ChatActivity.dmIntent(a, b.u)) }
            if (b.kind != "helper") {
                val canAdd = servers.filter { !it.optBoolean("has") }
                btn(if (servers.isEmpty()) "add to a server" else if (canAdd.isEmpty()) "in all your servers" else "add to a server", false) {
                    if (servers.isEmpty()) { a.toast("you need manage server in a server to add bots there"); return@btn }
                    if (canAdd.isEmpty()) { a.toast("${b.name} is already in every server you manage"); return@btn }
                    val pre = canAdd.firstOrNull { it.optString("id") == serverId }
                    if (pre != null) { dlg.dismiss(); consentServer(a, b, pre.optString("id"), pre.optString("name"), null) }
                    else a.dialog().setTitle("add ${b.name} to...").setItems(canAdd.map { it.optString("name") }.toTypedArray()) { _, i ->
                        dlg.dismiss(); consentServer(a, b, canAdd[i].optString("id"), canAdd[i].optString("name"), null)
                    }.show()
                }
            }
            btn("get the manual (PDF)", false) { dlg.dismiss(); ManualActivity.open(a, b.u) }
            box.addView(acts, lp().margins(t = a.dp(8)))
            if (b.authorized && b.kind != "helper") box.addView(a.linkText("remove authorization").apply {
                gravity = Gravity.CENTER
                setOnClickListener { dlg.dismiss(); Net.call("bot_deauthorize", "u" to b.u) { _, e -> a.toast(e ?: "${b.name} can't message you anymore") } }
            }, lp().margins(t = a.dp(10)))
            if (!b.official && !b.mine) box.addView(a.linkText("report this bot").apply {
                gravity = Gravity.CENTER
                setOnClickListener { dlg.dismiss(); Reports.open(a, b.name, JSONObject().put("kind", "user").put("u", b.u)) }
            }, lp().margins(t = a.dp(6)))
            dlg = Sheets.sheet(a, box)
            Motion.stagger(box, 16)
        }
    }

    fun cmdLine(a: BaseActivity, c: BotCmd): View = a.vertical().apply {
        addView(a.label("/" + c.name + if (c.args.isNotBlank()) " " + c.args else "", 13f, Fonts.monoBold(a), Palette.ACCENT), lp())
        if (c.desc.isNotBlank()) addView(a.label(c.desc, 12.5f, Fonts.regular(a), Palette.TEXT_DIM), lp())
    }

    /** Authorizing a bot for yourself: it can DM you and you can use its commands. */
    fun consentPersonal(a: BaseActivity, b: BotInfo, done: () -> Unit) {
        val msg = "${b.name} will be able to send you messages and answer your commands in DMs. it can't see your other chats, and you can remove it any time in settings > authorized apps." +
            if (!b.official) "\n\n${b.name} was made by @${b.owner}, not by turnip." else ""
        a.confirm("authorize ${b.name}?", msg, "authorize") {
            Net.call("bot_authorize", "u" to b.u) { d, err -> if (d == null) Errors.show(a, err, "couldn't authorize that bot") else { a.toast("${b.name} is authorized. its manual is in your DMs", Popup.Kind.OK); done() } }
        }
    }

    /**
     * Adding a bot to a server, or changing what it may do there. Every permission can be turned off;
     * the features that need it just stop working.
     */
    fun consentServer(a: BaseActivity, b: BotInfo, sid: String, sname: String, current: List<String>?, done: () -> Unit = {}) {
        val box = a.vertical().apply { setPadding(a.dp(18), a.dp(6), a.dp(18), a.dp(18)) }
        lateinit var dlg: Dialog
        val top = a.horizontal().apply { gravity = Gravity.CENTER_VERTICAL }
        top.addView(AvatarView(a).apply { user = b.user }, lp(a.dp(48), a.dp(48)))
        top.addView(a.label(if (current == null) "add ${b.name} to $sname?" else "what ${b.name} can do in $sname", 18f, Fonts.bold(a)).apply { maxLines = 2 }, lp(0, WRAP, 1f).margins(l = a.dp(12)))
        box.addView(top, lp())
        box.addView(a.label(if (b.official) "an official turnip bot." else "made by @${b.owner}, not by turnip. only add bots you trust.", 12.5f, Fonts.regular(a), Palette.TEXT_MUTED), lp().margins(t = a.dp(8)))
        box.addView(a.label("${b.name} will be able to:", 12f, Fonts.bold(a), Palette.TEXT_MUTED), lp().margins(t = a.dp(14), b = a.dp(4)))
        val picked = (current ?: b.perms).toMutableSet()
        for (p in b.perms) {
            val r = a.horizontal().apply { gravity = Gravity.CENTER_VERTICAL; setPadding(a.dp(12), a.dp(10), a.dp(8), a.dp(10)); background = rounded(Palette.FIELD, a.dp(12).toFloat()) }
            r.addView(a.label(PERM_WORDS[p] ?: p, 13.5f, Fonts.regular(a)), lp(0, WRAP, 1f))
            r.addView(Switch(a).apply { isChecked = p in picked; setOnCheckedChangeListener { _, on -> if (on) picked.add(p) else picked.remove(p) } }, lp(WRAP, WRAP))
            box.addView(r, lp().margins(t = a.dp(6)))
        }
        box.addView(a.label("you can change this later in server settings > bots. bots never get moderator roles or admin.", 12f, Fonts.regular(a), Palette.TEXT_MUTED), lp().margins(t = a.dp(10)))
        val go = a.primaryButton(if (current == null) "authorize and add" else "save")
        go.setOnClickListener {
            val perms = JSONArray(b.perms.filter { it in picked })
            if (current == null) Net.call("bot_add", "id" to sid, "u" to b.u, "perms" to perms) { d, err ->
                if (d == null) Errors.show(a, err, "couldn't add that bot") else { dlg.dismiss(); a.toast("${b.name} joined $sname. its manual is in your DMs", Popup.Kind.OK); done() }
            } else Net.call("bot_perms", "id" to sid, "u" to b.u, "perms" to perms) { d, err ->
                if (d == null) Errors.show(a, err, "couldn't save that") else { dlg.dismiss(); a.toast("saved", Popup.Kind.OK); done() }
            }
        }
        box.addView(go, lp().margins(t = a.dp(14)))
        dlg = Sheets.sheet(a, box)
    }

    /** A bot list row: picture, name, badge and one line about it. */
    fun row(a: BaseActivity, b: BotInfo, sub: String, end: View? = null, tap: () -> Unit): LinearLayout {
        val r = a.horizontal().apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(a.dp(12), a.dp(12), a.dp(10), a.dp(12))
            background = a.pressable(rounded(Palette.PANEL, a.dp(14).toFloat())); isClickable = true; setOnClickListener { tap() }
        }
        r.addView(AvatarView(a).apply { user = b.user }, lp(a.dp(46), a.dp(46)))
        val t = a.vertical()
        val nr = a.horizontal().apply { gravity = Gravity.CENTER_VERTICAL }
        nr.addView(a.label(b.name, 15.5f, Fonts.bold(a)).apply { setSingleLine(); ellipsize = TextUtils.TruncateAt.END }, lp(WRAP, WRAP))
        nr.addView(badge(a, b.official, true), lp(WRAP, WRAP).margins(l = a.dp(6)))
        t.addView(nr, lp())
        t.addView(a.label(sub, 12.5f, Fonts.regular(a), Palette.TEXT_DIM).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END }, lp().margins(t = a.dp(2)))
        r.addView(t, lp(0, WRAP, 1f).margins(l = a.dp(12)))
        end?.let { r.addView(it, lp(WRAP, WRAP).margins(l = a.dp(8))) }
        return r
    }
}

/** Discover bots, the bots you've authorized, and the bots you've made. */
class BotsActivity : BaseActivity() {
    private lateinit var list: LinearLayout
    private lateinit var tabs: LinearLayout
    private var page = "discover"
    private var query = ""
    private val onState: (String) -> Unit = { if (it == "bots") load() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (prefs.token == null) return
        page = intent.getStringExtra("page") ?: "discover"
        val root = vertical().apply { setBackgroundColor(Palette.BLACK) }
        root.addView(topBar("bots", iconButton(R.drawable.ic_refresh, "refresh") { load() }), lp())
        tabs = horizontal().apply { setPadding(dp(12), dp(2), dp(12), dp(6)) }
        root.addView(tabs, lp())
        list = vertical().apply { setPadding(dp(12), dp(4), dp(12), dp(24)) }
        root.addView(ScrollView(this).apply { addView(list) }, lp(MATCH, 0, 1f))
        setContentView(root)
        drawTabs()
    }

    override fun onStart() { super.onStart(); State.listen(onState); load() }
    override fun onStop() { super.onStop(); State.unlisten(onState) }

    private fun drawTabs() {
        tabs.removeAllViews()
        for ((k, t) in listOf("discover" to "discover", "apps" to "authorized", "mine" to "my bots")) {
            val on = k == page
            tabs.addView(label(t, 13.5f, Fonts.bold(this), if (on) Palette.ON_ACCENT else Palette.WHITE).apply {
                gravity = Gravity.CENTER; setPadding(dp(14), dp(8), dp(14), dp(8))
                background = pressable(rounded(if (on) Palette.ACCENT else Palette.PANEL, dp(18).toFloat())); isClickable = true
                setOnClickListener { page = k; drawTabs(); load() }
            }, lp(WRAP, WRAP).margins(r = dp(8)))
        }
    }

    private fun msg(t: String, color: Int = Palette.TEXT_MUTED) = list.addView(label(t, 13f, Fonts.regular(this), color).apply { setLineSpacing(0f, 1.2f) }, lp().margins(t = dp(12)))

    private fun load() {
        list.removeAllViews()
        when (page) {
            "apps" -> apps()
            "mine" -> mine()
            else -> discover()
        }
    }

    private fun discover() {
        val search = field("search bots").apply { setText(query); imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH; setSingleLine() }
        search.setOnEditorActionListener { _, _, _ -> query = search.text.toString().trim(); hideKeyboard(search); load(); true }
        list.addView(search, lp().margins(t = dp(4)))
        val box = vertical(); list.addView(box, lp())
        box.addView(label("loading...", 13f, Fonts.regular(this), Palette.TEXT_MUTED), lp().margins(t = dp(12)))
        Net.call("bots_discover", "q" to query) { d, err ->
            box.removeAllViews()
            if (d == null) { box.addView(label(Errors.plain(err) ?: "couldn't load bots", 13f, Fonts.regular(this), Palette.RED), lp().margins(t = dp(12))); return@call }
            val bots = d.getJSONArray("bots").objects().map { BotInfo.from(it) }
            if (bots.isEmpty()) box.addView(label(if (query.isEmpty()) "no bots yet" else "no bots match \"$query\"", 15f, Fonts.bold(this)), lp().margins(t = dp(16)))
            val official = bots.filter { it.official }; val others = bots.filter { !it.official }
            fun group(t: String, items: List<BotInfo>) {
                if (items.isEmpty()) return
                box.addView(label(t, 12f, Fonts.bold(this), Palette.TEXT_MUTED), lp().margins(t = dp(16), b = dp(2)))
                for (b in items) box.addView(Bots.row(this, b, b.desc.ifBlank { "no description" } + if (b.servers > 0) " · in ${b.servers} servers" else "",
                    if (b.authorized) icon(R.drawable.ic_check, Palette.GREEN, 18, 24) else null) { Bots.sheet(this, b.u) }, lp().margins(t = dp(8)))
            }
            group("made by turnip", official)
            group("made by people on turnip", others)
            val r = d.optJSONObject("rules")
            box.addView(label("anyone can make a bot in my bots. to be listed here a bot needs a picture, a description of ${r?.optInt("descLen", 20) ?: 20}+ letters, ${r?.optInt("commands", 2) ?: 2}+ commands, a manual, and has to be a day old.", 12f, Fonts.regular(this), Palette.TEXT_MUTED), lp().margins(t = dp(18)))
            Motion.stagger(box, 30)
        }
    }

    private fun apps() {
        msg("bots you've authorized can send you messages and answer your commands. turnip is authorized on every account.")
        Net.call("my_apps") { d, err ->
            if (d == null) { msg(Errors.plain(err) ?: "couldn't load your apps", Palette.RED); return@call }
            val bots = d.getJSONArray("bots").objects().map { BotInfo.from(it) }
            if (bots.isEmpty()) msg("you haven't authorized any bots yet. find some in discover.")
            for (b in bots) {
                val end = if (b.kind == "helper") null else secondaryButton("remove").apply {
                    setPadding(dp(12), dp(6), dp(12), dp(6))
                    setOnClickListener { confirm("remove ${b.name}?", "${b.name} won't be able to message you. you can authorize it again later.", "remove", true) {
                        Net.call("bot_deauthorize", "u" to b.u) { _, e -> if (e != null) toast(e) else load() } } }
                }
                list.addView(Bots.row(this, b, if (b.official) "official turnip bot" else "made by @${b.owner}", end) { Bots.sheet(this, b.u) }, lp().margins(t = dp(8)))
            }
            Motion.stagger(list, 30)
        }
    }

    private fun mine() {
        msg("make your own bot, no code needed. give it commands with replies, keyword replies, a welcome message and a manual. it runs inside turnip, so it's always online.")
        Net.call("my_bots") { d, err ->
            if (d == null) { msg(Errors.plain(err) ?: "couldn't load your bots", Palette.RED); return@call }
            val bots = d.getJSONArray("bots").objects().map { BotInfo.from(it) }
            val max = d.optInt("max", 5)
            for (b in bots) {
                val problems = b.full?.optJSONArray("problems")?.strings() ?: emptyList()
                val sub = "${b.commands.size} commands · " + when { b.listed -> "on discover"; b.full?.optBoolean("listedWanted") == true -> "waiting for discover"; else -> "private" } +
                    if (problems.isNotEmpty() && !b.listed) " · ${problems.size} things left for discover" else ""
                list.addView(Bots.row(this, b, sub) { startActivity(Intent(this, BotEditActivity::class.java).putExtra("u", b.u)) }, lp().margins(t = dp(8)))
            }
            if (bots.size < max) {
                val mk = primaryButton("make a bot")
                mk.setOnClickListener { create() }
                list.addView(mk, lp().margins(t = dp(16)))
                list.addView(label("you can make ${max - bots.size} more.", 12f, Fonts.regular(this), Palette.TEXT_MUTED).apply { gravity = Gravity.CENTER }, lp().margins(t = dp(6)))
            } else msg("you've made $max bots, the most for now.")
        }
    }

    private fun create() {
        prompt("pick a username for your bot", "username", mono = true, message = "3 to 20 letters: a-z, 0-9, dot or underscore. people find your bot by this.", ok = "next") { n ->
            val name = n.trim().lowercase().removePrefix("@")
            prompt("what's its display name?", "name", initial = name, ok = "make it") { dn ->
                Net.call("bot_create", "username" to name, "name" to dn.trim()) { d, err ->
                    if (d == null) { Errors.show(this, err, "couldn't make that bot"); return@call }
                    startActivity(Intent(this, BotEditActivity::class.java).putExtra("u", d.getJSONObject("bot").getString("u")))
                }
            }
        }
    }

    companion object {
        fun open(a: BaseActivity, page: String = "discover") = a.startActivity(Intent(a, BotsActivity::class.java).putExtra("page", page))
    }
}

/** Your own bot: picture, name, description, commands, keyword replies, welcome message, manual and listing. */
class BotEditActivity : BaseActivity() {
    private lateinit var u: String
    private lateinit var body: LinearLayout
    private var bot: BotInfo? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (prefs.token == null) return
        u = intent.getStringExtra("u") ?: run { finish(); return }
        val root = vertical().apply { setBackgroundColor(Palette.BLACK) }
        root.addView(topBar("edit bot", iconButton(R.drawable.ic_menu_book, "manual") { ManualActivity.open(this, u) }), lp())
        body = vertical().apply { setPadding(dp(16), dp(4), dp(16), dp(30)) }
        root.addView(ScrollView(this).apply { addView(body) }, lp(MATCH, 0, 1f))
        setContentView(root)
        load()
    }

    private fun load() {
        Net.call("my_bots") { d, err ->
            if (d == null) { Errors.show(this, err, "couldn't load your bot"); return@call }
            val b = d.getJSONArray("bots").objects().map { BotInfo.from(it) }.firstOrNull { it.u == u } ?: run { finish(); return@call }
            bot = b; render(b)
        }
    }

    private fun save(vararg kv: Pair<String, Any?>, ok: String? = "saved") = Net.call("bot_update", "u" to u, *kv) { d, err ->
        if (d == null) { Errors.show(this, err, "couldn't save that"); return@call }
        bot = BotInfo.from(d.getJSONObject("bot")); render(bot!!); State.fire("bots"); ok?.let { toast(it, Popup.Kind.OK) }
    }

    private fun section(t: String) = body.addView(label(t, 12f, Fonts.bold(this), Palette.TEXT_MUTED), lp().margins(t = dp(20), b = dp(6)))
    private fun note(t: String) = body.addView(label(t, 12.5f, Fonts.regular(this), Palette.TEXT_MUTED).apply { setLineSpacing(0f, 1.2f) }, lp().margins(t = dp(4), b = dp(6)))
    private fun row(res: Int, title: String, sub: String?, danger: Boolean = false, f: (() -> Unit)?): LinearLayout {
        val r = horizontal().apply { setPadding(dp(12), dp(12), dp(10), dp(12)); background = pressable(rounded(Palette.PANEL, dp(12).toFloat())); isClickable = f != null; f?.let { g -> setOnClickListener { g() } } }
        r.addIcon(icon(res, if (danger) Palette.RED else Palette.WHITE, 20, 26), 26)
        val t = vertical()
        t.addView(label(title, 15f, Fonts.bold(this), if (danger) Palette.RED else Palette.WHITE).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END }, lp())
        if (sub != null) t.addView(label(sub, 12.5f, Fonts.regular(this), Palette.TEXT_MUTED).apply { maxLines = 3; ellipsize = TextUtils.TruncateAt.END }, lp().margins(t = dp(2)))
        r.addView(t, lp(0, WRAP, 1f).margins(l = dp(10)))
        body.addView(r, lp().margins(b = dp(6)))
        return r
    }

    private fun render(b: BotInfo) {
        body.removeAllViews()
        val full = b.full ?: JSONObject()
        val head = horizontal().apply { gravity = Gravity.CENTER_VERTICAL }
        head.addView(AvatarView(this).apply { user = b.user; isClickable = true; setOnClickListener { pickPicture() } }, lp(dp(72), dp(72)))
        val hn = vertical()
        val nr = horizontal().apply { gravity = Gravity.CENTER_VERTICAL }
        nr.addView(label(b.name, 20f, Fonts.bold(this)), lp(WRAP, WRAP)); nr.addView(Bots.badge(this, false), lp(WRAP, WRAP).margins(l = dp(6)))
        hn.addView(nr, lp()); hn.addView(label("@${b.u}", 13f, Fonts.mono(this), Palette.TEXT_DIM), lp())
        head.addView(hn, lp(0, WRAP, 1f).margins(l = dp(12)))
        body.addView(head, lp().margins(t = dp(10)))

        section("profile")
        row(R.drawable.ic_add_photo_alternate, "picture", if (b.avatar != null) "tap to change" else "needed for discover") { pickPicture() }
        row(R.drawable.ic_edit, "display name", b.name) { prompt("display name", "name", b.name) { save("name" to it.trim()) } }
        row(R.drawable.ic_edit, "description", b.desc.ifBlank { "what your bot does. 20 letters or more for discover" }) {
            prompt("description", "what does your bot do?", b.desc) { save("desc" to it.trim()) }
        }
        body.addView(swatches(b.color) { c -> save("color" to c, ok = null) }, lp().margins(t = dp(4), b = dp(6)))

        section("commands · ${b.commands.size} of 25")
        note("people type / and pick a command. your bot answers with the reply you write. in a reply, {user} is their name, {mention} @mentions them, {args} is what they typed after the command, {server} and {channel} are where it was used, and {random:a|b|c} picks one.")
        val cmds = full.optJSONArray("commands")?.objects() ?: emptyList()
        for ((i, c) in cmds.withIndex()) row(R.drawable.ic_terminal, "/" + c.optString("name"), (c.optString("desc").ifBlank { c.optString("reply") }) + if (c.optBoolean("eph")) " · only the person who used it sees the reply" else "") { editCommand(cmds, i) }
        if (cmds.size < 25) row(R.drawable.ic_add, "add a command", null) { editCommand(cmds, -1) }

        section("keyword replies · ${(full.optJSONArray("triggers")?.length() ?: 0)} of 25")
        note("when someone says a word or phrase in a channel your bot is in, it answers. it waits at least 10 seconds between replies in each chat. adding these asks servers to let it read messages.")
        val trig = full.optJSONArray("triggers")?.objects() ?: emptyList()
        for ((i, t) in trig.withIndex()) row(R.drawable.ic_chat, "\"${t.optString("word")}\"", t.optString("reply")) { editTrigger(trig, i) }
        if (trig.size < 25) row(R.drawable.ic_add, "add a keyword reply", null) { editTrigger(trig, -1) }

        section("welcome message")
        val w = full.optJSONObject("welcome")
        val wr = row(R.drawable.ic_celebration, "say hi when someone joins", w?.optString("text")?.takeIf { w.optBoolean("on") } ?: "off", f = null)
        wr.addView(Switch(this).apply { isChecked = w?.optBoolean("on") == true; setOnCheckedChangeListener { _, on ->
            if (on) prompt("welcome message", "welcome, {mention}!", w?.optString("text") ?: "welcome to {server}, {mention}!") { t -> save("welcome" to JSONObject().put("on", true).put("text", t.trim())) }
            else save("welcome" to JSONObject().put("on", false).put("text", w?.optString("text") ?: ""))
        } }, lp(WRAP, WRAP))

        section("manual")
        note("everyone who authorizes or adds your bot gets this manual as a PDF, along with your commands. write what it does and how to set it up.")
        val man = full.optJSONObject("manual") ?: JSONObject()
        row(R.drawable.ic_menu_book, "introduction", man.optString("intro").ifBlank { "a few lines about your bot" }) {
            prompt("introduction", "what is this bot?", man.optString("intro")) { t -> save("manual" to JSONObject(man.toString()).put("intro", t.trim())) }
        }
        val secs = man.optJSONArray("sections")?.objects() ?: emptyList()
        for ((i, s) in secs.withIndex()) row(R.drawable.ic_description, s.optString("title"), s.optString("text")) { editSection(man, i) }
        if (secs.size < 20) row(R.drawable.ic_add, "add a section", null) { editSection(man, -1) }
        row(R.drawable.ic_picture_as_pdf, "see the PDF", null) { ManualActivity.open(this, u) }

        section("discover")
        val problems = full.optJSONArray("problems")?.strings() ?: emptyList()
        val lr = row(R.drawable.ic_explore, "show on discover", if (b.listed) "anyone can find and add it" else if (problems.isEmpty()) "ready" else "your bot " + problems.joinToString(", "), f = null)
        lr.addView(Switch(this).apply { isChecked = full.optBoolean("listedWanted"); setOnCheckedChangeListener { _, on -> save("listed" to on) } }, lp(WRAP, WRAP))
        note("bots that aren't on discover can still be added to your own servers.")

        section("try it")
        row(R.drawable.ic_chat, "message your bot", "test your commands in a DM") { startActivity(ChatActivity.dmIntent(this, b.u)) }
        row(R.drawable.ic_person_add, "add it to a server", null) { Bots.sheet(this, b.u) }

        section("danger zone")
        row(R.drawable.ic_delete, "delete this bot", "removes it from every server and DM. this can't be undone.", danger = true) {
            prompt("delete ${b.name}?", b.u, message = "type its username to confirm.", mono = true, ok = "delete") { t ->
                if (t.trim().lowercase() != b.u) { toast("that didn't match", Popup.Kind.WARN); return@prompt }
                Net.call("bot_delete", "u" to b.u) { _, e -> if (e != null) toast(e) else { State.fire("bots"); finish() } }
            }
        }
        Motion.stagger(body, 12)
    }

    /** A small form with labelled fields; ok gets the values in order. */
    private fun form(title: String, fields: List<Triple<String, String, Boolean>>, toggle: Pair<String, Boolean>? = null, delete: (() -> Unit)? = null, ok: (List<String>, Boolean) -> Unit) {
        val box = vertical().apply { setPadding(dp(18), dp(6), dp(18), dp(18)) }
        lateinit var dlg: Dialog
        box.addView(label(title, 18f, Fonts.bold(this)), lp().margins(b = dp(8)))
        val inputs = fields.map { (hint, value, multi) ->
            box.addView(label(hint, 12f, Fonts.bold(this), Palette.TEXT_MUTED), lp().margins(t = dp(8), b = dp(4)))
            field(hint, mono = !multi, multiline = multi).also { it.setText(value); box.addView(it, lp()) }
        }
        var on = toggle?.second ?: false
        toggle?.let { (t, v) ->
            val r = horizontal().apply { gravity = Gravity.CENTER_VERTICAL }
            r.addView(label(t, 13.5f, Fonts.regular(this)), lp(0, WRAP, 1f))
            r.addView(Switch(this).apply { isChecked = v; setOnCheckedChangeListener { _, x -> on = x } }, lp(WRAP, WRAP))
            box.addView(r, lp().margins(t = dp(10)))
        }
        val go = primaryButton("save"); go.setOnClickListener { dlg.dismiss(); ok(inputs.map { it.text.toString().trim() }, on) }
        box.addView(go, lp().margins(t = dp(14)))
        delete?.let { d -> box.addView(linkText("remove").apply { gravity = Gravity.CENTER; setTextColor(Palette.RED); setOnClickListener { dlg.dismiss(); d() } }, lp().margins(t = dp(10))) }
        dlg = Sheets.sheet(this, box)
    }

    private fun editCommand(list: List<JSONObject>, i: Int) {
        val c = list.getOrNull(i)
        fun send(l: List<JSONObject>) = save("commands" to JSONArray(l))
        form(if (c == null) "new command" else "/" + c.optString("name"),
            listOf(Triple("name (without the /)", c?.optString("name") ?: "", false), Triple("what it does (shown in the / list)", c?.optString("desc") ?: "", true), Triple("reply", c?.optString("reply") ?: "", true)),
            "only the person who used it sees the reply" to (c?.optBoolean("eph") ?: false),
            if (c == null) null else ({ send(list.filterIndexed { k, _ -> k != i }) })) { v, eph ->
            val n = JSONObject().put("name", v[0].removePrefix("/").lowercase()).put("desc", v[1]).put("reply", v[2]).put("eph", eph)
            send(if (c == null) list + n else list.mapIndexed { k, x -> if (k == i) n else x })
        }
    }

    private fun editTrigger(list: List<JSONObject>, i: Int) {
        val t = list.getOrNull(i)
        fun send(l: List<JSONObject>) = save("triggers" to JSONArray(l))
        form(if (t == null) "new keyword reply" else "\"${t.optString("word")}\"",
            listOf(Triple("word or phrase", t?.optString("word") ?: "", false), Triple("reply", t?.optString("reply") ?: "", true)), null,
            if (t == null) null else ({ send(list.filterIndexed { k, _ -> k != i }) })) { v, _ ->
            val n = JSONObject().put("word", v[0]).put("reply", v[1])
            send(if (t == null) list + n else list.mapIndexed { k, x -> if (k == i) n else x })
        }
    }

    private fun editSection(man: JSONObject, i: Int) {
        val secs = man.optJSONArray("sections")?.objects() ?: emptyList()
        val s = secs.getOrNull(i)
        fun send(l: List<JSONObject>) = save("manual" to JSONObject(man.toString()).put("sections", JSONArray(l)))
        form(if (s == null) "new manual section" else s.optString("title"),
            listOf(Triple("title", s?.optString("title") ?: "", false), Triple("text", s?.optString("text") ?: "", true)), null,
            if (s == null) null else ({ send(secs.filterIndexed { k, _ -> k != i }) })) { v, _ ->
            val n = JSONObject().put("title", v[0]).put("text", v[1])
            send(if (s == null) secs + n else secs.mapIndexed { k, x -> if (k == i) n else x })
        }
    }

    private fun pickPicture() {
        try { startActivityForResult(Intent.createChooser(Intent(Intent.ACTION_GET_CONTENT).setType("image/*").addCategory(Intent.CATEGORY_OPENABLE), "bot picture"), 51) }
        catch (e: Exception) { toast("no app found to pick a picture", Popup.Kind.WARN) }
    }

    @Deprecated("framework callback")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data ?: return
        if (resultCode != RESULT_OK) return
        if (requestCode == 51 && PhotoEditorActivity.maybeEdit(this, requestCode, uri, "square")) return
        if (requestCode % 1000 == 51) Images.encode(this, uri, 320, 110_000)?.let { save("avatar" to it) } ?: toast("couldn't use that picture", Popup.Kind.ERROR)
    }
}

/** A card in chat that carries a bot's manual, with a button to open it as a PDF. */
fun BaseActivity.manualCard(bot: String): View {
    val u = State.user(bot)
    val card = horizontal().apply {
        gravity = Gravity.CENTER_VERTICAL; setPadding(dp(10), dp(8), dp(10), dp(8)); isClickable = true
        background = pressable(rounded(Palette.PANEL, dp(12).toFloat(), Palette.CARD_BORDER, dp(1)))
        setOnClickListener { ManualActivity.open(this@manualCard, bot) }
    }
    card.addView(FrameLayout(this).apply { background = rounded(0xFFE5484D.toInt(), dp(8).toFloat()); addView(icon(R.drawable.ic_picture_as_pdf, Palette.WHITE, 22, 38), flp(MATCH, MATCH)) }, lp(dp(38), dp(38)))
    val col = vertical()
    col.addView(label("${u.name} manual.pdf", 14f, Fonts.bold(this)).apply { setSingleLine(); ellipsize = TextUtils.TruncateAt.END }, lp())
    col.addView(label("how to use ${u.name} · tap to open or save", 11.5f, Fonts.regular(this), Palette.TEXT_MUTED), lp())
    card.addView(col, lp(dp(190), WRAP).margins(l = dp(10)))
    card.addIcon(icon(R.drawable.ic_download, Palette.TEXT_DIM, 20, 28), 28)
    return card
}

