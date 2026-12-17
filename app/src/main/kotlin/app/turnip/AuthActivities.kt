package app.turnip

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.text.SpannableString
import android.text.Spanned
import android.text.TextPaint
import android.text.method.LinkMovementMethod
import android.text.style.ClickableSpan
import android.view.Gravity
import android.view.View
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.TextView

/** Shared by the auth screens: signs in with a token from the server and opens home or the next step. */
private fun BaseActivity.signedIn(d: org.json.JSONObject) {
    prefs.token = d.getString("token")
    State.applyMe(d.getJSONObject("me"))
    prefs.lastUser = State.myName
    Net.sync()
}

/** Page 1 of the design: wave background, wordmark, tagline, sign up / log in. */
class WelcomeActivity : BaseActivity() {
    override val needsAccount = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (prefs.token != null) { goHome(); return }

        val root = FrameLayout(this).apply { setBackgroundColor(Palette.BLACK) }
        root.addView(WaveView(this), flp(MATCH, dp(360), Gravity.CENTER))
        root.addView(TurnipMark(this), flp(dp(26), dp(30), Gravity.TOP or Gravity.START).apply { setMargins(dp(20), dp(18), 0, 0) })
        root.addView(iconButton(R.drawable.ic_dns, "server address") { askServer(null) }, flp(dp(44), dp(44), Gravity.TOP or Gravity.END).apply { setMargins(0, dp(10), dp(10), 0) })

        val column = vertical().apply { gravity = Gravity.CENTER_HORIZONTAL; setPadding(dp(28), 0, dp(28), 0) }
        column.addView(LogoView(this, sizeSp = 46f), lp(WRAP, WRAP))
        column.addView(label("experience discord in a new and safe way", 19f, Fonts.bold(this)).apply {
            gravity = Gravity.CENTER; setLineSpacing(0f, 1.1f)
        }, lp(MATCH, WRAP).margins(t = dp(18)))

        val buttons = horizontal()
        val signUp = primaryButton("sign up")
        val logIn = secondaryButton("log in")
        buttons.addView(signUp, lp(0, WRAP, 1f).margins(r = dp(8)))
        buttons.addView(logIn, lp(0, WRAP, 1f).margins(l = dp(8)))
        column.addView(buttons, lp(MATCH, WRAP).margins(t = dp(26)))
        column.addView(label("we won't ask for your data. so your identification is safe", 12f, Fonts.regular(this), Palette.TEXT_MUTED).apply {
            gravity = Gravity.CENTER
        }, lp(MATCH, WRAP).margins(t = dp(12)))

        root.addView(column, flp(MATCH, WRAP, Gravity.CENTER))
        setContentView(root)

        signUp.setOnClickListener { withServer { startActivity(Intent(this, SignUpActivity::class.java)) } }
        logIn.setOnClickListener { withServer { startActivity(Intent(this, LoginActivity::class.java)) } }
    }

    private fun withServer(next: () -> Unit) {
        if (prefs.serverUrl.isBlank()) askServer(next) else { Net.connect(this); next() }
    }

    /** Asks for the turnip server's address and checks it answers before saving it. */
    private fun askServer(next: (() -> Unit)?) {
        prompt("server address", "turnip-server.onrender.com", prefs.serverUrl,
            message = "turnip needs a server so phones can talk to each other. type the address of the turnip server you use.", ok = "connect") { typed ->
            val addr = typed.trim()
            if (addr.isEmpty()) return@prompt
            toast("checking...")
            Net.probe(addr) { ok, msg ->
                if (ok) {
                    prefs.serverUrl = addr; Net.reconnectNow(this); toast("connected")
                    next?.invoke()
                } else toast(msg)
            }
        }
    }
}

/** Page 2 of the design: username only, plus the terms checkbox. */
class SignUpActivity : BaseActivity() {
    override val needsAccount = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lateinit var username: EditText
        lateinit var agree: CheckBox
        lateinit var error: TextView
        lateinit var button: TextView
        lateinit var hint: TextView

        cardScreen(PersonShieldView(this)) {
            title("sign up")
            username = field("username here...")
            addView(username, lp())
            hint = small("")
            hint.gone()
            error = errorText()

            val row = horizontal()
            agree = CheckBox(this@SignUpActivity).apply { buttonTintList = ColorStateList.valueOf(Palette.ACCENT) }
            row.addView(agree, lp(WRAP, WRAP))
            row.addView(label(termsText(), 12f, Fonts.regular(this@SignUpActivity), Palette.TEXT_DIM).apply {
                movementMethod = LinkMovementMethod.getInstance(); highlightColor = Color.TRANSPARENT; setLineSpacing(0f, 1.2f)
            }, lp(0, WRAP, 1f))
            addView(row, lp().margins(t = dp(12)))

            button = primaryButton("sign up")
            addView(button, lp().margins(t = dp(16)))
            small("you only pick a username. no email, phone number or ID.", center = true)
        }

        var checkSeq = 0
        fun refresh() { button.setEnabledLook(agree.isChecked && Keys.USERNAME.matches(username.text.toString().trim().lowercase())) }
        refresh()
        agree.setOnCheckedChangeListener { _, _ -> refresh() }
        username.onChange { t ->
            error.showError(null); refresh()
            val n = t.trim().lowercase()
            val seq = ++checkSeq
            if (!Keys.USERNAME.matches(n)) {
                hint.gone(n.isEmpty()); hint.text = "3 to 20 characters: a-z, 0-9, dot or underscore"; hint.setTextColor(Palette.TEXT_MUTED); return@onChange
            }
            username.postDelayed({
                if (seq != checkSeq) return@postDelayed
                Net.call("check_username", "username" to n) { d, _ ->
                    if (seq != checkSeq || d == null) return@call
                    hint.gone(false)
                    if (d.optBoolean("taken")) { hint.text = "@$n is taken"; hint.setTextColor(Palette.RED) }
                    else { hint.text = "@$n is free"; hint.setTextColor(Palette.GREEN) }
                }
            }, 350)
        }

        button.setOnClickListener {
            val n = username.text.toString().trim().lowercase()
            hideKeyboard(username)
            val key = Keys.newKey()
            button.busy(true, "sign up")
            Net.call("signup", "username" to n, "key" to key, "displayName" to username.text.toString().trim()) { d, err ->
                button.busy(false, "sign up")
                if (d == null) { error.showError(err); return@call }
                signedIn(d)
                startActivity(Intent(this, KeyActivity::class.java).putExtra(KeyActivity.EXTRA_KEY, key).putExtra(KeyActivity.EXTRA_NEW, true))
                finishAffinity()
            }
        }
    }

    private fun termsText(): SpannableString {
        val text = "i have read and agreed to the terms of service and privacy policy."
        val s = SpannableString(text)
        fun link(word: String, title: String, body: String) {
            val start = text.indexOf(word)
            s.setSpan(object : ClickableSpan() {
                override fun onClick(widget: View) { dialog().setTitle(title).setMessage(body).setPositiveButton("ok", null).show() }
                override fun updateDrawState(ds: TextPaint) { ds.color = Palette.WHITE; ds.isUnderlineText = true }
            }, start, start + word.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        link("terms of service", "terms of service", Legal.TERMS)
        link("privacy policy", "privacy policy", Legal.PRIVACY)
        return s
    }
}

/** Placeholder legal text. Replace with real terms before publishing. */
object Legal {
    const val TERMS = "be kind. no harassment, threats, scams or illegal content. don't pretend to be someone else. " +
        "your security key is your password: keep it private, and don't share it with anyone, including people claiming to be turnip staff. " +
        "server owners can delete messages and remove people from their servers. turnip is an early preview and may change."
    const val PRIVACY = "turnip never asks for your email, phone number, real name or ID. " +
        "your username, profile, friends, servers and messages are kept on the turnip server so they reach other phones. " +
        "your security key and security answer are never stored, only a scrambled (hashed) version, so nobody can read them back. " +
        "deleting your account removes your profile, friends and direct messages from the server."
}

/** Page 3 of the design: shows the security key once, with copy and download. */
class KeyActivity : BaseActivity() {
    private lateinit var key: String
    private var saved = false
    private var isNew = true
    private lateinit var continueButton: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (prefs.token == null) return
        key = intent.getStringExtra(EXTRA_KEY) ?: run { finish(); return }
        isNew = intent.getBooleanExtra(EXTRA_NEW, true)
        saved = savedInstanceState?.getBoolean("saved") ?: false
        val name = State.me?.name ?: prefs.lastUser

        cardScreen(back = false) {
            gravity = Gravity.CENTER_HORIZONTAL
            addView(label("hello, $name!", 24f, Fonts.bold(this@KeyActivity)).apply { gravity = Gravity.CENTER }, lp().margins(t = dp(18)))
            addView(label(if (isNew) "here's your security key!" else "here's your new security key!", 14f, Fonts.regular(this@KeyActivity)).apply { gravity = Gravity.CENTER },
                lp().margins(t = dp(4)))

            val keyRow = horizontal().apply { background = rounded(Palette.FIELD, dp(8).toFloat()); setPadding(dp(14), dp(4), dp(4), dp(4)) }
            val scroll = HorizontalScrollView(this@KeyActivity).apply { isHorizontalScrollBarEnabled = false }
            scroll.addView(label(key, 14f, Fonts.mono(this@KeyActivity), Palette.TEXT_DIM).apply { setTextIsSelectable(true) })
            keyRow.addView(scroll, lp(0, WRAP, 1f))
            keyRow.addIcon(iconButton(R.drawable.ic_content_copy, "copy key", sizeDp = 20) {
                (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("turnip security key", key))
                toast("key copied"); markSaved()
            })
            keyRow.addIcon(iconButton(R.drawable.ic_download, "download key", sizeDp = 20) {
                val i = Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("text/plain")
                    .putExtra(Intent.EXTRA_TITLE, "turnip-key-${State.myName}.txt")
                try { startActivityForResult(i, REQ_SAVE) } catch (e: Exception) { toast("no file app found to save the key") }
            })
            addView(keyRow, lp().margins(t = dp(18)))

            small("make sure to copy or download the key before signing in.", center = true)
            small("if you ever forget your key, we'll help you with security questions!", center = true)

            continueButton = primaryButton("continue")
            addView(continueButton, lp().margins(t = dp(18)))
        }
        continueButton.setEnabledLook(saved)
        continueButton.setOnClickListener {
            if (!State.hasQuestion && isNew) { startActivity(Intent(this, SecurityQuestionActivity::class.java).putExtra(SecurityQuestionActivity.EXTRA_FIRST, true)); finish() }
            else if (isNew) goHome() else finish()
        }
    }

    private fun markSaved() { saved = true; continueButton.setEnabledLook(true) }

    @Deprecated("framework callback")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data
        if (requestCode == REQ_SAVE && resultCode == RESULT_OK && uri != null) {
            try {
                contentResolver.openOutputStream(uri)?.use {
                    it.write("turnip security key for @${State.myName}\n\n$key\n\nkeep this private. anyone with this key can log in as you.\n".toByteArray())
                }
                toast("key saved"); markSaved()
            } catch (e: Exception) { toast("couldn't save the file") }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) { super.onSaveInstanceState(outState); outState.putBoolean("saved", saved) }

    @Deprecated("framework callback")
    override fun onBackPressed() { if (!saved) toast("copy or download your key first") else continueButton.performClick() }

    companion object {
        const val EXTRA_KEY = "key"
        const val EXTRA_NEW = "new"
        private const val REQ_SAVE = 7
    }
}

/** Sets the security question that can unlock a new key if the old one is lost. */
class SecurityQuestionActivity : BaseActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (prefs.token == null) return
        val first = intent.getBooleanExtra(EXTRA_FIRST, false)
        var picked = savedInstanceState?.getInt("picked") ?: maxOf(0, Keys.QUESTIONS.indexOf(State.question))
        val rows = ArrayList<TextView>()
        lateinit var answer: EditText
        lateinit var save: TextView
        lateinit var error: TextView

        cardScreen(back = !first) {
            title(if (first) "one more thing" else "security question")
            addView(label("pick a question only you know the answer to. if you lose your key, answering it gets you a new one.",
                13f, Fonts.regular(this@SecurityQuestionActivity), Palette.TEXT_DIM).apply { setLineSpacing(0f, 1.2f) }, lp())
            Keys.QUESTIONS.forEachIndexed { i, q ->
                val row = label(q, 13.5f, Fonts.regular(this@SecurityQuestionActivity)).apply {
                    setPadding(dp(14), dp(12), dp(14), dp(12)); isClickable = true
                    setOnClickListener { picked = i; rows.forEachIndexed { j, r -> styleRow(r, j == picked) } }
                }
                rows.add(row); addView(row, lp().margins(t = dp(8)))
            }
            rows.forEachIndexed { j, r -> styleRow(r, j == picked) }
            answer = field("your answer")
            addView(answer, lp().margins(t = dp(14)))
            small("answers aren't case sensitive.")
            error = errorText()
            save = primaryButton(if (first) "finish" else "save")
            addView(save, lp().margins(t = dp(16)))
            if (first) addView(linkText("skip for now").apply { setOnClickListener { goHome() } }, lp())
        }

        save.setEnabledLook(false)
        answer.onChange { save.setEnabledLook(it.trim().length >= 2) }
        save.setOnClickListener {
            hideKeyboard(answer)
            save.busy(true, if (first) "finish" else "save")
            Net.call("set_question", "question" to Keys.QUESTIONS[picked], "answer" to answer.text.toString()) { _, err ->
                save.busy(false, if (first) "finish" else "save")
                result(err, error) {
                    State.hasQuestion = true; State.question = Keys.QUESTIONS[picked]
                    if (first) goHome() else { toast("security question saved"); finish() }
                }
            }
        }
    }

    private fun styleRow(r: TextView, on: Boolean) {
        r.background = pressable(rounded(if (on) Palette.CHIP_ON else Palette.FIELD, dp(8).toFloat(), if (on) Palette.ACCENT else 0, if (on) dp(1) else 0))
        r.setTextColor(if (on) Palette.WHITE else Palette.TEXT_DIM)
    }

    companion object { const val EXTRA_FIRST = "first" }
}

/** Log in with username and security key. */
class LoginActivity : BaseActivity() {
    override val needsAccount = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lateinit var username: EditText
        lateinit var key: EditText
        lateinit var error: TextView
        lateinit var button: TextView
        cardScreen {
            title("log in")
            username = field("username").apply { setText(prefs.lastUser) }
            addView(username, lp())
            key = field("security key", mono = true)
            addView(key, lp().margins(t = dp(10)))
            error = errorText()
            button = primaryButton("log in")
            addView(button, lp().margins(t = dp(16)))
            addView(linkText("forgot your key?").apply {
                setOnClickListener { startActivity(Intent(this@LoginActivity, RecoverActivity::class.java).putExtra("u", username.text.toString().trim())) }
            }, lp())
        }
        fun refresh() { button.setEnabledLook(username.text.trim().length >= 3 && key.text.trim().length >= 20) }
        refresh()
        username.onChange { error.showError(null); refresh() }
        key.onChange { error.showError(null); refresh() }
        button.setOnClickListener {
            hideKeyboard(key)
            button.busy(true, "log in")
            Net.call("login", "username" to username.text.toString().trim().lowercase(), "key" to key.text.toString().trim()) { d, err ->
                button.busy(false, "log in")
                if (d == null) { error.showError(err); return@call }
                signedIn(d); goHome()
            }
        }
    }
}

/** Answers the security question to get a brand new key. */
class RecoverActivity : BaseActivity() {
    override val needsAccount = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lateinit var username: EditText
        lateinit var question: TextView
        lateinit var answer: EditText
        lateinit var error: TextView
        lateinit var button: TextView
        var step = 0
        cardScreen {
            title("get a new key")
            username = field("username").apply { setText(intent.getStringExtra("u") ?: "") }
            addView(username, lp())
            question = label("", 14f, Fonts.bold(this@RecoverActivity)).apply { gone() }
            addView(question, lp().margins(t = dp(14)))
            answer = field("your answer").apply { gone() }
            addView(answer, lp().margins(t = dp(10)))
            error = errorText()
            button = primaryButton("next")
            addView(button, lp().margins(t = dp(16)))
            small("your old key stops working, and you're signed out everywhere else.", center = true)
        }
        username.onChange { error.showError(null); if (step == 1) { step = 0; question.gone(); answer.gone(); button.text = "next" } }
        answer.onChange { error.showError(null) }
        button.setOnClickListener {
            val n = username.text.toString().trim().lowercase()
            if (step == 0) {
                button.busy(true, "next")
                Net.call("recover_question", "username" to n) { d, err ->
                    button.busy(false, "next")
                    if (d == null) { error.showError(err); return@call }
                    step = 1; question.text = d.getString("question"); question.gone(false); answer.gone(false); button.text = "get a new key"
                    showKeyboard(answer)
                }
            } else {
                hideKeyboard(answer)
                val newKey = Keys.newKey()
                button.busy(true, "get a new key")
                Net.call("recover", "username" to n, "answer" to answer.text.toString(), "newKey" to newKey) { d, err ->
                    button.busy(false, "get a new key")
                    if (d == null) { error.showError(err); return@call }
                    signedIn(d)
                    startActivity(Intent(this, KeyActivity::class.java).putExtra(KeyActivity.EXTRA_KEY, newKey).putExtra(KeyActivity.EXTRA_NEW, true))
                    finishAffinity()
                }
            }
        }
    }
}

/** Asks for the notification permission once on Android 13 and up. */
fun BaseActivity.askNotificationsOnce() {
    if (Build.VERSION.SDK_INT >= 33 && !prefs.bool("asked_notif") && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
        prefs.set("asked_notif", true)
        requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 41)
    }
}
