package app.turnip

import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.text.InputType

/** Log in with username + security key. Not in the mockup, so it reuses the sign up card. */
class LoginActivity : BaseActivity() {
    private var fails = 0
    private var lockedUntil = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lateinit var username: android.widget.EditText
        lateinit var key: android.widget.EditText
        lateinit var error: android.widget.TextView
        lateinit var button: android.widget.TextView
        lateinit var forgot: android.widget.TextView
        lateinit var signUp: android.widget.TextView

        cardScreen {
            title("log in")
            username = field("username")
            addView(username, lp())
            key = field("security key", mono = true).apply {
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                typeface = Fonts.mono(this@LoginActivity)
            }
            addView(key, lp().margins(t = dp(10)))
            error = errorText()
            button = primaryButton("log in")
            addView(button, lp().margins(t = dp(16)))
            forgot = linkText("forgot your key?")
            addView(forgot, lp())
            signUp = linkText("new here? sign up")
            addView(signUp, lp())
        }

        button.setOnClickListener {
            val now = SystemClock.elapsedRealtime()
            if (now < lockedUntil) {
                error.showError("too many tries. wait ${(lockedUntil - now) / 1000 + 1}s.")
                return@setOnClickListener
            }
            val user = Store.normalize(username.text.toString())
            if (store.account(user) != null && store.checkKey(user, key.text.toString())) {
                hideKeyboard(key)
                enterHome(user)
            } else {
                fails++
                if (fails >= 5) { lockedUntil = now + 30_000; fails = 0 }
                error.showError("that username and key don't match.")
            }
        }
        forgot.setOnClickListener {
            startActivity(Intent(this, RecoverActivity::class.java).putExtra(KeyActivity.EXTRA_USER, username.text.toString()))
        }
        signUp.setOnClickListener {
            startActivity(Intent(this, SignUpActivity::class.java))
            finish()
        }
    }
}
