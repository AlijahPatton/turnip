package app.turnip

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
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

val SWATCHES = listOf("#F2C400", "#F59E0B", "#EF4444", "#EC4899", "#A080C2", "#8B5CF6", "#3B82F6", "#14B8A6", "#8BB678", "#22C55E", "#9CA3AF", "#FFFFFF")

/** A row of colour dots to pick from. */
fun BaseActivity.swatches(current: String, onPick: (String) -> Unit): LinearLayout {
    val row = horizontal().apply { setPadding(0, dp(6), 0, dp(6)) }
    val scroll = android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(row) }
    fun draw(sel: String) {
        row.removeAllViews()
        for (c in SWATCHES) {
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

/** Public servers anyone can join. */
class ExploreActivity : BaseActivity() {
    private lateinit var list: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (prefs.token == null) return
        val root = vertical().apply { setBackgroundColor(Palette.BLACK) }
        root.addView(topBar("explore servers", iconButton(R.drawable.ic_refresh, "refresh") { load() }), lp())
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
            val arr = d.getJSONArray("servers").objects()
            if (arr.isEmpty()) {
                list.addView(label("no public servers yet", 16f, Fonts.bold(this)), lp().margins(t = dp(20)))
                list.addView(label("server owners can make theirs public in server settings, and then it shows up here.", 13f, Fonts.regular(this), Palette.TEXT_MUTED), lp().margins(t = dp(4)))
            }
            for (o in arr) {
                val s = Server(o.getString("id"), o.getString("name"), o.optString("desc"), o.optString("color", "#F2C400"), o.str("icon"), "", true, null, emptyList(), emptyList(), emptyMap())
                val row = horizontal().apply { setPadding(dp(12), dp(12), dp(12), dp(12)); background = rounded(Palette.PANEL, dp(14).toFloat()) }
                row.addView(ServerIconView(this).apply { server = s }, lp(dp(52), dp(52)))
                val t = vertical()
                t.addView(label(s.name, 15f, Fonts.bold(this)), lp())
                if (s.desc.isNotBlank()) t.addView(label(s.desc, 13f, Fonts.regular(this), Palette.TEXT_DIM).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END }, lp().margins(t = dp(2)))
                t.addView(label("${o.optInt("count")} members", 12f, Fonts.regular(this), Palette.TEXT_MUTED), lp().margins(t = dp(2)))
                row.addView(t, lp(0, WRAP, 1f).margins(l = dp(12)))
                val joined = o.optBoolean("joined")
                val b = (if (joined) secondaryButton("joined") else primaryButton("join")).apply { setPadding(dp(14), dp(8), dp(14), dp(8)) }
                if (!joined) b.setOnClickListener {
                    b.busy(true, "join")
                    Net.call("server_join", "id" to s.id) { r, e ->
                        b.busy(false, "join")
                        if (r == null) toast(e ?: "couldn't join") else { val sv = Server.from(r.getJSONObject("server")); State.servers[sv.id] = sv; State.fire("servers"); toast("joined ${sv.name}"); load() }
                    }
                }
                row.addView(b, lp(WRAP, WRAP))
                list.addView(row, lp().margins(t = dp(10)))
            }
        }
    }
}

/** Server settings: owners edit everything, members can see the invite and leave. */
class ServerSettingsActivity : BaseActivity() {
    private lateinit var id: String
    private lateinit var body: LinearLayout
    private val onState: (String) -> Unit = { if (it == "servers") render() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (prefs.token == null) return
        id = intent.getStringExtra("id") ?: run { finish(); return }
        val root = vertical().apply { setBackgroundColor(Palette.BLACK) }
        root.addView(topBar("server settings"), lp())
        body = vertical().apply { setPadding(dp(16), dp(4), dp(16), dp(30)) }
        root.addView(ScrollView(this).apply { addView(body) }, lp(MATCH, 0, 1f))
        setContentView(root)
    }

    override fun onStart() { super.onStart(); State.listen(onState); render() }
    override fun onStop() { super.onStop(); State.unlisten(onState) }

    private fun section(t: String) = body.addView(label(t, 12f, Fonts.bold(this), Palette.TEXT_MUTED), lp().margins(t = dp(22), b = dp(6)))

    private fun row(res: Int, title: String, sub: String? = null, danger: Boolean = false, f: (() -> Unit)?): LinearLayout {
        val r = horizontal().apply { setPadding(dp(12), dp(12), dp(10), dp(12)); background = pressable(rounded(Palette.PANEL, dp(12).toFloat())); isClickable = f != null; f?.let { g -> setOnClickListener { g() } } }
        r.addIcon(icon(res, if (danger) Palette.RED else Palette.WHITE, 20, 26), 26)
        val t = vertical()
        t.addView(label(title, 15f, Fonts.bold(this), if (danger) Palette.RED else Palette.WHITE), lp())
        if (sub != null) t.addView(label(sub, 12.5f, Fonts.regular(this), Palette.TEXT_MUTED).apply { maxLines = 3; ellipsize = TextUtils.TruncateAt.END }, lp().margins(t = dp(2)))
        r.addView(t, lp(0, WRAP, 1f).margins(l = dp(10)))
        body.addView(r, lp().margins(b = dp(6)))
        return r
    }

    private fun update(vararg kv: Pair<String, Any?>) = Net.call("server_update", "id" to id, *kv) { _, err -> if (err != null) toast(err) }

    private fun render() {
        val s = State.servers[id] ?: run { finish(); return }
        val owner = s.owner == State.myName
        body.removeAllViews()
        val head = horizontal().apply { setPadding(0, dp(12), 0, 0) }
        head.addView(ServerIconView(this).apply { server = s; isClickable = owner; if (owner) setOnClickListener { pickIcon() } }, lp(dp(64), dp(64)))
        val ht = vertical()
        ht.addView(label(s.name, 20f, Fonts.bold(this)), lp())
        ht.addView(label("${s.members.size} members · owned by @${s.owner}", 12.5f, Fonts.regular(this), Palette.TEXT_MUTED), lp().margins(t = dp(2)))
        head.addView(ht, lp(0, WRAP, 1f).margins(l = dp(12)))
        body.addView(head, lp())

        section("invite")
        row(R.drawable.ic_link, "invite code: ${s.invite ?: "-"}", "tap to copy. anyone with this code can join.") {
            (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("invite", s.invite)); toast("invite copied")
        }
        if (owner) row(R.drawable.ic_refresh, "make a new invite code", "the old code stops working.") { confirm("new invite code?", "the old code stops working.", "make new") { update("newInvite" to true) } }

        if (owner) {
            section("overview")
            row(R.drawable.ic_edit, "name", s.name) { prompt("server name", "name", s.name) { if (it.isNotBlank()) update("name" to it.trim()) } }
            row(R.drawable.ic_text_fields, "description", s.desc.ifBlank { "add a short description" }) { prompt("description", "what's this server about?", s.desc) { update("desc" to it) } }
            row(R.drawable.ic_image, "server icon", if (s.icon != null) "tap to change, long press to remove" else "pick a picture") { pickIcon() }.setOnLongClickListener { update("icon" to null); true }
            body.addView(label("server colour", 13f, Fonts.bold(this)), lp().margins(t = dp(8)))
            body.addView(swatches(s.color) { update("color" to it) }, lp())
            val pub = row(R.drawable.ic_public, "public server", "shows up in explore so anyone can join.", f = null)
            pub.addView(Switch(this).apply { isChecked = s.isPublic; setOnCheckedChangeListener { _, on -> update("isPublic" to on) } }, lp(WRAP, WRAP))

            section("channels")
            for (ch in s.channels) row(if (ch.isVoice) R.drawable.ic_volume_up else R.drawable.ic_tag, ch.name, if (ch.isVoice) "voice channel" else ch.topic.ifBlank { "text channel" }) { channelMenu(this, s, ch) }
            row(R.drawable.ic_add, "add a text channel") { prompt("new text channel", "channel-name", ok = "add") { n -> if (n.isNotBlank()) Net.call("channel_create", "id" to id, "name" to n, "kind" to "text") { _, e -> if (e != null) toast(e) } } }
            row(R.drawable.ic_add, "add a voice channel") { prompt("new voice channel", "name", ok = "add") { n -> if (n.isNotBlank()) Net.call("channel_create", "id" to id, "name" to n, "kind" to "voice") { _, e -> if (e != null) toast(e) } } }
        }

        section("members · ${s.members.size}")
        for (m in s.members.sortedBy { State.user(it.u).name.lowercase() }) {
            val u = State.user(m.u).copy(status = m.status)
            val r = horizontal().apply { setPadding(dp(10), dp(8), dp(6), dp(8)); background = pressable(rounded(Palette.PANEL, dp(12).toFloat())); isClickable = true; setOnClickListener { Sheets.profile(this@ServerSettingsActivity, u.u) } }
            r.addView(AvatarView(this).apply { user = u; showStatus = true }, lp(dp(36), dp(36)))
            val t = vertical()
            t.addView(label(u.name, 14f, Fonts.bold(this)), lp())
            t.addView(label(if (m.u == s.owner) "owner" else "@${u.u}", 12f, Fonts.mono(this), Palette.TEXT_MUTED), lp())
            r.addView(t, lp(0, WRAP, 1f).margins(l = dp(10)))
            if (owner && m.u != s.owner) r.addIcon(iconButton(R.drawable.ic_person_remove, "remove ${u.name}", Palette.TEXT_DIM) {
                dialog().setTitle("remove ${u.name}?").setItems(arrayOf("kick (they can come back with an invite)", "ban (they can't come back)")) { _, i ->
                    Net.call("member_kick", "id" to id, "u" to u.u, "ban" to (i == 1)) { _, e -> toast(e ?: if (i == 1) "banned" else "kicked") }
                }.show()
            })
            body.addView(r, lp().margins(b = dp(6)))
        }

        section("danger zone")
        if (owner) row(R.drawable.ic_delete, "delete server", "removes every channel and message for everyone. this can't be undone.", danger = true) {
            prompt("delete ${s.name}?", s.name, message = "type the server's name to confirm.", ok = "delete") { t ->
                if (t.trim() != s.name) { toast("the name didn't match"); return@prompt }
                Net.call("server_delete", "id" to id) { _, e -> if (e != null) toast(e) else finish() }
            }
        } else row(R.drawable.ic_logout, "leave server", "you can join again with an invite.", danger = true) {
            confirm("leave ${s.name}?", "you can join again with an invite.", "leave", true) { Net.call("server_leave", "id" to id) { _, e -> if (e != null) toast(e) else finish() } }
        }
    }

    private fun pickIcon() {
        try { startActivityForResult(Intent.createChooser(Intent(Intent.ACTION_GET_CONTENT).setType("image/*").addCategory(Intent.CATEGORY_OPENABLE), "server icon"), 31) }
        catch (e: Exception) { toast("no app found to pick a picture") }
    }

    @Deprecated("framework callback")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data ?: return
        if (requestCode == 31 && resultCode == RESULT_OK) {
            val b64 = Images.encode(this, uri, 256, 110_000)
            if (b64 == null) toast("couldn't use that picture") else update("icon" to b64)
        }
    }

    companion object {
        /** Rename, set a topic or delete a channel (owners only). */
        fun channelMenu(a: BaseActivity, s: Server, ch: Channel) {
            if (s.owner != State.myName) return
            val items = if (ch.isVoice) arrayOf("rename", "delete") else arrayOf("rename", "set topic", "delete")
            a.dialog().setTitle(if (ch.isVoice) ch.name else "#${ch.name}").setItems(items) { _, i ->
                when (items[i]) {
                    "rename" -> a.prompt("rename channel", "name", ch.name) { n -> if (n.isNotBlank()) Net.call("channel_update", "id" to s.id, "cid" to ch.id, "name" to n) { _, e -> if (e != null) a.toast(e) } }
                    "set topic" -> a.prompt("channel topic", "what's this channel for?", ch.topic) { t -> Net.call("channel_update", "id" to s.id, "cid" to ch.id, "topic" to t) { _, e -> if (e != null) a.toast(e) } }
                    "delete" -> a.confirm("delete ${ch.name}?", "every message in it goes too. this can't be undone.", "delete", true) {
                        Net.call("channel_delete", "id" to s.id, "cid" to ch.id) { _, e -> if (e != null) a.toast(e) }
                    }
                }
            }.show()
        }
    }
}

/** Edit your display name, bio, colour and picture. */
class EditProfileActivity : BaseActivity() {
    private var avatar: String? = null
    private var color = "#F2C400"
    private lateinit var preview: AvatarView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (prefs.token == null) return
        val me = State.me ?: run { finish(); return }
        avatar = me.avatar; color = me.color
        val root = vertical().apply { setBackgroundColor(Palette.BLACK) }
        val save = label("save", 15f, Fonts.bold(this), Palette.ACCENT).apply { setPadding(dp(12), dp(8), dp(12), dp(8)); isClickable = true }
        root.addView(topBar("edit profile", save), lp())
        val body = vertical().apply { setPadding(dp(16), dp(8), dp(16), dp(30)) }
        root.addView(ScrollView(this).apply { addView(body) }, lp(MATCH, 0, 1f))
        setContentView(root)

        val picRow = horizontal()
        preview = AvatarView(this).apply { user = me }
        picRow.addView(preview, lp(dp(84), dp(84)))
        val pb = vertical()
        pb.addView(secondaryButton("change picture").apply { setPadding(dp(14), dp(9), dp(14), dp(9)); setOnClickListener { pick() } }, lp(WRAP, WRAP))
        pb.addView(linkText("remove picture").apply { gravity = Gravity.START; setPadding(dp(2), dp(10), dp(2), 0); setOnClickListener { avatar = null; redraw(me) } }, lp(WRAP, WRAP))
        picRow.addView(pb, lp(0, WRAP, 1f).margins(l = dp(16)))
        body.addView(picRow, lp().margins(t = dp(10)))

        body.addView(label("display name", 13f, Fonts.bold(this)), lp().margins(t = dp(20), b = dp(6)))
        val name = field("display name").apply { setText(me.name) }
        body.addView(name, lp())
        body.addView(label("about me", 13f, Fonts.bold(this)), lp().margins(t = dp(16), b = dp(6)))
        val bio = field("say something about yourself", multiline = true).apply { setText(me.bio) }
        body.addView(bio, lp())
        val count = label("${me.bio.length}/190", 11f, Fonts.mono(this), Palette.TEXT_MUTED).apply { gravity = Gravity.END }
        body.addView(count, lp().margins(t = dp(4)))
        bio.onChange { count.text = "${it.length}/190"; count.setTextColor(if (it.length > 190) Palette.RED else Palette.TEXT_MUTED) }
        body.addView(label("profile colour", 13f, Fonts.bold(this)), lp().margins(t = dp(16)))
        body.addView(label("used for your profile bar and the back of your profile.", 12f, Fonts.regular(this), Palette.TEXT_MUTED), lp().margins(t = dp(2)))
        body.addView(swatches(color) { color = it; redraw(me) }, lp())
        name.onChange { redraw(me.copy(name = it.ifBlank { me.u })) }

        save.setOnClickListener {
            if (bio.text.length > 190) { toast("your bio is too long"); return@setOnClickListener }
            save.isEnabled = false; save.alpha = 0.5f
            Net.call("profile", "name" to name.text.toString(), "bio" to bio.text.toString(), "color" to color, "avatar" to avatar) { d, err ->
                save.isEnabled = true; save.alpha = 1f
                if (d == null) toast(err ?: "couldn't save") else { State.applyMe(d.getJSONObject("me")); toast("profile saved"); finish() }
            }
        }
    }

    private fun redraw(base: User) { preview.user = base.copy(avatar = avatar, color = color) }

    private fun pick() {
        try { startActivityForResult(Intent.createChooser(Intent(Intent.ACTION_GET_CONTENT).setType("image/*").addCategory(Intent.CATEGORY_OPENABLE), "profile picture"), 51) }
        catch (e: Exception) { toast("no app found to pick a picture") }
    }

    @Deprecated("framework callback")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data ?: return
        if (requestCode == 51 && resultCode == RESULT_OK) {
            val b64 = Images.encode(this, uri, 320, 110_000)
            if (b64 == null) toast("couldn't use that picture") else { avatar = b64; State.me?.let { redraw(it) } }
        }
    }
}
