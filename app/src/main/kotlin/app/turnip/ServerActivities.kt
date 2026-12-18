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
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

val SWATCHES = listOf("#F2C400", "#F59E0B", "#EF4444", "#EC4899", "#A080C2", "#8B5CF6", "#3B82F6", "#14B8A6", "#8BB678", "#22C55E", "#9CA3AF", "#5C5C5C", "#FFFFFF")
/** Darker colours for the second half of a theme. */
val DARK_SWATCHES = listOf("#2B2B2B", "#1A1A1A", "#000000", "#1B1426", "#101A0C", "#1F0A0A", "#0B1530", "#06201D", "#250A18", "#24170A", "#F2C400", "#9D74E0", "#FFFFFF")

/** A row of colour dots to pick from. */
fun BaseActivity.swatches(current: String, colors: List<String> = SWATCHES, onPick: (String) -> Unit): LinearLayout {
    val row = horizontal().apply { setPadding(0, dp(6), 0, dp(6)) }
    val scroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(row) }
    fun draw(sel: String) {
        row.removeAllViews()
        for (c in colors) {
            val on = c.equals(sel, true)
            row.addView(View(this).apply {
                background = oval(parseColor(c), if (on) Palette.WHITE else Palette.DIVIDER, dp(if (on) 3 else 1))
                isClickable = true; contentDescription = c
                setOnClickListener { onPick(c); draw(c) }
            }, lp(dp(34), dp(34)).margins(r = dp(10)))
        }
    }
    draw(current)
    return LinearLayout(this).apply { addView(scroll) }
}

/** Small round chips that pick one of a few words. */
fun BaseActivity.choiceChips(options: List<Pair<String, String>>, current: String, onPick: (String) -> Unit): View {
    val row = horizontal().apply { setPadding(0, dp(4), 0, dp(4)) }
    fun draw(sel: String) {
        row.removeAllViews()
        for ((k, name) in options) {
            val on = k == sel
            row.addView(label(name, 13f, Fonts.bold(this), if (on) Palette.ON_ACCENT else Palette.WHITE).apply {
                setPadding(dp(12), dp(7), dp(12), dp(7))
                background = pressable(rounded(if (on) Palette.ACCENT else Palette.CHIP, dp(16).toFloat()))
                isClickable = true; setOnClickListener { onPick(k); draw(k) }
            }, lp(WRAP, WRAP).margins(r = dp(6)))
        }
    }
    draw(current)
    return HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(row) }
}

/**
 * The customization picker shared by profiles and servers: ready-made colour pairs, both colours by hand,
 * and the banner pattern. A null theme means turnip grey.
 */
fun BaseActivity.lookPicker(theme: List<String>?, pattern: String, onChange: (List<String>?, String) -> Unit): LinearLayout {
    var t = theme; var pat = pattern
    val box = vertical()
    fun draw() {
        box.removeAllViews()
        box.addView(label("colour presets", 13f, Fonts.bold(this)), lp().margins(t = dp(4)))
        val row = horizontal().apply { setPadding(0, dp(6), 0, dp(6)) }
        for (p in Looks.PRESETS) {
            val cur = (t ?: Looks.GREY).map { it.uppercase() } == p.map { it.uppercase() }
            row.addView(View(this).apply {
                background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(parseColor(p[0]), parseColor(p[1]))).apply {
                    shape = GradientDrawable.OVAL; setStroke(dp(if (cur) 3 else 1), if (cur) Palette.WHITE else Palette.DIVIDER)
                }
                isClickable = true; contentDescription = if (p == Looks.GREY) "turnip grey" else p.joinToString(" and ")
                setOnClickListener { t = if (p == Looks.GREY) null else p; onChange(t, pat); draw() }
            }, lp(dp(40), dp(40)).margins(r = dp(10)))
        }
        box.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(row) }, lp())
        val c = t ?: Looks.GREY
        box.addView(label("first colour", 13f, Fonts.bold(this)), lp().margins(t = dp(10)))
        box.addView(swatches(c[0]) { col -> t = listOf(col, c[1]); onChange(t, pat); draw() }, lp())
        box.addView(label("second colour", 13f, Fonts.bold(this)), lp().margins(t = dp(6)))
        box.addView(swatches(c[1], DARK_SWATCHES) { col -> t = listOf(c[0], col); onChange(t, pat); draw() }, lp())
        box.addView(label("banner pattern", 13f, Fonts.bold(this)), lp().margins(t = dp(6)))
        box.addView(choiceChips(Looks.PATTERNS, pat) { pat = it; onChange(t, pat) }, lp())
    }
    draw()
    return box
}

/** Joining a server from anywhere: the plus button, explore, or an invite link in chat. */
object Joins {
    private val LINK = Regex("^(?:turnip://invite/)?([A-Za-z0-9-]{3,40})/?$")

    /** The invite code inside "turnip://invite/abc" or a bare code. */
    fun codeFrom(text: String): String? = LINK.find(text.trim())?.groupValues?.get(1)

    fun join(a: BaseActivity, code: String? = null, id: String? = null, done: (Server?) -> Unit = {}) {
        val arg: Pair<String, Any?> = if (code != null) "code" to code else "id" to id
        Net.call("server_join", arg) { d, err ->
            if (d == null) { a.toast(err ?: "that invite doesn't work", Popup.Kind.ERROR); done(null); return@call }
            val sv = Server.from(d.getJSONObject("server")); State.servers[sv.id] = sv; State.fire("servers")
            val w = d.optJSONObject("welcome")
            if (w != null || sv.rules.isNotBlank()) {
                val text = listOfNotNull(w?.optString("text")?.takeIf { it.isNotBlank() }, sv.rules.takeIf { it.isNotBlank() }?.let { "server rules\n$it" }).joinToString("\n\n")
                Popup.card(a, w?.optString("title")?.takeIf { it.isNotBlank() } ?: "welcome to ${sv.name}", text.ifBlank { "say hi!" }, sv, R.drawable.ic_celebration, "let's go")
            } else a.toast("joined ${sv.name}", Popup.Kind.OK)
            done(sv)
        }
    }
}

/** Public servers anyone can join. */
class ExploreActivity : BaseActivity() {
    private lateinit var list: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (prefs.token == null) return
        val root = vertical().apply { setBackgroundColor(Palette.BLACK) }
        root.addView(topBar("explore servers", iconButton(R.drawable.ic_smart_toy, "discover bots") { BotsActivity.open(this) }, iconButton(R.drawable.ic_refresh, "refresh") { load() }), lp())
        list = vertical().apply { setPadding(dp(12), dp(4), dp(12), dp(20)) }
        root.addView(ScrollView(this).apply { addView(list) }, lp(MATCH, 0, 1f))
        setContentView(root)
        load()
    }

    private fun load() {
        list.removeAllViews()
        list.addView(label("loading...", 13f, Fonts.regular(this), Palette.TEXT_MUTED), lp().margins(t = dp(12)))
        Net.call("explore") { d, err ->
            list.removeAllViews()
            if (d == null) { list.addView(label(err ?: "couldn't load servers", 13f, Fonts.regular(this), Palette.RED), lp().margins(t = dp(12))); return@call }
            val members = d.optJSONObject("rules")?.optInt("members", 5) ?: 5
            val arr = d.getJSONArray("servers").objects()
            if (arr.isEmpty()) {
                list.addView(label("no public servers yet", 16f, Fonts.bold(this)), lp().margins(t = dp(20)))
                list.addView(label("a server can be listed here once it has $members or more members, is a week old, isn't NSFW, and has an icon, a description, rules and a verification level. owners turn it on in server settings.", 13f, Fonts.regular(this), Palette.TEXT_MUTED), lp().margins(t = dp(4)))
            }
            for (o in arr) {
                val s = Server(o.getString("id"), o.getString("name"), o.optString("desc"), o.optString("color", "#F2C400"), o.str("icon"), "", true, null, emptyList(), emptyList(), emptyMap(),
                    banner = o.str("banner"), theme = o.theme(), pattern = o.optString("pattern", "stripes"))
                val card = vertical().apply { background = rounded(Palette.PANEL, dp(16).toFloat()) }
                val top = FrameLayout(this)
                top.addView(BannerView(this).apply { set(s.theme, s.pattern, s.banner, s.id, s.anim); radiusTop = dp(16).toFloat() }, flp(MATCH, dp(84)))
                val ring = FrameLayout(this).apply { background = rounded(Palette.PANEL, dp(18).toFloat()); setPadding(dp(4), dp(4), dp(4), dp(4)) }
                ring.addView(ServerIconView(this).apply { server = s }, flp(MATCH, MATCH))
                top.addView(ring, flp(dp(60), dp(60), Gravity.TOP or Gravity.START).apply { topMargin = dp(52); leftMargin = dp(12) })
                card.addView(top, lp(MATCH, dp(116)))
                val row = horizontal().apply { setPadding(dp(14), dp(4), dp(12), dp(14)) }
                val t = vertical()
                t.addView(label(s.name, 16f, Fonts.bold(this)), lp())
                if (s.desc.isNotBlank()) t.addView(label(s.desc, 13f, Fonts.regular(this), Palette.TEXT_DIM).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END }, lp().margins(t = dp(2)))
                t.addView(label("${o.optInt("count")} members", 12f, Fonts.regular(this), Palette.TEXT_MUTED), lp().margins(t = dp(4)))
                row.addView(t, lp(0, WRAP, 1f))
                val joined = o.optBoolean("joined")
                val b = (if (joined) secondaryButton("joined") else primaryButton("join")).apply { setPadding(dp(16), dp(8), dp(16), dp(8)) }
                if (!joined) b.setOnClickListener {
                    b.busy(true, "join")
                    Joins.join(this, id = s.id) { sv -> b.busy(false, "join"); if (sv != null) load() }
                }
                row.addView(b, lp(WRAP, WRAP).margins(l = dp(8)))
                card.addView(row, lp())
                list.addView(card, lp().margins(t = dp(12)))
            }
            Motion.stagger(list, 40)
        }
    }
}

/**
 * Server settings, Discord-sized: overview, looks, invites, roles, members, emojis, stickers, channels,
 * moderation, welcome and rules, going public, the audit log and the danger zone. Each part shows only
 * when you have the permission for it, and the server checks every change again.
 */
class ServerSettingsActivity : BaseActivity() {
    private lateinit var id: String
    private lateinit var body: LinearLayout
    private lateinit var title: TextView
    private lateinit var scroll: ScrollView
    private var page = "menu"
    private var roleDraft: Role? = null
    private val onState: (String) -> Unit = { if (it == "servers" && page != "role" && page != "welcome" && page != "turns" && page != "sprout") render() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (prefs.token == null) return
        id = intent.getStringExtra("id") ?: run { finish(); return }
        page = intent.getStringExtra("page") ?: "menu"
        val root = vertical().apply { setBackgroundColor(Palette.BLACK) }
        val bar = topBar("server settings")
        title = bar.getChildAt(1) as TextView
        bar.getChildAt(0).setOnClickListener { back() }
        root.addView(bar, lp())
        body = vertical().apply { setPadding(dp(16), dp(4), dp(16), dp(30)) }
        scroll = ScrollView(this).apply { addView(body) }
        root.addView(scroll, lp(MATCH, 0, 1f))
        setContentView(root)
    }

    override fun onStart() { super.onStart(); State.listen(onState); render() }
    override fun onStop() { super.onStop(); State.unlisten(onState) }

    @Deprecated("framework callback")
    override fun onBackPressed() { back() }

    private fun back() { if (page == "menu" || intent.getStringExtra("page") == page) finish() else go(when (page) { "role" -> "roles"; "turns", "sprout" -> "bots"; else -> "menu" }) }
    private fun go(p: String) { page = p; render(); scroll.scrollTo(0, 0) }

    private val srv get() = State.servers[id]
    private val owner get() = srv?.owner == State.myName

    private fun section(t: String) = body.addView(label(t, 12f, Fonts.bold(this), Palette.TEXT_MUTED), lp().margins(t = dp(20), b = dp(6)))
    private fun note(t: String, color: Int = Palette.TEXT_MUTED) = body.addView(label(t, 12.5f, Fonts.regular(this), color).apply { setLineSpacing(0f, 1.2f) }, lp().margins(t = dp(6), b = dp(8)))

    private fun row(res: Int, title: String, sub: String? = null, danger: Boolean = false, tint: Int? = null, f: (() -> Unit)?): LinearLayout {
        val r = horizontal().apply { setPadding(dp(12), dp(12), dp(10), dp(12)); background = pressable(rounded(Palette.PANEL, dp(12).toFloat())); isClickable = f != null; f?.let { g -> setOnClickListener { g() } } }
        r.addIcon(icon(res, tint ?: if (danger) Palette.RED else Palette.WHITE, 20, 26), 26)
        val t = vertical()
        t.addView(label(title, 15f, Fonts.bold(this), if (danger) Palette.RED else Palette.WHITE).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END }, lp())
        if (sub != null) t.addView(label(sub, 12.5f, Fonts.regular(this), Palette.TEXT_MUTED).apply { maxLines = 3; ellipsize = TextUtils.TruncateAt.END }, lp().margins(t = dp(2)))
        r.addView(t, lp(0, WRAP, 1f).margins(l = dp(10)))
        body.addView(r, lp().margins(b = dp(6)))
        return r
    }

    private fun toggle(res: Int, title: String, sub: String?, on: Boolean, enabled: Boolean = true, f: (Boolean) -> Unit) {
        val r = row(res, title, sub, f = null)
        r.addView(Switch(this).apply { isChecked = on; isEnabled = enabled; setOnCheckedChangeListener { _, v -> f(v) } }, lp(WRAP, WRAP))
    }

    private fun update(vararg kv: Pair<String, Any?>, ok: () -> Unit = {}) = Net.call("server_update", "id" to id, *kv) { _, err -> if (err != null) toast(err, Popup.Kind.ERROR) else ok() }
    private fun call(t: String, vararg kv: Pair<String, Any?>, ok: (JSONObject) -> Unit = {}) = Net.call(t, "id" to id, *kv) { d, err -> if (d == null) toast(err ?: "that didn't work", Popup.Kind.ERROR) else ok(d) }

    private fun render() {
        val s = srv ?: run { finish(); return }
        body.removeAllViews()
        when (page) {
            "overview" -> overview(s)
            "looks" -> looks(s)
            "invites" -> invites(s)
            "roles" -> roles(s)
            "role" -> roleEditor(s)
            "everyone" -> everyone(s)
            "members" -> members(s)
            "emojis" -> emojis(s, false)
            "stickers" -> emojis(s, true)
            "channels" -> channels(s)
            "moderation" -> moderation(s)
            "welcome" -> welcome(s)
            "public" -> public(s)
            "audit" -> audit(s)
            "bots" -> botsPage(s)
            "turns" -> turnsPage(s)
            "sprout" -> sproutPage(s)
            else -> menu(s)
        }
        title.text = when (page) {
            "menu" -> "server settings"; "role" -> roleDraft?.name ?: "role"; "everyone" -> "@everyone"; "public" -> "public server"
            "audit" -> "audit log"; "welcome" -> "welcome and rules"; "turns" -> "turns settings"; "sprout" -> "sprout settings"; else -> page
        }
        Motion.stagger(body, 16)
    }

    // ---- menu ----
    private fun menu(s: Server) {
        val head = FrameLayout(this)
        head.addView(BannerView(this).apply { set(s.theme, s.pattern, s.banner, s.id, s.anim); radiusTop = dp(16).toFloat(); radiusBottom = dp(16).toFloat() }, flp(MATCH, dp(110)))
        val hr = horizontal().apply { setPadding(dp(12), 0, dp(12), dp(12)); gravity = Gravity.BOTTOM }
        hr.addView(ServerIconView(this).apply { server = s }, lp(dp(56), dp(56)))
        val ht = vertical()
        ht.addView(label(s.name, 19f, Fonts.bold(this), Palette.WHITE).apply { setShadowLayer(8f, 0f, 1f, Palette.BLACK) }, lp())
        ht.addView(label("${s.people.size} members · owned by @${s.owner}", 12.5f, Fonts.regular(this), Palette.WHITE).apply { setShadowLayer(8f, 0f, 1f, Palette.BLACK) }, lp().margins(t = dp(2)))
        hr.addView(ht, lp(0, WRAP, 1f).margins(l = dp(10)))
        head.addView(hr, flp(MATCH, MATCH))
        body.addView(head, lp(MATCH, dp(110)).margins(t = dp(10)))

        section("server")
        if (s.can("manage_server")) {
            row(R.drawable.ic_edit, "overview", "name, description and icon") { go("overview") }
            row(R.drawable.ic_brush, "looks", "banner, colours and pattern") { go("looks") }
        }
        if (s.can("create_invite")) row(R.drawable.ic_link, "invites", "your invite code and custom invite links") { go("invites") }
        if (s.can("manage_channels")) row(R.drawable.ic_tag, "channels", "${s.channels.size} channels · order, topics, slow mode") { go("channels") }
        if (s.can("manage_emojis")) {
            row(R.drawable.ic_mood, "emojis", "${s.emojis.size} of 50 custom emojis") { go("emojis") }
            row(R.drawable.ic_sticker, "stickers", "${s.stickers.size} of 20 stickers") { go("stickers") }
        }
        if (s.can("manage_server")) row(R.drawable.ic_smart_toy, "bots", if (s.bots.isEmpty()) "add turns, sprout and more" else "${s.bots.size} bot" + (if (s.bots.size == 1) "" else "s") + " · settings and what they can do") { go("bots") }
        if (s.can("manage_server")) row(R.drawable.ic_celebration, "welcome and rules", if (s.welcome?.on == true) "welcome card is on" else "greet new members and set rules") { go("welcome") }

        section("people")
        if (s.can("manage_roles")) {
            row(R.drawable.ic_label, "roles", "${s.roles.size} roles") { go("roles") }
            row(R.drawable.ic_group, "@everyone", "what every member can do") { go("everyone") }
        }
        row(R.drawable.ic_manage_accounts, "members", "${s.people.size} members" + if (s.can("kick") || s.can("ban") || s.can("timeout") || s.can("manage_roles")) " · roles, timeouts, kicks and bans" else "") { go("members") }

        if (s.can("manage_server") || s.can("view_audit")) section("safety")
        if (s.can("manage_server")) row(R.drawable.ic_shield, "moderation", "verification ${s.verification} · ${s.filter.size} blocked words" + if (s.nsfw) " · NSFW" else "") { go("moderation") }
        if (s.can("manage_server")) row(R.drawable.ic_public, "public server", if (s.isPublic) "listed in explore" else if (s.publicProblems.isEmpty()) "ready to go public" else "${s.publicProblems.size} things left before it can go public") { go("public") }
        if (s.can("view_audit")) row(R.drawable.ic_history, "audit log", "who changed what") { go("audit") }

        section("you")
        toggle(R.drawable.ic_notifications_off, "mute this server", "no notifications unless someone mentions you", prefs.serverMuted(s.id)) { prefs.set("mute_${s.id}", it) }
        if (prefs.devMode) row(R.drawable.ic_code, "copy server id", s.id) { copy("server id", s.id) }
        if (owner) {
            row(R.drawable.ic_crown, "transfer ownership", "give this server to someone else in it") { transfer(s) }
            row(R.drawable.ic_delete, "delete server", "removes every channel and message for everyone. this can't be undone.", danger = true) {
                prompt("delete ${s.name}?", s.name, message = "type the server's name to confirm.", ok = "delete") { t ->
                    if (t.trim() != s.name) { toast("the name didn't match", Popup.Kind.WARN); return@prompt }
                    Net.call("server_delete", "id" to id) { _, e -> if (e != null) toast(e) else finish() }
                }
            }
        } else row(R.drawable.ic_logout, "leave server", "you can join again with an invite.", danger = true) {
            confirm("leave ${s.name}?", "you can join again with an invite.", "leave", true) { Net.call("server_leave", "id" to id) { _, e -> if (e != null) toast(e) else finish() } }
        }
    }

    private fun copy(what: String, text: String) {
        (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText(what, text)); toast("$what copied", Popup.Kind.OK)
    }

    private fun transfer(s: Server) {
        val others = s.members.filter { it.u != s.owner }.map { it.u }
        if (others.isEmpty()) { toast("nobody else is in this server yet"); return }
        dialog().setTitle("give the server to...").setItems(others.map { "${State.user(it).name} (@$it)" }.toTypedArray()) { _, i ->
            val to = others[i]
            prompt("give ${s.name} to @$to?", "your key", message = "you won't be the owner anymore. type your key to confirm.", mono = true, ok = "give it") { key ->
                call("server_transfer", "u" to to, "key" to key.trim()) { toast("@$to owns ${s.name} now", Popup.Kind.OK) }
            }
        }.show()
    }

    // ---- overview ----
    private fun overview(s: Server) {
        val head = horizontal().apply { setPadding(0, dp(12), 0, 0) }
        head.addView(ServerIconView(this).apply { server = s; isClickable = true; setOnClickListener { pick(31, "server icon") } }, lp(dp(72), dp(72)))
        val hb = vertical()
        hb.addView(secondaryButton(if (s.icon != null) "change icon" else "add an icon").apply { setPadding(dp(14), dp(9), dp(14), dp(9)); setOnClickListener { pick(31, "server icon") } }, lp(WRAP, WRAP))
        if (s.icon != null) hb.addView(linkText("remove icon").apply { gravity = Gravity.START; setPadding(dp(2), dp(10), dp(2), 0); setOnClickListener { update("icon" to null) } }, lp(WRAP, WRAP))
        head.addView(hb, lp(0, WRAP, 1f).margins(l = dp(16)))
        body.addView(head, lp())
        section("about")
        row(R.drawable.ic_edit, "name", s.name) { prompt("server name", "name", s.name) { if (it.isNotBlank()) update("name" to it.trim()) } }
        row(R.drawable.ic_text_fields, "description", s.desc.ifBlank { "add a short description" }) { prompt("description", "what's this server about?", s.desc) { update("desc" to it) } }
        if (s.created > 0) note("made on " + SimpleDateFormat("MMMM d, yyyy", Locale.getDefault()).format(Date(s.created)))
    }

    // ---- looks ----
    private fun looks(s: Server) {
        val preview = BannerView(this).apply { set(s.theme, s.pattern, s.banner, s.id, s.anim); radiusTop = dp(16).toFloat(); radiusBottom = dp(16).toFloat() }
        body.addView(preview, lp(MATCH, dp(120)).margins(t = dp(10)))
        note("every new server starts with a random look. change it here, or roll a new random one.")
        val btns = horizontal()
        btns.addView(secondaryButton(if (s.banner != null) "change banner" else "add a banner").apply { setOnClickListener { pick(32, "server banner") } }, lp(0, WRAP, 1f).margins(r = dp(4)))
        btns.addView(secondaryButton("random look").apply { setOnClickListener { update("randomLook" to true) { toast("new look", Popup.Kind.OK) } } }, lp(0, WRAP, 1f).margins(l = dp(4)))
        body.addView(btns, lp().margins(b = dp(6)))
        if (s.banner != null) body.addView(linkText("remove banner picture").apply { setOnClickListener { update("banner" to null) } }, lp())
        var theme: List<String> = s.theme ?: listOf(s.color, "#1A1A1A"); var pat = s.pattern
        body.addView(lookPicker(s.theme, s.pattern) { t, p -> theme = t ?: Looks.GREY; pat = p; preview.theme = theme; preview.pattern = p }, lp().margins(t = dp(10)))
        var anim = s.anim
        toggle(R.drawable.ic_motion_photos_on, "animated background", "the banner's colours and pattern move slowly.", anim) { anim = it; preview.anim = it }
        body.addView(primaryButton("save looks").apply { setOnClickListener { update("theme" to JSONArray(theme), "pattern" to pat, "anim" to anim) { toast("looks saved", Popup.Kind.OK) } } }, lp().margins(t = dp(16)))
    }

    // ---- invites ----
    private fun invites(s: Server) {
        section("main invite")
        val code = s.invite
        if (code != null) {
            row(R.drawable.ic_link, code, "tap to copy the link. anyone with it can join.") { copy("invite link", "turnip://invite/$code") }
            row(R.drawable.ic_send, "share invite", null) { share(s, code) }
            if (s.can("manage_server")) row(R.drawable.ic_refresh, "make a new code", "the old code stops working.") { confirm("new invite code?", "the old code stops working.", "make new") { update("newInvite" to true) } }
        }
        section("custom invites · ${s.invites.size}")
        note("give an invite its own name (needs manage server), make it run out, or cap how many people can use it.")
        for (inv in s.invites) {
            val left = when {
                inv.expires == 0L -> "never ends"
                inv.expires < System.currentTimeMillis() -> "ended"
                else -> "ends " + Time.clock(inv.expires, prefs.time24)
            }
            val uses = if (inv.max > 0) "${inv.uses} of ${inv.max} uses" else "${inv.uses} uses"
            row(R.drawable.ic_link, inv.code, "$uses · $left · by @${inv.by}") {
                dialog().setTitle(inv.link).setItems(arrayOf("copy link", "share", "remove")) { _, i ->
                    when (i) {
                        0 -> copy("invite link", inv.link)
                        1 -> share(s, inv.code)
                        2 -> call("invite_delete", "code" to inv.code) { toast("invite removed") }
                    }
                }.show()
            }
        }
        row(R.drawable.ic_add, "make an invite", null) { newInvite(s) }
    }

    private fun share(s: Server, code: String) {
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_TEXT, "join ${s.name} on turnip: turnip://invite/$code (or type the code $code in turnip)"), "share invite"))
    }

    private fun newInvite(s: Server) {
        val hours = listOf(0 to "never", 1 to "1 hour", 6 to "6 hours", 24 to "1 day", 168 to "7 days", 720 to "30 days")
        val maxes = listOf(0 to "no limit", 1 to "1 use", 5 to "5 uses", 10 to "10 uses", 25 to "25 uses", 100 to "100 uses")
        var h = 168; var m = 0
        val box = vertical().apply { setPadding(dp(20), dp(8), dp(20), 0) }
        val name = field("custom name (optional)", mono = true)
        if (s.can("manage_server")) {
            box.addView(name, lp())
            box.addView(label("3 to 24 letters, numbers or dashes. leave it empty for a random one.", 12f, Fonts.regular(this), Palette.TEXT_MUTED), lp().margins(t = dp(4)))
        }
        box.addView(label("ends after", 13f, Fonts.bold(this)), lp().margins(t = dp(12)))
        box.addView(choiceChips(hours.map { "${it.first}" to it.second }, "$h") { h = it.toInt() }, lp())
        box.addView(label("how many people can use it", 13f, Fonts.bold(this)), lp().margins(t = dp(10)))
        box.addView(choiceChips(maxes.map { "${it.first}" to it.second }, "$m") { m = it.toInt() }, lp())
        dialog().setTitle("new invite").setView(box).setPositiveButton("make it") { _, _ ->
            val custom = name.text.toString().trim().lowercase()
            val args = mutableListOf<Pair<String, Any?>>("hours" to h, "max" to m)
            if (custom.isNotEmpty()) args.add("code" to custom)
            call("invite_create", *args.toTypedArray()) { d ->
                val c = d.optJSONObject("invite")?.optString("code") ?: return@call
                copy("invite link", "turnip://invite/$c")
            }
        }.setNegativeButton("cancel", null).show()
    }

    // ---- roles ----
    private fun roles(s: Server) {
        note("roles higher in the list outrank lower ones. people can only change roles and members below their own highest role.")
        s.roles.forEachIndexed { i, r ->
            val row = row(R.drawable.ic_label, r.name, "${s.members.count { r.id in it.roles }} members · ${r.perms.size} permissions" + if (r.hoist) " · shown apart" else "", tint = parseColor(r.color, Palette.WHITE)) { roleDraft = r; go("role") }
            if (i > 0) row.addIcon(iconButton(R.drawable.ic_arrow_up, "move ${r.name} up", Palette.TEXT_DIM, 18, 34) { call("role_move", "rid" to r.id, "dir" to "up") }, 34)
            if (i < s.roles.size - 1) row.addIcon(iconButton(R.drawable.ic_arrow_down, "move ${r.name} down", Palette.TEXT_DIM, 18, 34) { call("role_move", "rid" to r.id, "dir" to "down") }, 34)
        }
        row(R.drawable.ic_add, "make a role", null) { roleDraft = Role("", "new role", "#9CA3AF", emptyList(), false); go("role") }
    }

    private fun roleEditor(s: Server) {
        val r0 = roleDraft ?: run { page = "roles"; roles(s); return }
        var color = r0.color; var hoist = r0.hoist; val perms = r0.perms.toMutableSet()
        body.addView(label("role name", 13f, Fonts.bold(this)), lp().margins(t = dp(14), b = dp(6)))
        val name = field("role name").apply { setText(r0.name) }
        body.addView(name, lp())
        body.addView(label("role colour", 13f, Fonts.bold(this)), lp().margins(t = dp(14)))
        body.addView(swatches(color) { color = it }, lp())
        toggle(R.drawable.ic_group, "show apart in the member list", null, hoist) { hoist = it }
        section("permissions")
        for ((k, words) in Perms.ALL) {
            toggle(R.drawable.ic_key, words, null, k in perms, enabled = owner || s.can(k)) { v -> if (v) perms.add(k) else perms.remove(k) }
        }
        body.addView(primaryButton("save role").apply {
            setOnClickListener {
                val args = mutableListOf<Pair<String, Any?>>("name" to name.text.toString(), "color" to color, "hoist" to hoist, "perms" to JSONArray(perms.toList()))
                if (r0.id.isNotEmpty()) args.add("rid" to r0.id)
                call("role_save", *args.toTypedArray()) { toast("role saved", Popup.Kind.OK); go("roles") }
            }
        }, lp().margins(t = dp(16)))
        if (r0.id.isNotEmpty()) body.addView(linkText("delete this role").apply {
            setTextColor(Palette.RED)
            setOnClickListener { confirm("delete ${r0.name}?", "everyone with it loses it.", "delete", true) { call("role_delete", "rid" to r0.id) { go("roles") } } }
        }, lp())
    }

    private fun everyone(s: Server) {
        note("what everyone in ${s.name} can do before any roles. administrator can only come from a role.")
        val perms = s.everyone.toMutableSet()
        for ((k, words) in Perms.ALL) {
            if (k == "administrator") continue
            toggle(R.drawable.ic_key, words, null, k in perms) { v -> if (v) perms.add(k) else perms.remove(k) }
        }
        body.addView(primaryButton("save").apply { setOnClickListener { update("everyone" to JSONArray(perms.toList())) { toast("saved", Popup.Kind.OK) } } }, lp().margins(t = dp(16)))
    }

    // ---- members ----
    private fun members(s: Server) {
        val search = field("search members")
        body.addView(search, lp().margins(t = dp(8), b = dp(6)))
        val list = vertical()
        body.addView(list, lp())
        fun fill(f: String) {
            list.removeAllViews()
            val q = f.trim().lowercase()
            for (m in s.members.sortedBy { State.user(it.u).name.lowercase() }) {
                val u = State.user(m.u)
                if (q.isNotEmpty() && !u.u.contains(q) && !u.name.lowercase().contains(q)) continue
                list.addView(Sheets.memberRow(this, s, m) { memberMenu(s, m) }, lp())
            }
        }
        search.onChange { fill(it) }
        fill("")
        if (s.can("ban")) {
            section("banned · ${s.bans.size}")
            if (s.bans.isEmpty()) note("nobody is banned.")
            for (b in s.bans) row(R.drawable.ic_block, State.user(b).name, "@$b · tap to unban") {
                confirm("unban @$b?", "they can join again with an invite.", "unban") { call("member_unban", "u" to b) { toast("unbanned") } }
            }
        }
    }

    private fun memberMenu(s: Server, m: Member) {
        val u = State.user(m.u)
        val items = mutableListOf("view profile")
        val other = m.u != State.myName && m.u != s.owner
        if (s.can("manage_roles") && s.roles.isNotEmpty()) items.add("roles")
        if (other && s.can("timeout")) items.add(if (m.timeout > System.currentTimeMillis()) "end timeout" else "time out")
        if (other && s.can("kick")) items.add("kick")
        if (other && s.can("ban")) items.add("ban")
        if (prefs.devMode) items.add("copy username")
        dialog().setTitle(u.name).setItems(items.toTypedArray()) { _, i ->
            when (items[i]) {
                "view profile" -> Sheets.profile(this, m.u, s)
                "roles" -> {
                    val names = s.roles.map { it.name }.toTypedArray()
                    val on = s.roles.map { it.id in m.roles }.toBooleanArray()
                    dialog().setTitle("roles for ${u.name}").setMultiChoiceItems(names, on) { _, j, v -> on[j] = v }
                        .setPositiveButton("save") { _, _ -> call("member_roles", "u" to m.u, "roles" to JSONArray(s.roles.filterIndexed { j, _ -> on[j] }.map { it.id })) { toast("roles saved", Popup.Kind.OK) } }
                        .setNegativeButton("cancel", null).show()
                }
                "end timeout" -> call("member_timeout", "u" to m.u, "minutes" to 0) { toast("timeout ended") }
                "time out" -> {
                    val opts = listOf(5 to "5 minutes", 60 to "1 hour", 1440 to "1 day", 10080 to "1 week")
                    dialog().setTitle("time out ${u.name}").setItems(opts.map { it.second }.toTypedArray()) { _, j ->
                        call("member_timeout", "u" to m.u, "minutes" to opts[j].first) { toast("${u.name} is timed out for ${opts[j].second}") }
                    }.show()
                }
                "kick", "ban" -> {
                    val ban = items[i] == "ban"
                    prompt("${items[i]} ${u.name}?", "reason (optional)", message = if (ban) "they can't come back until someone unbans them." else "they can come back with an invite.", ok = items[i]) { why ->
                        call("member_kick", "u" to m.u, "ban" to ban, "reason" to why) { toast(if (ban) "banned" else "kicked") }
                    }
                }
                "copy username" -> copy("username", m.u)
            }
        }.show()
    }

    // ---- emojis and stickers ----
    private fun emojis(s: Server, stickers: Boolean) {
        val list = if (stickers) s.stickers else s.emojis
        note(if (stickers) "stickers are bigger pictures people send on their own. up to 20." else "people type :name: to use an emoji. up to 50. square pictures with see-through backgrounds look best.")
        body.addView(primaryButton(if (stickers) "add a sticker" else "add an emoji").apply { setOnClickListener { pick(if (stickers) 42 else 41, "pick a picture") } }, lp().margins(b = dp(10)))
        for (e in list) {
            val r = horizontal().apply { setPadding(dp(10), dp(8), dp(10), dp(8)); background = pressable(rounded(Palette.PANEL, dp(12).toFloat())); isClickable = true }
            val img = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
            Assets.get(this, e.id) { b -> if (b != null) img.setImageBitmap(b) }
            r.addView(img, lp(dp(if (stickers) 56 else 36), dp(if (stickers) 56 else 36)))
            r.addView(label(if (stickers) e.name else ":${e.name}:", 15f, Fonts.mono(this)), lp(0, WRAP, 1f).margins(l = dp(12)))
            r.setOnClickListener {
                dialog().setTitle(e.name).setItems(arrayOf("rename", "remove")) { _, i ->
                    if (i == 0) prompt("rename", "name", e.name, mono = true) { n -> call("emoji_rename", "eid" to e.id, "name" to n.trim()) }
                    else confirm("remove ${e.name}?", "it stops showing everywhere it was used.", "remove", true) { call("emoji_remove", "eid" to e.id) }
                }.show()
            }
            body.addView(r, lp().margins(b = dp(6)))
        }
    }

    // ---- channels ----
    private fun channels(s: Server) {
        s.channels.forEachIndexed { i, ch ->
            val sub = if (ch.isVoice) "voice channel" else listOfNotNull(ch.topic.ifBlank { null }, if (ch.slow > 0) "slow mode ${slowWords(ch.slow)}" else null, if (ch.readonly) "only mods can post" else null, if (ch.nsfw) "NSFW" else null).joinToString(" · ").ifBlank { "text channel" }
            val row = row(if (ch.isVoice) R.drawable.ic_volume_up else R.drawable.ic_tag, ch.name, sub) { channelMenu(this, s, ch) }
            if (i > 0) row.addIcon(iconButton(R.drawable.ic_arrow_up, "move ${ch.name} up", Palette.TEXT_DIM, 18, 34) { call("channel_update", "cid" to ch.id, "move" to "up") }, 34)
            if (i < s.channels.size - 1) row.addIcon(iconButton(R.drawable.ic_arrow_down, "move ${ch.name} down", Palette.TEXT_DIM, 18, 34) { call("channel_update", "cid" to ch.id, "move" to "down") }, 34)
        }
        row(R.drawable.ic_add, "add a text channel", null) { prompt("new text channel", "channel-name", ok = "add") { n -> if (n.isNotBlank()) call("channel_create", "name" to n, "kind" to "text") } }
        row(R.drawable.ic_add, "add a voice channel", null) { prompt("new voice channel", "name", ok = "add") { n -> if (n.isNotBlank()) call("channel_create", "name" to n, "kind" to "voice") } }
    }

    // ---- moderation ----
    private fun moderation(s: Server) {
        section("verification level")
        note("how much someone needs before they can talk here. the server checks it on every message.")
        body.addView(choiceChips(listOf("none" to "none", "low" to "low", "medium" to "medium", "high" to "high"), s.verification) { update("verification" to it) }, lp())
        note("low: account has a recovery question. medium: account older than 5 minutes. high: in the server for 10 minutes.")
        section("blocked words")
        row(R.drawable.ic_block, if (s.filter.isEmpty()) "no blocked words" else s.filter.joinToString(", "), "messages with these words are stopped before they're sent") {
            prompt("blocked words", "word, another word", s.filter.joinToString(", "), message = "separate words with commas. up to 60.") { t ->
                update("filter" to JSONArray(t.split(",").map { it.trim() }.filter { it.isNotEmpty() }))
            }
        }
        section("content")
        toggle(R.drawable.ic_visibility_off, "NSFW server", "for adults only. NSFW servers can't be public.", s.nsfw) { update("nsfw" to it) }
    }

    // ---- welcome and rules ----
    private fun welcome(s: Server) {
        val w = s.welcome ?: Welcome(false, "", "")
        var on = w.on
        toggle(R.drawable.ic_celebration, "welcome card", "shows when someone joins", on) { on = it }
        body.addView(label("title", 13f, Fonts.bold(this)), lp().margins(t = dp(10), b = dp(6)))
        val t = field("welcome to ${s.name}!").apply { setText(w.title) }
        body.addView(t, lp())
        body.addView(label("message", 13f, Fonts.bold(this)), lp().margins(t = dp(12), b = dp(6)))
        val m = field("say hi in #general and read the rules", multiline = true).apply { setText(w.text) }
        body.addView(m, lp())
        body.addView(label("server rules", 13f, Fonts.bold(this)), lp().margins(t = dp(16), b = dp(6)))
        val rules = field("1. be kind\n2. no spam", multiline = true).apply { setText(s.rules); maxLines = 12 }
        body.addView(rules, lp())
        note("new members see the rules on their welcome card.")
        body.addView(secondaryButton("preview").apply {
            setOnClickListener {
                val text = listOf(m.text.toString(), rules.text.toString().let { if (it.isBlank()) "" else "server rules\n$it" }).filter { it.isNotBlank() }.joinToString("\n\n")
                Popup.card(this@ServerSettingsActivity, t.text.toString().ifBlank { "welcome to ${s.name}" }, text.ifBlank { "say hi!" }, s, R.drawable.ic_celebration, "let's go")
            }
        }, lp().margins(t = dp(10)))
        body.addView(primaryButton("save").apply {
            setOnClickListener {
                val wo = JSONObject().put("on", on).put("title", t.text.toString()).put("text", m.text.toString())
                update("welcome" to wo, "rules" to rules.text.toString()) { toast("saved", Popup.Kind.OK) }
            }
        }, lp().margins(t = dp(8)))
    }

    // ---- bots ----
    private fun botsPage(s: Server) {
        note("bots only do what you let them. tap one to change its settings or what it can do.")
        if (s.bots.isEmpty()) note("no bots here yet.")
        for (b in s.bots) {
            val u = State.user(b.u)
            val sub = (if (b.perms.isEmpty()) "can't do anything yet" else b.perms.joinToString(", ") { Bots.PERM_WORDS[it] ?: it }) + " · added by @${b.by}"
            row(R.drawable.ic_smart_toy, u.name, sub, tint = parseColor(u.color, Palette.WHITE)) { botMenu(s, b) }
        }
        body.addView(primaryButton("add a bot").apply { setOnClickListener { BotsActivity.open(this@ServerSettingsActivity) } }, lp().margins(t = dp(12)))
    }

    private fun botMenu(s: Server, b: BotSlot) {
        val name = State.user(b.u).name
        val items = ArrayList<Pair<String, () -> Unit>>()
        if (b.kind == "turns" || b.kind == "sprout") items += "settings" to { go(b.kind) }
        items += "what it can do" to {
            Net.call("bot_info", "u" to b.u) { d, err ->
                val o = d?.optJSONObject("bot") ?: run { toast(err ?: "that didn't work", Popup.Kind.ERROR); return@call }
                Bots.consentServer(this, BotInfo.from(o), s.id, s.name, b.perms)
            }
        }
        items += "manual" to { ManualActivity.open(this, b.u) }
        items += "remove from server" to {
            confirm("remove $name?", "it leaves ${s.name} and its settings are kept in case you add it again.", "remove", true) { call("bot_remove", "u" to b.u) { toast("$name was removed", Popup.Kind.OK) } }
        }
        dialog().setTitle(name).setItems(items.map { it.first }.toTypedArray()) { _, i -> items[i].second() }.show()
    }

    private fun cfg(s: Server, kind: String): JSONObject = s.bots.firstOrNull { it.kind == kind }?.cfg ?: JSONObject()
    private fun botU(s: Server, kind: String) = s.bots.firstOrNull { it.kind == kind }?.u ?: kind
    private fun saveCfg(s: Server, kind: String, k: String, v: Any?, ok: () -> Unit = { toast("saved", Popup.Kind.OK) }) =
        call("bot_config", "u" to botU(s, kind), "cfg" to JSONObject().put(k, v ?: JSONObject.NULL)) { ok() }

    private fun textChannels(s: Server) = s.channels.filter { it.kind == "text" }
    private fun chName(s: Server, cid: String?) = s.channels.firstOrNull { it.id == cid }?.let { "#" + it.name }
    private fun pickChannel(s: Server, title: String, none: String?, f: (String?) -> Unit) {
        val list = textChannels(s)
        val names = (listOfNotNull(none) + list.map { "#" + it.name }).toTypedArray()
        dialog().setTitle(title).setItems(names) { _, i -> if (none != null && i == 0) f(null) else f(list[i - if (none != null) 1 else 0].id) }.show()
    }
    private fun pickRoles(s: Server, title: String, current: List<String>, max: Int, f: (List<String>) -> Unit) {
        val roles = Bots.safeRoles(s)
        if (roles.isEmpty()) { toast("make a role without moderator powers first", Popup.Kind.WARN); return }
        val checked = BooleanArray(roles.size) { roles[it].id in current }
        dialog().setTitle(title).setMultiChoiceItems(roles.map { it.name }.toTypedArray(), checked) { _, i, v -> checked[i] = v }
            .setPositiveButton("save") { _, _ -> val pick = roles.filterIndexed { i, _ -> checked[i] }.map { it.id }; if (pick.size > max) toast("up to $max roles", Popup.Kind.WARN) else f(pick) }
            .setNegativeButton("cancel", null).show()
    }
    private fun roleName(s: Server, id: String) = s.roles.firstOrNull { it.id == id }?.name ?: "deleted role"

    private fun messageEditor(s: Server, key: String, label: String, o: JSONObject?, hint: String) {
        val on = o?.optBoolean("on") == true
        val cid = o?.optString("cid")?.takeIf { it.isNotEmpty() && it != "null" }
        val text = o?.optString("text").orEmpty()
        fun save(on2: Boolean, cid2: String?, text2: String) = saveCfg(s, "turns", key, JSONObject().put("on", on2).put("cid", cid2 ?: JSONObject.NULL).put("text", text2))
        toggle(if (key == "welcome") R.drawable.ic_celebration else R.drawable.ic_logout, "$label message", if (on) (chName(s, cid) ?: "first channel") + " · " + text.ifBlank { hint } else "off", on) { save(it, cid, text) }
        if (on) {
            row(R.drawable.ic_tag, "channel", chName(s, cid) ?: "the first text channel") { pickChannel(s, "$label channel", "the first text channel") { save(true, it, text) } }
            row(R.drawable.ic_edit, "text", text.ifBlank { hint }) {
                prompt("$label message", hint, text, message = "{user} is their name, {mention} pings them, {server} is this server, {count} is how many people are here.") { save(true, cid, it) }
            }
        }
    }

    private fun turnsPage(s: Server) {
        val c = cfg(s, "turns")
        section("welcome and goodbye")
        messageEditor(s, "welcome", "welcome", c.optJSONObject("welcome"), "welcome to {server}, {mention}!")
        messageEditor(s, "goodbye", "goodbye", c.optJSONObject("goodbye"), "{user} left {server}.")

        section("roles")
        val auto = (c.optJSONArray("autoroles")?.strings() ?: emptyList())
        row(R.drawable.ic_label, "join roles", if (auto.isEmpty()) "give new members a role when they join" else auto.joinToString(", ") { roleName(s, it) }) {
            pickRoles(s, "roles for new members", auto, 10) { saveCfg(s, "turns", "autoroles", JSONArray(it)) }
        }
        val rr = (c.optJSONArray("rr")?.objects() ?: emptyList())
        row(R.drawable.ic_add_reaction, "new reaction role message", "people react with an emoji to get a role") { reactionRoles(s) }
        for (x in rr) {
            val pairs = (x.optJSONArray("pairs")?.objects() ?: emptyList())
            row(R.drawable.ic_add_reaction, (chName(s, x.optString("cid")) ?: "#deleted") + " · ${pairs.size} roles", pairs.joinToString("  ") { it.optString("emoji").let { e -> if (e.startsWith("c:")) ":" + (s.emojis.firstOrNull { em -> em.id == e.drop(2) }?.name ?: "emoji") + ":" else e } + " " + roleName(s, it.optString("role")) }) {
                confirm("stop this reaction role message?", "the message stays, but reacting won't give roles anymore.", "stop", true) { saveCfg(s, "turns", "rrRemove", x.optString("mid")) }
            }
        }

        section("automod")
        val am = c.optJSONObject("automod") ?: JSONObject()
        fun amSave(k: String, v: Any) = saveCfg(s, "turns", "automod", JSONObject(am.toString()).put(k, v))
        toggle(R.drawable.ic_link, "block links", "messages with web links are stopped", am.optBoolean("links")) { amSave("links", it) }
        toggle(R.drawable.ic_person_add, "block invites", "stops invites to other servers", am.optBoolean("invites")) { amSave("invites", it) }
        toggle(R.drawable.ic_block, "block shouting", "stops messages that are mostly capital letters", am.optBoolean("caps")) { amSave("caps", it) }
        toggle(R.drawable.ic_shield, "slow down spam", "stops the same message sent again and again", am.optBoolean("spam")) { amSave("spam", it) }
        val ment = am.optInt("mentions")
        row(R.drawable.ic_group, "mention limit", if (ment == 0) "off" else "stops messages that ping more than $ment people") {
            prompt("mention limit", "0", "$ment", message = "most people one message can ping. 0 turns it off.") { t -> amSave("mentions", t.trim().toIntOrNull()?.coerceIn(0, 50) ?: 0) }
        }
        note("people who can manage messages skip automod.")
        val log = c.optString("log").takeIf { it.isNotEmpty() && it != "null" }
        row(R.drawable.ic_history, "log channel", chName(s, log) ?: "turns writes down what automod stopped") { pickChannel(s, "log channel", "no log") { saveCfg(s, "turns", "log", it) } }

        section("custom commands")
        val cmds = (c.optJSONArray("commands")?.objects() ?: emptyList())
        fun saveCmds(list: List<JSONObject>) = saveCfg(s, "turns", "commands", JSONArray(list))
        for (x in cmds) row(R.drawable.ic_terminal, "/" + x.optString("name"), x.optString("reply")) {
            dialog().setTitle("/" + x.optString("name")).setItems(arrayOf("change the reply", "delete")) { _, i ->
                if (i == 0) prompt("/" + x.optString("name"), "what turns says", x.optString("reply"), message = "{user} is whoever used it.") { t -> saveCmds(cmds.map { if (it === x) JSONObject(it.toString()).put("reply", t) else it }) }
                else saveCmds(cmds.filter { it !== x })
            }.show()
        }
        if (cmds.size < 30) row(R.drawable.ic_add, "add a command", "${cmds.size} of 30") {
            prompt("command name", "rules", message = "people type /name to use it.") { n ->
                val name = n.trim().removePrefix("/").lowercase()
                prompt("/$name", "what turns says", message = "{user} is whoever used it.") { t -> saveCmds(cmds + JSONObject().put("name", name).put("reply", t)) }
            }
        }
        note("type /manual-setup @${botU(s, "turns")} in any channel to get the turns manual again.")
    }

    private fun reactionRoles(s: Server) {
        val roles = Bots.safeRoles(s)
        if (roles.isEmpty()) { toast("make a role without moderator powers first", Popup.Kind.WARN); return }
        pickChannel(s, "post it in...", null) { cid ->
            prompt("reaction role message", "react to pick your roles!", message = "the message people will react to.") { text ->
                val pairs = JSONArray()
                fun next() {
                    val names = (listOf("done, post it") + roles.map { it.name }).toTypedArray()
                    dialog().setTitle(if (pairs.length() == 0) "pick a role" else "${pairs.length()} added. pick another role?").setItems(names) { _, i ->
                        if (i == 0) {
                            if (pairs.length() == 0) { toast("add at least one role", Popup.Kind.WARN); return@setItems }
                            call("bot_rr_post", "cid" to cid, "text" to text, "pairs" to pairs) { toast("posted", Popup.Kind.OK) }
                        } else {
                            val r = roles[i - 1]
                            prompt("emoji for ${r.name}", "🍀", message = "type or paste one emoji.") { e -> pairs.put(JSONObject().put("emoji", e.trim()).put("role", r.id)); if (pairs.length() < 20) next() else call("bot_rr_post", "cid" to cid, "text" to text, "pairs" to pairs) { toast("posted", Popup.Kind.OK) } }
                        }
                    }.show()
                }
                next()
            }
        }
    }

    private fun sproutPage(s: Server) {
        val c = cfg(s, "sprout")
        note("sprout gives people a little xp for each message (once a minute) and levels them up.")
        section("level-up message")
        val ann = c.optString("announce").ifEmpty { "here" }
        body.addView(choiceChips(listOf("here" to "in the same channel", "off" to "off", "ch" to "one channel"), if (ann == "here" || ann == "off") ann else "ch") { v ->
            if (v == "ch") pickChannel(s, "level-up channel", null) { saveCfg(s, "sprout", "announce", it) } else saveCfg(s, "sprout", "announce", v)
        }, lp())
        if (ann != "here" && ann != "off") note("level-ups go to " + (chName(s, ann) ?: "a deleted channel") + ".")
        val text = c.optString("text").takeIf { it.isNotEmpty() && it != "null" }
        row(R.drawable.ic_edit, "message", text ?: "{mention} grew to level {level}!") {
            prompt("level-up message", "{mention} grew to level {level}!", text.orEmpty(), message = "{user}, {mention} and {level} work here.") { saveCfg(s, "sprout", "text", it) }
        }
        section("rewards")
        val rewards = (c.optJSONArray("rewards")?.objects() ?: emptyList())
        fun saveRewards(list: List<JSONObject>) = saveCfg(s, "sprout", "rewards", JSONArray(list))
        for (x in rewards) row(R.drawable.ic_label, "level ${x.optInt("level")}", roleName(s, x.optString("role"))) {
            confirm("remove this reward?", "people who already have the role keep it.", "remove", true) { saveRewards(rewards.filter { it !== x }) }
        }
        if (rewards.size < 25) row(R.drawable.ic_add, "add a reward", "give a role when someone reaches a level") {
            val roles = Bots.safeRoles(s)
            if (roles.isEmpty()) { toast("make a role without moderator powers first", Popup.Kind.WARN); return@row }
            prompt("which level?", "5", message = "a number from 1 to 200.") { lv ->
                val n = lv.trim().toIntOrNull()?.coerceIn(1, 200) ?: run { toast("that's not a number", Popup.Kind.WARN); return@prompt }
                dialog().setTitle("role for level $n").setItems(roles.map { it.name }.toTypedArray()) { _, i -> saveRewards(rewards + JSONObject().put("level", n).put("role", roles[i].id)) }.show()
            }
        }
        section("no xp channels")
        val noxp = (c.optJSONArray("noxp")?.strings() ?: emptyList())
        row(R.drawable.ic_block, if (noxp.isEmpty()) "every channel gives xp" else noxp.mapNotNull { chName(s, it) }.joinToString(", "), "messages here don't count") {
            val list = textChannels(s); val checked = BooleanArray(list.size) { list[it].id in noxp }
            dialog().setTitle("no xp in...").setMultiChoiceItems(list.map { "#" + it.name }.toTypedArray(), checked) { _, i, v -> checked[i] = v }
                .setPositiveButton("save") { _, _ -> saveCfg(s, "sprout", "noxp", JSONArray(list.filterIndexed { i, _ -> checked[i] }.map { it.id })) }
                .setNegativeButton("cancel", null).show()
        }
    }

    // ---- going public ----
    private fun public(s: Server) {
        note("public servers show up in explore for everyone on turnip. turnip checks these on its server, so they can't be skipped.")
        val checks = listOf(
            "members" to "5 or more members", "week" to "at least a week old", "NSFW" to "not NSFW, and no NSFW channels",
            "description" to "a description", "icon" to "a server icon", "verification" to "verification level low or higher",
            "rules" to "server rules", "turnip" to "not taken off explore by turnip", "standing" to "owner account in good standing",
        )
        for ((key, words) in checks) {
            val bad = s.publicProblems.any { it.contains(key, true) }
            val r = horizontal().apply { setPadding(dp(12), dp(10), dp(12), dp(10)); background = rounded(Palette.PANEL, dp(12).toFloat()) }
            r.addIcon(icon(if (bad) R.drawable.ic_close else R.drawable.ic_check, if (bad) Palette.RED else Palette.GREEN, 18, 24), 24)
            r.addView(label(words, 14f, Fonts.regular(this), if (bad) Palette.WHITE else Palette.TEXT_DIM), lp(0, WRAP, 1f).margins(l = dp(10)))
            body.addView(r, lp().margins(b = dp(6)))
        }
        val ready = s.publicProblems.isEmpty()
        toggle(R.drawable.ic_public, "public server", if (s.isPublic) "listed in explore" else if (ready) "ready to go public" else "finish the list first", s.isPublic, enabled = ready || s.isPublic) { update("isPublic" to it) }
    }

    // ---- audit log ----
    private fun audit(s: Server) {
        if (s.audit.isEmpty()) note("nothing yet.")
        for (e in s.audit.sortedByDescending { it.ts }) {
            val r = horizontal().apply { setPadding(dp(10), dp(8), dp(10), dp(8)); background = rounded(Palette.PANEL, dp(12).toFloat()); gravity = Gravity.TOP }
            r.addView(AvatarView(this).apply { user = State.user(e.by) }, lp(dp(28), dp(28)))
            val t = vertical()
            t.addView(label("${State.user(e.by).name} ${e.what}", 14f, Fonts.regular(this)), lp())
            t.addView(label(Time.clock(e.ts, prefs.time24), 11.5f, Fonts.mono(this), Palette.TEXT_MUTED), lp().margins(t = dp(2)))
            r.addView(t, lp(0, WRAP, 1f).margins(l = dp(10)))
            body.addView(r, lp().margins(b = dp(6)))
        }
    }

    // ---- pictures ----
    private fun pick(code: Int, title: String) {
        try { startActivityForResult(Intent.createChooser(Intent(Intent.ACTION_GET_CONTENT).setType("image/*").addCategory(Intent.CATEGORY_OPENABLE), title), code) }
        catch (e: Exception) { toast("no app found to pick a picture", Popup.Kind.WARN) }
    }

    @Deprecated("framework callback")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data ?: return
        if (resultCode != RESULT_OK) return
        val aspect = when (requestCode) { 32 -> "banner"; 31, 41, 42 -> "square"; else -> "free" }
        if (requestCode in listOf(31, 32, 41, 42) && PhotoEditorActivity.maybeEdit(this, requestCode, uri, aspect)) return
        when (if (requestCode >= 1000) requestCode - 1000 else requestCode) {
            31 -> Images.encode(this, uri, 256, 110_000)?.let { update("icon" to it) } ?: toast("couldn't use that picture", Popup.Kind.ERROR)
            32 -> Images.encode(this, uri, 960, 290_000)?.let { b -> update("banner" to b) { toast("banner saved", Popup.Kind.OK) } } ?: toast("couldn't use that picture", Popup.Kind.ERROR)
            41, 42 -> {
                val sticker = requestCode % 1000 == 42
                val b64 = Images.encode(this, uri, if (sticker) 320 else 128, if (sticker) 240_000 else 78_000, png = true)
                if (b64 == null) { toast("couldn't use that picture", Popup.Kind.ERROR); return }
                prompt(if (sticker) "name this sticker" else "name this emoji", "name", mono = true, message = "2 to 24 letters, numbers or _", ok = "add") { n ->
                    call("emoji_add", "name" to n.trim(), "img" to b64, "sticker" to sticker) {
                        toast(if (sticker) "sticker added" else "emoji added. type :${n.trim().lowercase()}: to use it", Popup.Kind.OK)
                    }
                }
            }
        }
    }

    companion object {
        fun slowWords(sec: Int) = when { sec < 60 -> "${sec}s"; sec < 3600 -> "${sec / 60}m"; else -> "${sec / 3600}h" }

        /** Rename, topic, slow mode, read-only, NSFW, mute or delete a channel. Editing needs manage channels. */
        fun channelMenu(a: BaseActivity, s: Server, ch: Channel) {
            val manage = s.can("manage_channels")
            val mute = if (a.prefs.channelMuted(ch.id)) "unmute for me" else "mute for me"
            val items = when {
                !manage -> arrayOf(mute)
                ch.isVoice -> arrayOf("rename", "delete")
                else -> arrayOf("rename", "set topic", "slow mode", if (ch.readonly) "let everyone post" else "only mods can post", if (ch.nsfw) "unmark NSFW" else "mark NSFW", mute, "delete")
            }
            fun upd(vararg kv: Pair<String, Any?>) = Net.call("channel_update", "id" to s.id, "cid" to ch.id, *kv) { _, e -> if (e != null) a.toast(e, Popup.Kind.ERROR) }
            a.dialog().setTitle(if (ch.isVoice) ch.name else "#${ch.name}").setItems(items) { _, i ->
                when (items[i]) {
                    "rename" -> a.prompt("rename channel", "name", ch.name) { n -> if (n.isNotBlank()) upd("name" to n) }
                    "set topic" -> a.prompt("channel topic", "what's this channel for?", ch.topic) { t -> upd("topic" to t) }
                    "slow mode" -> {
                        val opts = listOf(0, 5, 10, 30, 60, 300, 900, 3600)
                        a.dialog().setTitle("slow mode").setItems(opts.map { if (it == 0) "off" else slowWords(it) + " between messages" }.toTypedArray()) { _, j -> upd("slow" to opts[j]) }.show()
                    }
                    "only mods can post" -> upd("readonly" to true)
                    "let everyone post" -> upd("readonly" to false)
                    "mark NSFW" -> upd("nsfw" to true)
                    "unmark NSFW" -> upd("nsfw" to false)
                    "mute for me", "unmute for me" -> { val m = !a.prefs.channelMuted(ch.id); a.prefs.set("mute_ch_${ch.id}", m); a.toast(if (m) "#${ch.name} muted" else "#${ch.name} unmuted") }
                    "delete" -> a.confirm("delete ${ch.name}?", "every message in it goes too. this can't be undone.", "delete", true) {
                        Net.call("channel_delete", "id" to s.id, "cid" to ch.id) { _, e -> if (e != null) a.toast(e) }
                    }
                }
            }.show()
        }
    }
}

/**
 * Your customization page (the yellow pages in the design): banner, colours, pattern, picture, name,
 * pronouns and bio, with a live preview. Everyone starts in turnip grey.
 */
class EditProfileActivity : BaseActivity() {
    private var avatar: String? = null
    private var color = "#9CA3AF"
    private var theme: List<String>? = null
    private var pattern = "plain"
    private var anim = false
    private var banner: String? = null
    private var bannerChanged = false
    private lateinit var previewBanner: BannerView
    private lateinit var previewAvatar: AvatarView
    private lateinit var previewName: TextView
    private lateinit var previewSub: TextView
    private lateinit var previewBar: LinearLayout
    private lateinit var barName: TextView
    private lateinit var barHandle: TextView
    private lateinit var pickerBox: FrameLayout
    private lateinit var base: User

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (prefs.token == null) return
        val me = State.me ?: run { finish(); return }
        base = me
        avatar = me.avatar; color = me.color; theme = me.theme; pattern = me.pattern; anim = me.anim
        val root = vertical().apply { setBackgroundColor(Palette.BLACK) }
        val save = label("save", 15f, Fonts.bold(this), Palette.ACCENT).apply { setPadding(dp(12), dp(8), dp(12), dp(8)); isClickable = true }
        root.addView(topBar("customize profile", save), lp())
        val body = vertical().apply { setPadding(dp(16), dp(8), dp(16), dp(30)) }
        root.addView(ScrollView(this).apply { addView(body) }, lp(MATCH, 0, 1f))
        setContentView(root)

        // live preview: the profile card and the profile bar
        val card = vertical().apply { background = rounded(Palette.PANEL, dp(18).toFloat()) }
        val head = FrameLayout(this)
        previewBanner = BannerView(this).apply { set(theme, pattern, me.banner, me.u, anim); radiusTop = dp(18).toFloat() }
        head.addView(previewBanner, flp(MATCH, dp(100)))
        val ring = FrameLayout(this).apply { background = oval(Palette.PANEL); setPadding(dp(4), dp(4), dp(4), dp(4)) }
        previewAvatar = AvatarView(this).apply { user = me }
        ring.addView(previewAvatar, flp(MATCH, MATCH))
        head.addView(ring, flp(dp(76), dp(76), Gravity.TOP or Gravity.START).apply { topMargin = dp(60); leftMargin = dp(14) })
        card.addView(head, lp(MATCH, dp(140)))
        previewName = label(me.name, 19f, Fonts.bold(this))
        previewSub = label("", 12.5f, Fonts.mono(this), Palette.TEXT_DIM)
        card.addView(previewName, lp().margins(l = dp(16), t = dp(4)))
        card.addView(previewSub, lp().margins(l = dp(16), t = dp(2), b = dp(14)))
        body.addView(card, lp().margins(t = dp(8)))
        previewBar = horizontal().apply { setPadding(dp(12), dp(8), dp(12), dp(8)) }
        barName = label(me.name, 14f, Fonts.bold(this)); barHandle = label("@${me.u}", 11.5f, Fonts.mono(this))
        previewBar.addView(vertical().apply { addView(barName, lp()); addView(barHandle, lp()) }, lp(0, WRAP, 1f))
        body.addView(previewBar, lp().margins(t = dp(8)))
        body.addView(label("that's your profile bar on the home screen.", 11.5f, Fonts.regular(this), Palette.TEXT_MUTED), lp().margins(t = dp(4)))

        section(body, "banner")
        val bb = horizontal()
        bb.addView(secondaryButton("pick a banner").apply { setOnClickListener { pick(52, "profile banner") } }, lp(0, WRAP, 1f).margins(r = dp(4)))
        bb.addView(secondaryButton("remove").apply { setOnClickListener { banner = null; bannerChanged = true; previewBanner.banner(null); previewBanner.picture = null } }, lp(0, WRAP, 1f).margins(l = dp(4)))
        body.addView(bb, lp())
        body.addView(label("a wide picture works best. without one, your colours and pattern are the banner.", 12f, Fonts.regular(this), Palette.TEXT_MUTED), lp().margins(t = dp(6)))

        section(body, "colours and pattern")
        pickerBox = FrameLayout(this)
        body.addView(pickerBox, lp())
        buildPicker()
        body.addView(horizontal().apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(dp(12), dp(10), dp(8), dp(10)); background = rounded(Palette.PANEL, dp(12).toFloat())
            addIcon(icon(R.drawable.ic_motion_photos_on, Palette.WHITE, 20, 26), 26)
            addView(vertical().apply {
                addView(label("animated background", 15f, Fonts.bold(this@EditProfileActivity)), lp())
                addView(label("your banner's colours and pattern move slowly.", 12.5f, Fonts.regular(this@EditProfileActivity), Palette.TEXT_MUTED), lp())
            }, lp(0, WRAP, 1f).margins(l = dp(10)))
            addView(Switch(this@EditProfileActivity).apply { isChecked = anim; setOnCheckedChangeListener { _, v -> anim = v; previewBanner.anim = v } }, lp(WRAP, WRAP))
        }, lp().margins(t = dp(10), b = dp(4)))
        body.addView(linkText("reset to turnip grey").apply { gravity = Gravity.START; setOnClickListener { theme = null; pattern = "plain"; buildPicker(); redraw() } }, lp())

        section(body, "picture")
        val pr = horizontal()
        pr.addView(secondaryButton("change picture").apply { setOnClickListener { pick(51, "profile picture") } }, lp(0, WRAP, 1f).margins(r = dp(4)))
        pr.addView(secondaryButton("remove").apply { setOnClickListener { avatar = null; redraw() } }, lp(0, WRAP, 1f).margins(l = dp(4)))
        body.addView(pr, lp())
        body.addView(label("picture colour, when you have no picture", 13f, Fonts.bold(this)), lp().margins(t = dp(10)))
        body.addView(swatches(color) { color = it; redraw() }, lp())

        section(body, "about you")
        body.addView(label("display name", 13f, Fonts.bold(this)), lp().margins(b = dp(6)))
        val name = field("display name").apply { setText(me.name) }
        body.addView(name, lp())
        body.addView(label("pronouns", 13f, Fonts.bold(this)), lp().margins(t = dp(14), b = dp(6)))
        val pronouns = field("they/them, she/her, he/him...").apply { setText(me.pronouns) }
        body.addView(pronouns, lp())
        body.addView(label("about me", 13f, Fonts.bold(this)), lp().margins(t = dp(14), b = dp(6)))
        val bio = field("say something about yourself", multiline = true).apply { setText(me.bio) }
        body.addView(bio, lp())
        val count = label("${me.bio.length}/190", 11f, Fonts.mono(this), Palette.TEXT_MUTED).apply { gravity = Gravity.END }
        body.addView(count, lp().margins(t = dp(4)))
        bio.onChange { count.text = "${it.length}/190"; count.setTextColor(if (it.length > 190) Palette.RED else Palette.TEXT_MUTED) }
        name.onChange { base = base.copy(name = it.ifBlank { me.u }); redraw() }
        pronouns.onChange { base = base.copy(pronouns = it.trim()); redraw() }
        redraw()
        Motion.stagger(body, 20)

        save.setOnClickListener {
            if (bio.text.length > 190) { toast("your bio is too long", Popup.Kind.WARN); return@setOnClickListener }
            save.isEnabled = false; save.alpha = 0.5f
            val args = mutableListOf<Pair<String, Any?>>("name" to name.text.toString(), "bio" to bio.text.toString(), "pronouns" to pronouns.text.toString().trim(),
                "color" to color, "avatar" to avatar, "theme" to theme?.let { JSONArray(it) }, "pattern" to pattern, "anim" to anim)
            if (bannerChanged) args.add("banner" to banner)
            Net.call("profile", *args.toTypedArray()) { d, err ->
                save.isEnabled = true; save.alpha = 1f
                if (d == null) toast(err ?: "couldn't save", Popup.Kind.ERROR) else { State.applyMe(d.getJSONObject("me")); toast("profile saved", Popup.Kind.OK); finish() }
            }
        }
    }

    private fun buildPicker() {
        pickerBox.removeAllViews()
        pickerBox.addView(lookPicker(theme, pattern) { t, p -> theme = t; pattern = p; redraw() }, flp(MATCH, WRAP))
    }

    private fun section(body: LinearLayout, t: String) = body.addView(label(t, 12f, Fonts.bold(this), Palette.TEXT_MUTED), lp().margins(t = dp(22), b = dp(8)))

    private fun redraw() {
        val u = base.copy(avatar = avatar, color = color, theme = theme, pattern = pattern)
        previewAvatar.user = u
        previewBanner.theme = theme; previewBanner.pattern = pattern
        previewName.text = u.name
        previewSub.text = "@${u.u}" + if (u.pronouns.isNotBlank()) "  ·  ${u.pronouns}" else ""
        previewBar.background = Looks.gradient(theme)
        val fg = Looks.textOver(theme)
        barName.text = u.name; barName.setTextColor(fg); barHandle.setTextColor(colorWithAlpha(fg, 200))
    }

    private fun pick(code: Int, title: String) {
        try { startActivityForResult(Intent.createChooser(Intent(Intent.ACTION_GET_CONTENT).setType("image/*").addCategory(Intent.CATEGORY_OPENABLE), title), code) }
        catch (e: Exception) { toast("no app found to pick a picture", Popup.Kind.WARN) }
    }

    @Deprecated("framework callback")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data ?: return
        if (resultCode != RESULT_OK) return
        if ((requestCode == 51 || requestCode == 52) && PhotoEditorActivity.maybeEdit(this, requestCode, uri, if (requestCode == 52) "banner" else "square")) return
        val requestCode = requestCode % 1000
        if (requestCode == 51) {
            val b64 = Images.encode(this, uri, 320, 110_000)
            if (b64 == null) toast("couldn't use that picture", Popup.Kind.ERROR) else { avatar = b64; redraw() }
        } else if (requestCode == 52) {
            val b64 = Images.encode(this, uri, 960, 290_000)
            if (b64 == null) toast("couldn't use that picture", Popup.Kind.ERROR) else {
                banner = b64; bannerChanged = true
                previewBanner.picture = Avatars.bitmap(b64)
            }
        }
    }
}
