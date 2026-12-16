package app.turnip

import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Bundle
import android.text.Editable
import android.text.SpannableString
import android.text.Spanned
import android.text.TextPaint
import android.text.TextWatcher
import android.text.method.LinkMovementMethod
import android.text.style.ClickableSpan
import android.view.View
import android.widget.CheckBox

/** Page 2 of the mockup: username only, plus the terms checkbox. */
class SignUpActivity : BaseActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lateinit var username: android.widget.EditText
        lateinit var agree: CheckBox
        lateinit var error: android.widget.TextView
        lateinit var button: android.widget.TextView

        cardScreen(PersonShieldView(this)) {
            title("sign up")
            username = field("username here...")
            addView(username, lp())
            error = errorText()

            val row = horizontal()
            agree = CheckBox(this@SignUpActivity).apply {
                buttonTintList = ColorStateList.valueOf(Palette.WHITE)
            }
            row.addView(agree, lp(WRAP, WRAP))
            row.addView(label(termsText(), 11.5f, Fonts.regular(this@SignUpActivity), Palette.TEXT_DIM).apply {
                movementMethod = LinkMovementMethod.getInstance()
                highlightColor = Color.TRANSPARENT
                setLineSpacing(0f, 1.2f)
            }, lp(0, WRAP, 1f))
            addView(row, lp().margins(t = dp(12)))

            button = primaryButton("sign up")
            addView(button, lp().margins(t = dp(16)))
            small("you only pick a username. no email, phone number or ID.", center = true)
        }

        fun refresh() {
            button.setEnabledLook(agree.isChecked && username.text.toString().trim().length >= 3)
        }
        refresh()
        agree.setOnCheckedChangeListener { _, _ -> refresh() }
        username.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) { error.showError(null); refresh() }
        })

        button.setOnClickListener {
            val typed = username.text.toString().trim()
            when {
                !Store.validUsername(typed) -> error.showError("use 3 to 20 letters, numbers, dots or underscores.")
                store.exists(Store.normalize(typed)) -> error.showError("that username is already taken.")
                else -> {
                    hideKeyboard(username)
                    val key = store.createAccount(typed)
                    startActivity(
                        Intent(this, KeyActivity::class.java)
                            .putExtra(KeyActivity.EXTRA_USER, Store.normalize(typed))
                            .putExtra(KeyActivity.EXTRA_KEY, key)
                    )
                    finish()
                }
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

/** Placeholder legal text. Replace with your real terms before publishing. */
object Legal {
    const val TERMS = "be kind. no harassment, threats, scams or illegal content. don't pretend to be someone else. " +
        "your security key is your password: keep it private, and don't share it with anyone, including people claiming to be turnip staff. " +
        "turnip is an early preview and may change."
    const val PRIVACY = "turnip never asks for your email, phone number, real name or ID. " +
        "your username, friends and messages are stored only on this phone. " +
        "your security key is never stored, only a scrambled (hashed) version of it, so nobody can read it back. " +
        "uninstalling turnip deletes everything."
}
