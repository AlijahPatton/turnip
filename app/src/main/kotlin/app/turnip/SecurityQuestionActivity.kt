package app.turnip

import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.widget.TextView

/** Sets the security question that can unlock a new key if the old one is lost. */
class SecurityQuestionActivity : BaseActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val user = intent.getStringExtra(KeyActivity.EXTRA_USER) ?: run { finish(); return }
        val changing = intent.getBooleanExtra(EXTRA_CHANGE, false)
        var picked = savedInstanceState?.getInt("picked") ?: 0
        val rows = ArrayList<TextView>()
        lateinit var answer: android.widget.EditText
        lateinit var save: TextView

        cardScreen {
            title(if (changing) "security question" else "one more thing")
            addView(label("pick a question only you know the answer to. if you lose your key, answering it gets you a new one.",
                13f, Fonts.regular(this@SecurityQuestionActivity), Palette.TEXT_DIM).apply { setLineSpacing(0f, 1.2f) }, lp())
            Store.QUESTIONS.forEachIndexed { i, q ->
                val row = label(q, 13.5f, Fonts.medium(this@SecurityQuestionActivity)).apply {
                    setPadding(dp(14), dp(12), dp(14), dp(12))
                    isClickable = true
                    setOnClickListener {
                        picked = i
                        rows.forEachIndexed { j, r -> styleRow(r, j == picked) }
                    }
                }
                rows.add(row)
                addView(row, lp().margins(t = dp(8)))
            }
            rows.forEachIndexed { j, r -> styleRow(r, j == picked) }
            answer = field("your answer")
            addView(answer, lp().margins(t = dp(14)))
            small("answers aren't case sensitive.")
            save = primaryButton(if (changing) "save" else "finish")
            addView(save, lp().margins(t = dp(16)))
        }

        save.setEnabledLook(false)
        answer.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) { save.setEnabledLook((s?.trim()?.length ?: 0) >= 2) }
        })
        save.setOnClickListener {
            store.setSecurityQuestion(user, Store.QUESTIONS[picked], answer.text.toString())
            hideKeyboard(answer)
            if (changing) { toast("security question saved"); finish() } else enterHome(user)
        }
    }

    private fun styleRow(r: TextView, on: Boolean) {
        r.background = pressable(
            rounded(if (on) Palette.CHIP_ON else Palette.FIELD, dp(8).toFloat(), if (on) Palette.WHITE else 0, if (on) dp(1) else 0)
        )
        r.setTextColor(if (on) Palette.WHITE else Palette.TEXT_DIM)
    }

    companion object { const val EXTRA_CHANGE = "change" }
}
