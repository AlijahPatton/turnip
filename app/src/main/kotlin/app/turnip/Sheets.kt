package app.turnip

import android.app.Dialog
import android.content.Intent
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Pop-up sheets: someone's profile (page 7 of the design) and your status. */
object Sheets {
    private fun sheet(a: BaseActivity, content: View): Dialog {
        val d = Dialog(a)
        d.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        val scroll = ScrollView(a).apply { addView(content) }
        d.setContentView(scroll)
        d.window?.apply {
            setBackgroundDrawable(ColorDrawable(0))
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            setGravity(Gravity.BOTTOM)
        }
        d.show()
        return d
    }

    fun profile(a: BaseActivity, username: String) {
        val u = State.user(username)
        val me = username == State.myName
        val c = parseColor(u.color)
        val box = a.vertical().apply {
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(Palette.BLACK, Palette.BLACK, shade(c, 0.55f), c)).apply {
                cornerRadii = floatArrayOf(a.dp(22f).toFloat(), a.dp(22f).toFloat(), a.dp(22f).toFloat(), a.dp(22f).toFloat(), 0f, 0f, 0f, 0f)
            }
            setPadding(a.dp(20), a.dp(18), a.dp(20), a.dp(26))
        }
        lateinit var d: Dialog
        val top = a.horizontal()
        top.addView(AvatarView(a).apply { user = u; showStatus = true; overrideStatus = if (me) State.statusPref else null }, lp(a.dp(76), a.dp(76)))
        top.addView(View(a), lp(0, 1, 1f))
        if (me) top.addIcon(a.iconButton(R.drawable.ic_edit, "edit profile") { d.dismiss(); a.startActivity(Intent(a, EditProfileActivity::class.java)) })
        box.addView(top, lp())
        val nameRow = a.horizontal()
        nameRow.addView(a.label(u.name, 22f, Fonts.bold(a)), lp(WRAP, WRAP))
        nameRow.addView(View(a).apply { background = oval(if (Palette.colorMode) Palette.TURNIP_PURPLE else Palette.status(if (me) State.statusPref else u.status)) }, lp(a.dp(10), a.dp(10)).margins(l = a.dp(8)))
        box.addView(nameRow, lp().margins(t = a.dp(10)))
        box.addView(a.label("@${u.u}", 14f, Fonts.mono(a), Palette.TEXT_DIM), lp().margins(t = a.dp(2)))

        val badges = a.horizontal()
        fun badge(res: Int, text: String) {
            val b = a.horizontal().apply { setPadding(a.dp(8), a.dp(4), a.dp(10), a.dp(4)); background = rounded(colorWithAlpha(Palette.BLACK, 140), a.dp(12).toFloat()) }
            b.addIcon(a.icon(res, Palette.WHITE, 14, 18), 18)
            b.addView(a.label(text, 12f, Fonts.bold(a)), lp(WRAP, WRAP).margins(l = a.dp(4)))
            badges.addView(b, lp(WRAP, WRAP).margins(r = a.dp(6)))
        }
        if (u.bot) badge(R.drawable.ic_bolt, "turnip bot")
        if (u.since > 0) badge(R.drawable.ic_schedule, "since " + SimpleDateFormat("MMM yyyy", Locale.getDefault()).format(Date(u.since)))
        if (State.rel[u.u] == "friend") badge(R.drawable.ic_group, "friend")
        if (badges.childCount > 0) box.addView(badges, lp().margins(t = a.dp(10)))

        val bioCard = a.vertical().apply { background = rounded(colorWithAlpha(Palette.BLACK, 150), a.dp(12).toFloat()); setPadding(a.dp(14), a.dp(12), a.dp(14), a.dp(12)) }
        bioCard.addView(a.label("about me", 12f, Fonts.bold(a), Palette.TEXT_DIM), lp())
        bioCard.addView(a.label(u.bio.ifBlank { if (me) "you haven't written anything yet. tap the pencil to add a bio." else "nothing here yet." }, 14f, Fonts.regular(a)).apply { setLineSpacing(0f, 1.2f) }, lp().margins(t = a.dp(4)))
        box.addView(bioCard, lp().margins(t = a.dp(12)))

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
            box.addView(acts, lp().margins(t = a.dp(16)))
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
            }
            box.addView(more, lp())
        }
        d = sheet(a, box)
        if (!State.users.containsKey(username)) Net.call("user", "u" to username) { r, _ -> if (r != null) { State.users[username] = User.from(r.getJSONObject("user")) } }
    }

    fun status(a: BaseActivity) {
        val box = a.vertical().apply {
            background = rounded(Palette.PANEL, a.dp(22).toFloat())
            setPadding(a.dp(12), a.dp(16), a.dp(12), a.dp(20))
        }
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
        row(R.drawable.ic_edit, "edit profile") { a.startActivity(Intent(a, EditProfileActivity::class.java)) }
        row(R.drawable.ic_settings, "settings") { a.startActivity(Intent(a, SettingsActivity::class.java)) }
        d = sheet(a, box)
    }

    /** Lists a server's members, online first. */
    fun members(a: BaseActivity, s: Server) {
        val box = a.vertical().apply { background = rounded(Palette.PANEL, a.dp(22).toFloat()); setPadding(a.dp(12), a.dp(16), a.dp(12), a.dp(20)) }
        lateinit var d: Dialog
        box.addView(a.label("members · ${s.members.size}", 16f, Fonts.bold(a)), lp().margins(l = a.dp(8), b = a.dp(8)))
        val sorted = s.members.sortedWith(compareBy({ it.status == "offline" }, { State.user(it.u).name.lowercase() }))
        for (m in sorted) {
            val u = State.user(m.u).copy(status = m.status)
            val r = a.horizontal().apply { setPadding(a.dp(8), a.dp(6), a.dp(8), a.dp(6)); background = a.pressable(rounded(0, a.dp(10).toFloat())); isClickable = true; setOnClickListener { d.dismiss(); profile(a, u.u) } }
            r.addView(AvatarView(a).apply { user = u; showStatus = true }, lp(a.dp(36), a.dp(36)))
            val t = a.vertical()
            t.addView(a.label(u.name, 14f, Fonts.bold(a), if (u.online) Palette.WHITE else Palette.TEXT_MUTED), lp())
            if (m.u == s.owner) t.addView(a.label("owner", 11f, Fonts.mono(a), Palette.ACCENT), lp())
            r.addView(t, lp(0, WRAP, 1f).margins(l = a.dp(10)))
            box.addView(r, lp())
        }
        d = sheet(a, box)
    }
}

