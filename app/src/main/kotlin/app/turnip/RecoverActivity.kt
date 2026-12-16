package app.turnip

import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.View

/** "forgot your key?": answer the security question to get a brand new key. */
class RecoverActivity : BaseActivity() {
    private var fails = 0
    private var lockedUntil = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lateinit var username: android.widget.EditText
        lateinit var question: android.widget.TextView
        lateinit var answer: android.widget.EditText
        lateinit var error: android.widget.TextView
        lateinit var button: android.widget.TextView
        var user: String? = null

        cardScreen {
            title("get a new key")
            username = field("username").apply { setText(intent.getStringExtra(KeyActivity.EXTRA_USER) ?: "") }
            addView(username, lp())
            question = label("", 14f, Fonts.medium(this@RecoverActivity)).apply { visibility = View.GONE }
            addView(question, lp().margins(t = dp(16)))
            answer = field("your answer").apply { visibility = View.GONE }
            addView(answer, lp().margins(t = dp(10)))
            error = errorText()
            button = primaryButton("next")
            addView(button, lp().margins(t = dp(16)))
            small("your old key stops working once you get a new one.", center = true)
        }

        button.setOnClickListener {
            val u = user
            if (u == null) {
                val typed = Store.normalize(username.text.toString())
                val account = store.account(typed)
                when {
                    account == null -> error.showError("no account with that username on this phone.")
                    account.question == null -> error.showError("this account never set a security question, so its key can't be recovered.")
                    else -> {
                        user = typed
                        error.showError(null)
                        username.isEnabled = false
                        question.text = account.question
                        question.visibility = View.VISIBLE
                        answer.visibility = View.VISIBLE
                        answer.requestFocus()
                        button.text = "get a new key"
                    }
                }
            } else {
                val now = SystemClock.elapsedRealtime()
                if (now < lockedUntil) {
                    error.showError("too many tries. wait ${(lockedUntil - now) / 1000 + 1}s.")
                } else if (store.checkAnswer(u, answer.text.toString())) {
                    hideKeyboard(answer)
                    val key = store.resetKey(u)
                    startActivity(Intent(this, KeyActivity::class.java).putExtra(KeyActivity.EXTRA_USER, u).putExtra(KeyActivity.EXTRA_KEY, key))
                    finish()
                } else {
                    fails++
                    if (fails >= 3) { lockedUntil = now + 60_000; fails = 0 }
                    error.showError("that answer doesn't match.")
                }
            }
        }
    }
}
