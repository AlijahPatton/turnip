package app.turnip

import org.json.JSONObject
import android.app.Dialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Pop-up sheets: someone's profile (page 7 of the design), your status, and a server's members. */
object Sheets {
    fun sheet(a: BaseActivity, content: View): Dialog {
        val d = Dialog(a)
        d.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        // Every pop-up gets the same panel. Sheets that draw their own (a profile's colors, status, members) keep theirs.
        val body: View = if (content.background != null) content else a.vertical().apply {
            background = rounded(Palette.PANEL, a.dp(22).toFloat())
            setPadding(a.dp(4), a.dp(10), a.dp(4), a.dp(12))
            addView(handle(a), lp(a.dp(40), a.dp(5)).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = a.dp(6) })
            addView(content, lp())
        }
        val scroll = ScrollView(a).apply { addView(body); isVerticalScrollBarEnabled = false }
        d.setContentView(scroll)
        d.window?.apply {
            setBackgroundDrawable(ColorDrawable(0))
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            setGravity(Gravity.BOTTOM)
            setWindowAnimations(Motion.sheetStyle(a))
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND); setDimAmount(0.55f)
        }
        d.show()
        return d
    }

    /** The grab handle on top of a sheet. */
    private fun handle(a: BaseActivity) = View(a).apply { background = rounded(colorWithAlpha(Palette.WHITE, 90), a.dp(3).toFloat()) }

    /**
     * Someone's profile: their banner, picture, badges, pronouns, bio and (inside a server) their roles.
     * Profiles are turnip grey until their owner customizes them.
     */
    fun profile(a: BaseActivity, username: String, server: Server? = null) {
        val u = State.user(username)
        val me = username == State.myName
        val c = Looks.colors(u.theme)
        val radius = a.dp(22).toFloat()
        val box = a.vertical().apply {
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(shade(c[0], 0.42f), shade(c[1], 0.55f), Palette.BLACK)).apply {
                cornerRadii = floatArrayOf(radius, radius, radius, radius, 0f, 0f, 0f, 0f)
            }
        }
        lateinit var d: Dialog

        // banner with the picture overlapping its bottom edge
        val head = FrameLayout(a)
        head.addView(BannerView(a).apply { set(u.theme, u.pattern, u.banner, u.u, u.anim); radiusTop = radius }, flp(MATCH, a.dp(118)))
        head.addView(handle(a), flp(a.dp(40), a.dp(5), Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = a.dp(8) })
        val ring = FrameLayout(a).apply { background = oval(shade(c[0], 0.42f)); setPadding(a.dp(5), a.dp(5), a.dp(5), a.dp(5)) }
        ring.addView(AvatarView(a).apply { user = u; showStatus = true; overrideStatus = if (me) State.statusPref else null }, flp(MATCH, MATCH))
        head.addView(ring, flp(a.dp(92), a.dp(92), Gravity.TOP or Gravity.START).apply { leftMargin = a.dp(16); topMargin = a.dp(70) })
        if (me) {
            val b = a.iconButton(R.drawable.ic_brush, "customize profile") { d.dismiss(); a.startActivity(Intent(a, EditProfileActivity::class.java)) }
            b.background = a.pressable(oval(colorWithAlpha(Palette.BLACK, 140)))
            head.addView(b, flp(a.dp(40), a.dp(40), Gravity.TOP or Gravity.END).apply { topMargin = a.dp(124); rightMargin = a.dp(12) })
        }
        box.addView(head, lp(MATCH, a.dp(168)))

        val body = a.vertical().apply { setPadding(a.dp(18), a.dp(6), a.dp(18), a.dp(26)) }
        box.addView(body, lp())
        val nameRow = a.horizontal()
        nameRow.addView(a.label(u.name, 22f, Fonts.bold(a)).apply { setSingleLine(); ellipsize = android.text.TextUtils.TruncateAt.END }, lp(WRAP, WRAP))
        if (u.isOwner) nameRow.addIcon(a.icon(R.drawable.ic_crown, Palette.YELLOW, 18, 26, "turnip owner"), 26, l = a.dp(4))
        if (u.bot) nameRow.addView(a.label("BOT", 10f, Fonts.monoBold(a), Palette.ON_ACCENT).apply { setPadding(a.dp(5), a.dp(2), a.dp(5), a.dp(2)); background = rounded(Palette.ACCENT, a.dp(4).toFloat()) }, lp(WRAP, WRAP).margins(l = a.dp(6)))
        body.addView(nameRow, lp())
        val handleLine = "@${u.u}" + if (u.pronouns.isNotBlank()) "  ·  ${u.pronouns}" else ""
        body.addView(a.label(handleLine, 13.5f, Fonts.mono(a), Palette.TEXT_DIM), lp().margins(t = a.dp(3)))
        if (u.suspended) body.addView(a.label("this account is suspended", 12.5f, Fonts.bold(a), Palette.RED), lp().margins(t = a.dp(4)))

        // badges
        if (a.prefs.showBadges) {
            val badges = a.horizontal()
            for (b in u.badges) Badges.info(b)?.let { (res, text) -> badges.addView(a.badgeChip(res, text, Badges.color(b)), lp(WRAP, WRAP).margins(r = a.dp(6))) }
            if (State.rel[u.u] == "friend") badges.addView(a.badgeChip(R.drawable.ic_group, "friend"), lp(WRAP, WRAP).margins(r = a.dp(6)))
            if (badges.childCount > 0) body.addView(HorizontalScrollView(a).apply { isHorizontalScrollBarEnabled = false; addView(badges) }, lp().margins(t = a.dp(10)))
        }

        fun panel(title: String): LinearLayout = a.vertical().apply {
            background = rounded(colorWithAlpha(Palette.BLACK, 150), a.dp(14).toFloat()); setPadding(a.dp(14), a.dp(12), a.dp(14), a.dp(12))
            addView(a.label(title, 12f, Fonts.bold(a), Palette.TEXT_DIM), lp())
            body.addView(this, lp().margins(t = a.dp(10)))
        }
        val about = panel("about me")
        about.addView(a.label(u.bio.ifBlank { if (me) "you haven't written anything yet. tap the brush to customize your profile." else "nothing here yet." }, 14f, Fonts.regular(a)).apply { setLineSpacing(0f, 1.2f) }, lp().margins(t = a.dp(4)))
        if (u.since > 0) {
            val since = panel("turnip member since")
            since.addView(a.label(SimpleDateFormat("MMMM d, yyyy", Locale.getDefault()).format(Date(u.since)), 14f, Fonts.regular(a)), lp().margins(t = a.dp(4)))
        }

        // roles, when opened from inside a server
        val member = server?.member(u.u)
        if (server != null && member != null) {
            val mine = server.roles.filter { it.id in member.roles }
            val rp = panel(if (u.u == server.owner) "server owner" else "roles")
            val wrap = FlowLayout(a)
            if (u.u == server.owner) wrap.addView(roleChip(a, "owner", "#F2C400", R.drawable.ic_crown))
            for (r in mine) wrap.addView(roleChip(a, r.name, r.color, null))
            if (wrap.childCount == 0) wrap.addView(a.label("no roles", 13f, Fonts.regular(a), Palette.TEXT_MUTED))
            rp.addView(wrap, lp().margins(t = a.dp(6)))
            if (member.timeout > System.currentTimeMillis()) rp.addView(a.label("timed out for ${((member.timeout - System.currentTimeMillis()) / 60000) + 1} more minutes", 12.5f, Fonts.bold(a), Palette.IDLE), lp().margins(t = a.dp(6)))
        }

        if (!me) {
            val acts = a.horizontal()
            fun act(text: String, primary: Boolean, f: () -> Unit) {
                val b = if (primary) a.primaryButton(text) else a.secondaryButton(text)
                b.setOnClickListener { d.dismiss(); f() }
                acts.addView(b, lp(0, WRAP, 1f).margins(r = a.dp(4), l = a.dp(4)))
            }
            val rel = State.rel[u.u]
            act("message", true) { a.startActivity(ChatActivity.dmIntent(a, u.u)) }
            when (rel) {
                null -> act("add friend", false) { Net.call("friend_request", "username" to u.u) { d2, err -> a.toast(if (d2 == null) err ?: "couldn't send that" else "request sent") } }
                "in" -> act("accept", false) { Net.call("friend_accept", "username" to u.u) { _, err -> a.toast(err ?: "you're now friends") } }
                "out" -> act("cancel request", false) { Net.call("friend_remove", "username" to u.u) { _, err -> if (err != null) a.toast(err) } }
                else -> {}
            }
            body.addView(acts, lp().margins(t = a.dp(16)))
            val more = a.horizontal().apply { gravity = Gravity.CENTER }
            if (rel == "friend") more.addView(a.linkText("remove friend").apply {
                setOnClickListener { d.dismiss(); a.confirm("remove ${u.name}?", "you can add each other again later.", "remove", true) { Net.call("friend_remove", "username" to u.u) { _, err -> if (err != null) a.toast(err) } } }
            }, lp(WRAP, WRAP).margins(r = a.dp(12)))
            if (!u.bot) {
                val blocked = u.u in State.blocked
                more.addView(a.linkText(if (blocked) "unblock" else "block").apply {
                    setOnClickListener {
                        d.dismiss()
                        if (blocked) Net.call("unblock", "username" to u.u) { r, err -> if (r != null) State.blocked = r.getJSONArray("blocked").strings(); a.toast(err ?: "unblocked") }
                        else a.confirm("block ${u.name}?", "they can't message you or send you friend requests, and you won't be friends anymore.", "block", true) {
                            Net.call("block", "username" to u.u) { r, err -> if (r != null) State.blocked = r.getJSONArray("blocked").strings(); a.toast(err ?: "blocked") }
                        }
                    }
                }, lp(WRAP, WRAP))
                more.addView(a.linkText("report").apply {
                    setOnClickListener { d.dismiss(); Reports.open(a, u.name, JSONObject().put("kind", "user").put("u", u.u)) }
                }, lp(WRAP, WRAP).margins(l = a.dp(12)))
            }
            body.addView(more, lp())
        }
        if (a.prefs.devMode) body.addView(a.linkText("copy username").apply {
            setOnClickListener { (a.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("username", u.u)); a.toast("copied") }
        }, lp())
        d = sheet(a, box)
        Motion.stagger(body, 18)
        if (!State.users.containsKey(username)) Net.call("user", "u" to username) { r, _ -> if (r != null) { State.users[username] = User.from(r.getJSONObject("user")) } }
    }

    fun roleChip(a: BaseActivity, name: String, color: String, res: Int?): View {
        val chip = a.horizontal().apply { setPadding(a.dp(8), a.dp(4), a.dp(10), a.dp(4)); background = rounded(colorWithAlpha(Palette.WHITE, 22), a.dp(12).toFloat(), colorWithAlpha(parseColor(color, Palette.TEXT_MUTED), 160), a.dp(1)) }
        if (res != null) chip.addIcon(a.icon(res, parseColor(color, Palette.WHITE), 13, 16), 16)
        else chip.addView(View(a).apply { background = oval(parseColor(color, Palette.TEXT_MUTED)) }, lp(a.dp(9), a.dp(9)))
        chip.addView(a.label(name, 12.5f, Fonts.bold(a)), lp(WRAP, WRAP).margins(l = a.dp(5)))
        return chip
    }

    fun status(a: BaseActivity) {
        val box = a.vertical().apply {
            background = rounded(Palette.PANEL, a.dp(22).toFloat())
            setPadding(a.dp(12), a.dp(10), a.dp(12), a.dp(20))
        }
        box.addView(handle(a), lp(a.dp(40), a.dp(5)).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = a.dp(10) })
        lateinit var d: Dialog
        box.addView(a.label("set your status", 16f, Fonts.bold(a)), lp().margins(l = a.dp(8), b = a.dp(8)))
        val opts = listOf("online" to "online", "idle" to "idle", "dnd" to "do not disturb · mutes notifications", "invisible" to "invisible · you'll look offline")
        for ((k, label) in opts) {
            val r = a.horizontal().apply { setPadding(a.dp(10), a.dp(12), a.dp(10), a.dp(12)); background = a.pressable(rounded(if (State.statusPref == k) Palette.PANEL_HI else 0, a.dp(10).toFloat())); isClickable = true }
            r.addView(View(a).apply { background = oval(Palette.status(if (k == "invisible") "offline" else k)) }, lp(a.dp(12), a.dp(12)))
            r.addView(a.label(label, 14f, Fonts.regular(a)), lp(0, WRAP, 1f).margins(l = a.dp(12)))
            if (State.statusPref == k) r.addIcon(a.icon(R.drawable.ic_check, Palette.ACCENT, 20, 24), 24)
            r.setOnClickListener {
                d.dismiss()
                Net.call("set_status", "status" to k) { _, err -> if (err != null) a.toast(err) else { State.statusPref = k; State.fire("me") } }
            }
            box.addView(r, lp())
        }
        box.addView(View(a).apply { setBackgroundColor(Palette.DIVIDER) }, lp(MATCH, a.dp(1)).margins(t = a.dp(6), b = a.dp(6)))
        fun row(res: Int, text: String, f: () -> Unit) {
            val r = a.horizontal().apply { setPadding(a.dp(6), a.dp(8), a.dp(10), a.dp(8)); background = a.pressable(rounded(0, a.dp(10).toFloat())); isClickable = true; setOnClickListener { d.dismiss(); f() } }
            r.addIcon(a.icon(res, Palette.WHITE, 20, 28), 28)
            r.addView(a.label(text, 14f, Fonts.regular(a)), lp(0, WRAP, 1f).margins(l = a.dp(8)))
            box.addView(r, lp())
        }
        row(R.drawable.ic_person, "view my profile") { profile(a, State.myName) }
        row(R.drawable.ic_brush, "customize my profile") { a.startActivity(Intent(a, EditProfileActivity::class.java)) }
        row(R.drawable.ic_bookmark, "saved messages") { Saved.sheet(a) }
        if (State.me?.isOwner == true) row(R.drawable.ic_crown, "turnip owner tools") { a.startActivity(Intent(a, OwnerActivity::class.java)) }
        row(R.drawable.ic_settings, "settings") { a.startActivity(Intent(a, SettingsActivity::class.java)) }
        d = sheet(a, box)
    }

    /** Lists a server's members: roles that are shown apart first, then online, then offline. */
    fun members(a: BaseActivity, s: Server) {
        val box = a.vertical().apply { background = rounded(Palette.PANEL, a.dp(22).toFloat()); setPadding(a.dp(12), a.dp(10), a.dp(12), a.dp(20)) }
        box.addView(handle(a), lp(a.dp(40), a.dp(5)).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = a.dp(10) })
        lateinit var d: Dialog
        box.addView(a.label("members · ${s.members.size}", 16f, Fonts.bold(a)), lp().margins(l = a.dp(8), b = a.dp(4)))
        val groups = LinkedHashMap<String, MutableList<Member>>()
        for (r in s.roles.filter { it.hoist }) groups[r.name] = mutableListOf()
        groups["online"] = mutableListOf(); groups["offline"] = mutableListOf()
        for (m in s.members.sortedBy { State.user(it.u).name.lowercase() }) {
            val hoisted = if (m.status == "offline") null else s.roles.firstOrNull { it.hoist && it.id in m.roles }
            groups.getOrPut(hoisted?.name ?: if (m.status == "offline") "offline" else "online") { mutableListOf() }.add(m)
        }
        for ((g, list) in groups) {
            if (list.isEmpty()) continue
            box.addView(a.label("$g · ${list.size}", 12f, Fonts.bold(a), Palette.TEXT_MUTED), lp().margins(l = a.dp(8), t = a.dp(12), b = a.dp(2)))
            for (m in list) box.addView(memberRow(a, s, m) { d.dismiss(); profile(a, m.u, s) }, lp())
        }
        d = sheet(a, box)
    }

    /** One person in a server list: picture, name in their role colour, and crowns for owners. */
    fun memberRow(a: BaseActivity, s: Server, m: Member, onTap: () -> Unit): LinearLayout {
        val u = State.user(m.u).copy(status = m.status)
        val r = a.horizontal().apply { setPadding(a.dp(8), a.dp(6), a.dp(8), a.dp(6)); background = a.pressable(rounded(0, a.dp(10).toFloat())); isClickable = true; setOnClickListener { onTap() } }
        r.addView(AvatarView(a).apply { user = u; showStatus = true }, lp(a.dp(36), a.dp(36)))
        val t = a.vertical()
        val line = a.horizontal()
        val roleColor = if (a.prefs.roleColors) s.roleColor(m.u)?.let { parseColor(it, Palette.WHITE) } else null
        line.addView(a.label(u.name, 14f, Fonts.bold(a), if (!u.online) Palette.TEXT_MUTED else roleColor ?: Palette.WHITE).apply { setSingleLine(); ellipsize = android.text.TextUtils.TruncateAt.END }, lp(WRAP, WRAP))
        if (m.u == s.owner) line.addIcon(a.icon(R.drawable.ic_crown, Palette.YELLOW, 14, 20, "server owner"), 20, l = a.dp(4))
        if (u.isOwner && m.u != s.owner) line.addIcon(a.icon(R.drawable.ic_crown, Palette.TURNIP_PURPLE, 14, 20, "turnip owner"), 20, l = a.dp(4))
        t.addView(line, lp())
        val sub = when {
            m.timeout > System.currentTimeMillis() -> "timed out"
            else -> s.topRole(m.u)?.name ?: "@${u.u}"
        }
        t.addView(a.label(sub, 12f, Fonts.mono(a), Palette.TEXT_MUTED), lp())
        r.addView(t, lp(0, WRAP, 1f).margins(l = a.dp(10)))
        return r
    }
}

/** Lays children out in rows that wrap, like words. Used for role chips. */
class FlowLayout(ctx: Context) : ViewGroup(ctx) {
    private val gap = ctx.dp(6)
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val maxW = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
        var x = 0; var y = 0; var rowH = 0
        for (i in 0 until childCount) {
            val c = getChildAt(i); if (c.visibility == GONE) continue
            measureChild(c, MeasureSpec.makeMeasureSpec(maxW, MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            if (x > 0 && x + c.measuredWidth > maxW) { x = 0; y += rowH + gap; rowH = 0 }
            x += c.measuredWidth + gap; rowH = maxOf(rowH, c.measuredHeight)
        }
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), y + rowH + paddingTop + paddingBottom)
    }
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val maxW = r - l - paddingLeft - paddingRight
        var x = 0; var y = 0; var rowH = 0
        for (i in 0 until childCount) {
            val c = getChildAt(i); if (c.visibility == GONE) continue
            if (x > 0 && x + c.measuredWidth > maxW) { x = 0; y += rowH + gap; rowH = 0 }
            c.layout(paddingLeft + x, paddingTop + y, paddingLeft + x + c.measuredWidth, paddingTop + y + c.measuredHeight)
            x += c.measuredWidth + gap; rowH = maxOf(rowH, c.measuredHeight)
        }
    }
    override fun generateDefaultLayoutParams(): LayoutParams = LayoutParams(WRAP, WRAP)
}
