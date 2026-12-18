package app.turnip

import android.content.Intent
import android.net.Uri
import android.view.Gravity
import android.widget.TextView
import org.json.JSONObject

/** Compares version names like 0.6.0 and 0.10.2. */
object Versions {
    private fun parts(v: String) = v.trim().removePrefix("v").split('.', '-').map { it.toIntOrNull() ?: 0 }

    fun newer(a: String, b: String): Boolean {
        val x = parts(a); val y = parts(b)
        for (i in 0 until maxOf(x.size, y.size)) {
            val p = x.getOrElse(i) { 0 }; val q = y.getOrElse(i) { 0 }
            if (p != q) return p > q
        }
        return false
    }
}

/** The "a newer turnip is out" card the owner can publish. */
object Updates {
    fun card(a: BaseActivity, u: JSONObject) {
        val v = u.optString("version")
        val notes = u.optString("notes").ifBlank { "a newer turnip is ready." }
        val url = u.optString("url")
        Popup.card(a, "turnip $v is out", "you have ${BuildConfig.VERSION_NAME}.\n\n$notes", badge = R.drawable.ic_new_releases,
            button = if (url.startsWith("https://")) "get it" else "got it",
            onButton = { if (url.startsWith("https://")) open(a, url) }, second = "not now")
    }

    fun open(a: BaseActivity, url: String) {
        try { a.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } catch (e: Exception) { a.toast("no app here can open links") }
    }

    /** Settings > about: looks for the newest notice the server knows. */
    fun check(a: BaseActivity) {
        val u = State.update
        val v = u?.optString("version").orEmpty()
        if (u != null && v.isNotEmpty() && Versions.newer(v, BuildConfig.VERSION_NAME)) card(a, u)
        else a.toast("you have the newest turnip (${BuildConfig.VERSION_NAME})")
    }
}

/** Reporting a message, a person or a server to the turnip owner. */
object Reports {
    val REASONS = listOf(
        "spam" to "spam or ads",
        "harassment" to "bullying or harassment",
        "hate" to "hate or slurs",
        "nsfw" to "sexual or adult content",
        "violence" to "violence or threats",
        "self_harm" to "someone may hurt themselves",
        "scam" to "a scam or fake link",
        "impersonation" to "pretending to be someone",
        "underage" to "someone under 13",
        "other" to "something else",
    )

    fun label(reason: String) = REASONS.firstOrNull { it.first == reason }?.second ?: reason

    /** [target] holds kind and the ids the server needs (conv and id, u, or sid). */
    fun open(a: BaseActivity, what: String, target: JSONObject) {
        val box = a.vertical().apply { setPadding(a.dp(16), a.dp(16), a.dp(16), a.dp(16)) }
        box.addView(a.label("report $what", 18f, Fonts.bold(a)), lp())
        box.addView(a.label("only the turnip owner sees reports. the person you report isn't told who sent it.", 13f, Fonts.regular(a), Palette.TEXT_MUTED), lp().margins(t = a.dp(4), b = a.dp(12)))
        var reason = ""
        val rows = a.vertical()
        fun paint() {
            for (i in 0 until rows.childCount) {
                val r = rows.getChildAt(i) as TextView; val on = r.tag == reason
                r.background = a.pressable(rounded(if (on) colorWithAlpha(Palette.ACCENT, 46) else Palette.FIELD, a.dp(12).toFloat(), if (on) Palette.ACCENT else 0, if (on) a.dp(1) else 0))
            }
        }
        for ((id, text) in REASONS) rows.addView(a.label(text, 14.5f, Fonts.regular(a)).apply {
            tag = id; setPadding(a.dp(14), a.dp(11), a.dp(14), a.dp(11)); isClickable = true
            setOnClickListener { reason = id; paint() }
        }, lp().margins(b = a.dp(5)))
        paint()
        box.addView(rows, lp())
        val note = a.field("anything else the owner should know (optional)", multiline = true)
        box.addView(note, lp().margins(t = a.dp(8), b = a.dp(12)))
        var d: android.app.Dialog? = null
        box.addView(a.dangerButton("send report").apply {
            setOnClickListener {
                if (reason.isEmpty()) { a.toast("pick what's wrong first"); return@setOnClickListener }
                val p = JSONObject(target.toString()).put("reason", reason).put("note", note.text.toString().trim())
                Net.call("report", p) { r, err ->
                    if (r == null) { a.toast(err ?: "couldn't send the report"); return@call }
                    d?.dismiss()
                    Popup.say(if (r.optBoolean("already")) "you already reported this. the owner will look at it." else "thanks. the owner will look at it.", Popup.Kind.OK)
                }
            }
        }, lp())
        d = Sheets.sheet(a, android.widget.ScrollView(a).apply { addView(box) })
    }
}

/** The community guidelines and the one-time welcome tour. */
object Guide {
    const val GUIDELINES = """turnip is for hanging out with friends and communities. Keep it a place people want to come back to.

• Be kind. No bullying, harassment, threats or slurs.
• No sexual content with minors, ever. Adult content stays out of public servers.
• No scams, fake links, or pretending to be someone else.
• No spam. Don't flood chats or send ads nobody asked for.
• Don't share someone's private info or pictures without asking.
• You need to be 13 or older to use turnip.
• If someone may hurt themselves, report it, and if they're in danger right now, call your local emergency number.

Server owners and moderators set their own rules on top of these. The turnip owner can remove messages, servers and accounts that break them. Long-press any message, or open someone's profile, to report it."""

    fun guidelines(a: BaseActivity) {
        Popup.card(a, "community guidelines", GUIDELINES, badge = R.drawable.ic_menu_book)
    }

    private val TOUR = listOf(
        Triple(R.drawable.ic_waving_hand, "welcome to turnip", "a place for your friends and your communities. here's a quick look around."),
        Triple(R.drawable.ic_add_reaction, "react and pin", "long-press any message to react, reply, forward, pin it or report it. tap a reaction to add yours."),
        Triple(R.drawable.ic_poll, "polls", "tap + in a chat to send a picture, a video, a voice message or a file, or make a poll."),
        Triple(R.drawable.ic_search, "find anything", "search a chat for words or for someone's messages, even old ones. the pin button shows what's pinned."),
        Triple(R.drawable.ic_settings, "make it yours", "settings has themes, your profile and banner, quick reactions and lots more."),
    )

    /** Shows the tour once, the first time someone signs in on this phone. */
    fun tourOnce(a: BaseActivity) {
        if (a.prefs.seenTour) return
        a.prefs.seenTour = true
        step(a, 0)
    }

    fun step(a: BaseActivity, i: Int) {
        val (icon, title, text) = TOUR[i]
        val last = i == TOUR.size - 1
        Popup.card(a, title, text, badge = icon, button = if (last) "let's go" else "next (${i + 1} of ${TOUR.size})",
            onButton = { if (!last) step(a, i + 1) else Unit }, second = if (last) null else "skip")
    }
}

@Suppress("unused") private val keepGravity = Gravity.CENTER
