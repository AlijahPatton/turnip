package app.turnip

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

abstract class BaseActivity : Activity() {
    val prefs: Prefs get() = Prefs.get(this)
    private var look = ""
    /** screens that need an account send people back to the welcome screen when signed out */
    open val needsAccount = true
    private val signedOut: () -> Unit = { if (needsAccount) goWelcome() }

    private fun lookKey() = "${prefs.colorMode}|${prefs.theme}|${prefs.textScale}|${prefs.compact}|${prefs.roundAvatars}|${prefs.time24}"

    override fun onCreate(savedInstanceState: Bundle?) {
        Palette.apply(this)
        super.onCreate(savedInstanceState)
        look = lookKey()
        window.statusBarColor = Palette.BLACK
        window.navigationBarColor = Palette.BLACK
        Net.init(this)
        Sounds.preload(this); EmojiSet.warm(this)
        if (needsAccount && prefs.token == null) { goWelcome(); return }
        if (prefs.token != null) Net.connect(this)
    }

    override fun onResume() {
        super.onResume()
        Net.onSignedOut = signedOut
        Popup.attach(this)
        if (lookKey() != look) { Palette.apply(this); recreate() }
        State.showAnnouncement(this); State.showUpdate(this)
    }

    override fun onPause() { super.onPause(); Popup.detach(this) }

    // turnip's own screen changes (the theme has the full ones; settings can make them quick or turn them off)
    override fun startActivityForResult(intent: Intent, requestCode: Int, options: Bundle?) {
        super.startActivityForResult(intent, requestCode, options)
        Motion.openAnim(this)?.let { (i, o) -> @Suppress("DEPRECATION") overridePendingTransition(i, o) }
    }

    override fun finish() {
        super.finish()
        Motion.closeAnim(this)?.let { (i, o) -> @Suppress("DEPRECATION") overridePendingTransition(i, o) }
    }

    fun goWelcome() {
        startActivity(Intent(this, WelcomeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        finish()
    }

    fun goHome() {
        startActivity(Intent(this, HomeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        finish()
    }

    /** A short turnip pop-up. Kept the old name so every screen uses turnip's pop-ups instead of Android's. */
    fun toast(msg: String, kind: Popup.Kind = Popup.guess(msg)) {
        if (Popup.current === this) Popup.say(msg, kind) else Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    fun dialog(): AlertDialog.Builder = TurnipDialog(this)

    fun hideKeyboard(v: View) {
        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(v.windowToken, 0)
    }

    fun showKeyboard(v: View) {
        v.requestFocus()
        v.post { (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(v, 0) }
    }

    /** Asks a yes/no question. */
    fun confirm(title: String, message: String, yes: String, danger: Boolean = false, onYes: () -> Unit) {
        val d = dialog().setTitle(title).setMessage(message).setPositiveButton(yes) { _, _ -> onYes() }.setNegativeButton("cancel", null).create()
        if (danger) d.setOnShowListener { d.getButton(AlertDialog.BUTTON_POSITIVE)?.apply { setTextColor(Palette.RED); typeface = Fonts.bold(this@BaseActivity); isAllCaps = false }; d.getButton(AlertDialog.BUTTON_NEGATIVE)?.apply { isAllCaps = false; setTextColor(Palette.TEXT_DIM) } }
        d.show()
    }

    /** Asks for one line of text. */
    fun prompt(title: String, hint: String, initial: String = "", message: String? = null, mono: Boolean = false, ok: String = "save", onOk: (String) -> Unit) {
        val box = vertical().apply { setPadding(dp(20), dp(8), dp(20), 0) }
        if (message != null) box.addView(label(message, 13f, Fonts.regular(this), Palette.TEXT_DIM), lp().margins(b = dp(10)))
        val f = field(hint, mono = mono).apply { setText(initial); setSelection(initial.length) }
        box.addView(f, lp())
        dialog().setTitle(title).setView(box).setPositiveButton(ok) { _, _ -> onOk(f.text.toString()) }.setNegativeButton("cancel", null).show()
        showKeyboard(f)
    }

    /** Shows the result of a server call: runs [ok] on success, or shows the error. */
    fun result(err: String?, errorView: TextView? = null, ok: () -> Unit) {
        if (err == null) ok() else if (errorView != null) errorView.showError(err) else toast(err)
    }

    fun TextView.busy(on: Boolean, idle: String) {
        text = if (on) "one sec..." else idle
        setEnabledLook(!on)
    }

    fun keepScreenOn(on: Boolean) {
        if (on) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    /**
     * The layout shared by sign up, key, log in and recovery: dark gradient,
     * small turnip mark top-left, optional picture, then the bordered card.
     */
    fun cardScreen(illustration: View? = null, back: Boolean = true, build: LinearLayout.() -> Unit): LinearLayout {
        val scroll = ScrollView(this).apply { isFillViewport = true; background = screenBackground() }
        val column = vertical().apply { gravity = Gravity.CENTER_HORIZONTAL; setPadding(dp(20), dp(14), dp(20), dp(28)) }
        val top = horizontal()
        if (back && !isTaskRoot) top.addIcon(iconButton(R.drawable.ic_arrow_back, "back") { finish() }, l = -dp(8))
        top.addView(TurnipMark(this), lp(dp(24), dp(28)).margins(l = dp(4)))
        column.addView(top, lp(MATCH, WRAP))
        column.addView(View(this), lp(MATCH, 0, 1f))
        if (illustration != null) column.addView(illustration, lp(dp(200), dp(200)).margins(b = dp(8)))
        val card = card()
        card.addView(cardBrand(), lp(WRAP, WRAP))
        card.build()
        column.addView(card, lp(MATCH, WRAP))
        column.addView(View(this), lp(MATCH, 0, 1f))
        scroll.addView(column, FrameLayout.LayoutParams(MATCH, MATCH))
        setContentView(scroll)
        return card
    }

    fun LinearLayout.title(text: String): TextView =
        label(text, 24f, Fonts.bold(this@BaseActivity)).also { addView(it, lp(MATCH, WRAP).margins(t = dp(16), b = dp(14))) }

    fun LinearLayout.small(text: String, color: Int = Palette.TEXT_MUTED, center: Boolean = false): TextView =
        label(text, 12f, Fonts.regular(this@BaseActivity), color).also {
            it.setLineSpacing(0f, 1.25f)
            if (center) it.gravity = Gravity.CENTER
            addView(it, lp(MATCH, WRAP).margins(t = dp(10)))
        }

    fun LinearLayout.errorText(): TextView =
        label("", 12.5f, Fonts.bold(this@BaseActivity), Palette.RED).also {
            it.visibility = View.GONE
            addView(it, lp(MATCH, WRAP).margins(t = dp(8)))
        }

    fun TextView.showError(msg: String?) {
        text = msg ?: ""
        visibility = if (msg == null) View.GONE else View.VISIBLE
    }

    fun linkText(text: String): TextView = label(text, 13f, Fonts.regular(this), Palette.TEXT_DIM).apply {
        gravity = Gravity.CENTER
        setPadding(dp(8), dp(12), dp(8), dp(4))
        paintFlags = paintFlags or android.graphics.Paint.UNDERLINE_TEXT_FLAG
        isClickable = true
    }

    fun EditText.onChange(f: (String) -> Unit) = addTextChangedListener(object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        override fun afterTextChanged(s: Editable?) { f(s?.toString() ?: "") }
    })

    /** A plain screen with a back arrow and a title along the top. */
    fun topBar(title: String, vararg actions: View): LinearLayout = horizontal().apply {
        setPadding(dp(6), dp(8), dp(10), dp(8))
        setBackgroundColor(Palette.BLACK)
        addIcon(iconButton(R.drawable.ic_arrow_back, "back") { finish() })
        addView(label(title, 18f, Fonts.bold(this@BaseActivity)).apply { setSingleLine(); ellipsize = android.text.TextUtils.TruncateAt.END }, lp(0, WRAP, 1f).margins(l = dp(6)))
        for (a in actions) addView(a, lp(WRAP, WRAP))
    }
}
