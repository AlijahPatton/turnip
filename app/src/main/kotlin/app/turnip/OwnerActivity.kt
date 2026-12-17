package app.turnip

import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import org.json.JSONObject

/**
 * Tools for the turnip owner account only. The screen is hidden from everyone else,
 * and the server refuses every one of these requests unless they come from the owner.
 */
class OwnerActivity : BaseActivity() {
    private lateinit var body: LinearLayout
    private lateinit var results: LinearLayout
    private var query = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (prefs.token == null) return
        if (State.me?.isOwner != true) { toast("only the turnip owner can open this"); finish(); return }
        val root = vertical().apply { setBackgroundColor(Palette.BLACK) }
        root.addView(topBar("owner tools"), lp())
        body = vertical().apply { setPadding(dp(14), dp(4), dp(14), dp(36)) }
        root.addView(ScrollView(this).apply { addView(body) }, lp(MATCH, 0, 1f))
        setContentView(root)
        build()
    }

    private fun header(t: String) = body.addView(label(t, 12f, Fonts.bold(this), Palette.TEXT_MUTED), lp().margins(l = dp(4), t = dp(22), b = dp(6)))
    private fun panel(): LinearLayout = vertical().apply { background = rounded(Palette.PANEL, dp(14).toFloat()); setPadding(dp(14), dp(12), dp(14), dp(12)) }

    private fun row(res: Int, title: String, sub: String?, color: Int = Palette.WHITE, f: () -> Unit): View {
        val r = horizontal().apply { setPadding(dp(4), dp(10), dp(4), dp(10)); background = pressable(rounded(0, dp(10).toFloat())); isClickable = true; setOnClickListener { f() } }
        r.addIcon(icon(res, color, 20, 26), 26, r = dp(12))
        val t = vertical()
        t.addView(label(title, 15f, Fonts.bold(this), color), lp())
        if (!sub.isNullOrEmpty()) t.addView(label(sub, 12.5f, Fonts.regular(this), Palette.TEXT_MUTED), lp().margins(t = dp(2)))
        r.addView(t, lp(0, WRAP, 1f))
        r.addIcon(icon(R.drawable.ic_chevron_right, Palette.TEXT_MUTED, 20, 24), 24)
        return r
    }

    private fun build() {
        body.removeAllViews()
        val hero = horizontal().apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(14), dp(14), dp(14), dp(14)); background = rounded(colorWithAlpha(Palette.YELLOW, 40), dp(16).toFloat(), colorWithAlpha(Palette.YELLOW, 120), dp(1)) }
        hero.addIcon(icon(R.drawable.ic_crown, Palette.YELLOW, 26, 34), 34, r = dp(12))
        val ht = vertical()
        ht.addView(label("you're the turnip owner", 16f, Fonts.bold(this)), lp())
        ht.addView(label("nobody else can sign up as @alijahpatton, and the server only takes these actions from this account.", 12.5f, Fonts.regular(this), Palette.TEXT_DIM).apply { setLineSpacing(0f, 1.15f) }, lp().margins(t = dp(2)))
        hero.addView(ht, lp(0, WRAP, 1f))
        body.addView(hero, lp().margins(t = dp(10)))

        header("turnip right now")
        val stats = horizontal()
        body.addView(stats, lp())
        Net.call("owner_stats") { d, err ->
            if (d == null) { toast(err ?: "couldn't load stats"); return@call }
            stats.removeAllViews()
            for ((n, w) in listOf(d.optInt("users") to "people", d.optInt("servers") to "servers", d.optInt("online") to "online", d.optInt("publicServers") to "on explore")) {
                val c = vertical().apply { gravity = Gravity.CENTER_HORIZONTAL; setPadding(dp(4), dp(12), dp(4), dp(12)); background = rounded(Palette.PANEL, dp(14).toFloat()) }
                c.addView(label(n.toString(), 20f, Fonts.bold(this)), lp(WRAP, WRAP))
                c.addView(label(w, 11.5f, Fonts.regular(this), Palette.TEXT_MUTED), lp(WRAP, WRAP))
                stats.addView(c, lp(0, WRAP, 1f).margins(l = dp(3), r = dp(3)))
            }
            Motion.stagger(stats, 40)
            announceBox(d.optJSONObject("announce"))
        }

        header("announcement")
        body.addView(vertical().apply { tag = "announce" }, lp())

        header("find people and servers")
        val search = field("username or server name")
        search.onChange { q -> query = q.trim(); body.removeCallbacks(runSearch); if (query.length >= 2) body.postDelayed(runSearch, 350) else results.removeAllViews() }
        body.addView(search, lp())
        results = vertical()
        body.addView(results, lp().margins(t = dp(8)))
        body.addView(label("suspending someone signs them out everywhere and stops them signing in. badges show on their profile. taking a server off explore also makes it private.", 12f, Fonts.regular(this), Palette.TEXT_MUTED).apply { setLineSpacing(0f, 1.2f) }, lp().margins(l = dp(4), t = dp(14)))
    }

    private fun announceBox(cur: JSONObject?) {
        val box = body.findViewWithTag<LinearLayout>("announce") ?: return
        box.removeAllViews()
        val p = panel()
        if (cur != null) {
            p.addView(label(cur.optString("title"), 15f, Fonts.bold(this)), lp())
            p.addView(label(cur.optString("text"), 13f, Fonts.regular(this), Palette.TEXT_DIM).apply { setLineSpacing(0f, 1.15f) }, lp().margins(t = dp(4)))
            p.addView(label("sent ${Time.ago(cur.optLong("ts"))}", 11.5f, Fonts.mono(this), Palette.TEXT_MUTED), lp().margins(t = dp(6)))
        } else p.addView(label("no announcement showing. one pops up once for everyone when they open turnip.", 13f, Fonts.regular(this), Palette.TEXT_DIM), lp())
        val btns = horizontal()
        btns.addView(primaryButton(if (cur == null) "write one" else "replace").apply { setOnClickListener { writeAnnounce() } }, lp(0, WRAP, 1f).margins(r = dp(if (cur != null) 6 else 0)))
        if (cur != null) btns.addView(secondaryButton("take down").apply {
            setOnClickListener { Net.call("owner_announce", "clear" to true) { _, e -> if (e != null) toast(e) else { toast("announcement taken down"); announceBox(null) } } }
        }, lp(0, WRAP, 1f).margins(l = dp(6)))
        p.addView(btns, lp().margins(t = dp(12)))
        box.addView(p, lp())
    }

    private fun writeAnnounce() {
        prompt("announcement title", "what's new", message = "everyone sees this once, in a turnip pop-up.", ok = "next") { title ->
            if (title.isBlank()) return@prompt
            prompt("announcement text", "tell everyone what changed", ok = "send to everyone") { text ->
                if (text.isBlank()) return@prompt
                confirm("send to everyone?", "\"${title.trim()}\" will pop up for every turnip account.", "send") {
                    Net.call("owner_announce", "title" to title.trim(), "text" to text.trim()) { d, e ->
                        if (e != null) toast(e) else { toast("announcement sent"); announceBox(d?.optJSONObject("announce")) }
                    }
                }
            }
        }
    }

    private val runSearch = Runnable { search() }

    private fun search() {
        val q = query
        Net.call("owner_find", "q" to q) { d, err ->
            if (q != query) return@call
            results.removeAllViews()
            if (d == null) { toast(err ?: "search failed"); return@call }
            val us = d.optJSONArray("users"); val ss = d.optJSONArray("servers")
            if ((us?.length() ?: 0) == 0 && (ss?.length() ?: 0) == 0) { results.addView(label("nothing matches \"$q\"", 13f, Fonts.regular(this), Palette.TEXT_MUTED), lp().margins(l = dp(4))); return@call }
            if (us != null && us.length() > 0) {
                val p = panel()
                p.addView(label("people", 12f, Fonts.bold(this), Palette.TEXT_MUTED), lp())
                for (i in 0 until us.length()) {
                    val u = User.from(us.getJSONObject(i))
                    val sub = buildList { add("@${u.u}"); if (u.suspended) add("suspended"); addAll(u.badges.mapNotNull { Badges.info(it)?.second }) }.joinToString(" · ")
                    p.addView(row(if (u.suspended) R.drawable.ic_block else R.drawable.ic_person, u.name, sub, if (u.suspended) Palette.RED else Palette.WHITE) { userMenu(u) }, lp())
                }
                results.addView(p, lp())
            }
            if (ss != null && ss.length() > 0) {
                val p = panel()
                p.addView(label("servers", 12f, Fonts.bold(this), Palette.TEXT_MUTED), lp())
                for (i in 0 until ss.length()) {
                    val s = ss.getJSONObject(i)
                    val bits = buildList { add("${s.optInt("count")} members"); add("owner @${s.optString("owner")}"); if (s.optBoolean("isPublic")) add("on explore"); if (s.optBoolean("unlisted")) add("kept off explore") }
                    p.addView(row(R.drawable.ic_forum, s.optString("name"), bits.joinToString(" · ")) { serverMenu(s) }, lp())
                }
                results.addView(p, lp().margins(t = dp(10)))
            }
            Motion.stagger(results, 30)
        }
    }

    private fun userMenu(u: User) {
        if (u.isOwner) { Sheets.profile(this, u.u); return }
        val opts = mutableListOf("view profile", if (u.suspended) "lift suspension" else "suspend account", "give or take a badge")
        dialog().setTitle("@${u.u}").setItems(opts.toTypedArray()) { _, i ->
            when (i) {
                0 -> Sheets.profile(this, u.u)
                1 -> if (u.suspended) Net.call("owner_suspend", "u" to u.u, "on" to false) { _, e -> if (e != null) toast(e) else { toast("@${u.u} can sign in again"); search() } }
                     else confirm("suspend @${u.u}?", "they're signed out everywhere and can't sign in until you lift it.", "suspend", danger = true) {
                        Net.call("owner_suspend", "u" to u.u, "on" to true) { _, e -> if (e != null) toast(e) else { toast("@${u.u} suspended"); search() } }
                     }
                2 -> badgeMenu(u)
            }
        }.show()
    }

    private fun badgeMenu(u: User) {
        val all = listOf("staff", "supporter", "bug_hunter", "artist", "tester")
        val names = all.map { Badges.info(it)?.second ?: it }.toTypedArray()
        val on = BooleanArray(all.size) { all[it] in u.badges }
        dialog().setTitle("badges for @${u.u}").setMultiChoiceItems(names, on) { _, i, c -> on[i] = c }
            .setPositiveButton("save") { _, _ ->
                var left = 0
                for ((i, b) in all.withIndex()) {
                    if (on[i] == (b in u.badges)) continue
                    left++
                    Net.call("owner_badge", "u" to u.u, "badge" to b, "on" to on[i]) { _, e ->
                        if (e != null) toast(e)
                        if (--left == 0) { toast("badges saved"); search() }
                    }
                }
            }.setNegativeButton("cancel", null).show()
    }

    private fun serverMenu(s: JSONObject) {
        val id = s.optString("id"); val name = s.optString("name")
        val unlisted = s.optBoolean("unlisted")
        dialog().setTitle(name).setItems(arrayOf(if (unlisted) "allow on explore again" else "take off explore", "delete server")) { _, i ->
            when (i) {
                0 -> Net.call("owner_unlist", "id" to id, "on" to !unlisted) { _, e -> if (e != null) toast(e) else { toast(if (unlisted) "$name can go on explore again" else "$name taken off explore"); search() } }
                1 -> confirm("delete $name?", "this deletes the server, its channels and messages for everyone. it can't be undone.", "delete", danger = true) {
                    Net.call("owner_delete_server", "id" to id) { _, e -> if (e != null) toast(e) else { toast("$name deleted"); search() } }
                }
            }
        }.show()
    }
}
