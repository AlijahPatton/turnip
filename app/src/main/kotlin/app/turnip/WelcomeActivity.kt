package app.turnip

import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.widget.FrameLayout

/** Page 1 of the mockup: wave background, wordmark, tagline, sign up / log in. */
class WelcomeActivity : BaseActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val current = store.session
        if (current != null && store.account(current) != null) {
            startActivity(Intent(this, HomeActivity::class.java))
            finish()
            return
        }

        val root = FrameLayout(this).apply { setBackgroundColor(Palette.BLACK) }
        root.addView(WaveView(this), flp(MATCH, dp(360), Gravity.CENTER))
        root.addView(TurnipIconView(this), flp(dp(28), dp(30), Gravity.TOP or Gravity.START).apply {
            setMargins(dp(20), dp(18), 0, 0)
        })

        val column = vertical().apply {
            setGravity(Gravity.CENTER_HORIZONTAL)
            setPadding(dp(28), 0, dp(28), 0)
        }
        column.addView(LogoView(this, sizeSp = 46f), lp(WRAP, WRAP))
        column.addView(label("experience discord in a new and safe way", 19f, Fonts.medium(this)).apply {
            gravity = Gravity.CENTER
            setLineSpacing(0f, 1.1f)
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

        signUp.setOnClickListener { startActivity(Intent(this, SignUpActivity::class.java)) }
        logIn.setOnClickListener { startActivity(Intent(this, LoginActivity::class.java)) }
    }
}
