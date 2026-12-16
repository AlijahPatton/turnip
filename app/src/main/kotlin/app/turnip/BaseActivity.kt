package app.turnip

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

abstract class BaseActivity : Activity() {
    protected val store: Store get() = Store.get(this)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Palette.BLACK
        window.navigationBarColor = Palette.BLACK
    }

    fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    fun dialog(): AlertDialog.Builder = AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)

    fun hideKeyboard(v: View) {
        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(v.windowToken, 0)
    }

    /** Signs in and opens home, clearing the welcome / sign up screens behind it. */
    fun enterHome(username: String) {
        store.session = username
        startActivity(Intent(this, HomeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        finish()
    }

    /**
     * The layout shared by sign up, key, log in and recovery screens: dark gradient,
     * small turnip icon top-left, optional illustration, then the bordered card.
     */
    fun cardScreen(illustration: View? = null, build: LinearLayout.() -> Unit): LinearLayout {
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            background = screenBackground()
        }
        val column = vertical().apply {
            setGravity(Gravity.CENTER_HORIZONTAL)
            setPadding(dp(20), dp(18), dp(20), dp(28))
        }
        val top = FrameLayout(this)
        top.addView(TurnipIconView(this), flp(dp(26), dp(28), Gravity.START))
        column.addView(top, lp(MATCH, WRAP))
        val spacerTop = View(this)
        column.addView(spacerTop, lp(MATCH, 0, 1f))
        if (illustration != null) column.addView(illustration, lp(dp(210), dp(210)).margins(b = dp(8)))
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
        label("", 12f, Fonts.medium(this@BaseActivity), Palette.RED).also {
            it.visibility = View.GONE
            addView(it, lp(MATCH, WRAP).margins(t = dp(8)))
        }

    fun TextView.showError(msg: String?) {
        text = msg ?: ""
        visibility = if (msg == null) View.GONE else View.VISIBLE
    }

    fun linkText(text: String): TextView = label(text, 13f, Fonts.medium(this), Palette.TEXT_DIM).apply {
        gravity = Gravity.CENTER
        setPadding(dp(8), dp(12), dp(8), dp(4))
        paintFlags = paintFlags or android.graphics.Paint.UNDERLINE_TEXT_FLAG
    }
}
