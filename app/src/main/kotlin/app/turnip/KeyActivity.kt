package app.turnip

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.widget.HorizontalScrollView

/** Page 3 of the mockup: shows the new security key once, with copy and download. */
class KeyActivity : BaseActivity() {
    private lateinit var user: String
    private lateinit var key: String
    private var saved = false
    private lateinit var continueButton: android.widget.TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        user = intent.getStringExtra(EXTRA_USER) ?: run { finish(); return }
        key = intent.getStringExtra(EXTRA_KEY) ?: run { finish(); return }
        saved = savedInstanceState?.getBoolean("saved") ?: false
        val account = store.account(user) ?: run { finish(); return }

        cardScreen {
            setGravity(Gravity.CENTER_HORIZONTAL)
            addView(label("hello, ${account.displayName}!", 24f, Fonts.bold(this@KeyActivity)).apply { gravity = Gravity.CENTER },
                lp().margins(t = dp(18)))
            addView(label("here's your security key!", 14f, Fonts.medium(this@KeyActivity)).apply { gravity = Gravity.CENTER },
                lp().margins(t = dp(4)))

            val keyRow = horizontal().apply {
                background = rounded(Palette.FIELD, dp(8).toFloat())
                setPadding(dp(14), dp(6), dp(6), dp(6))
            }
            val scroll = HorizontalScrollView(this@KeyActivity).apply { isHorizontalScrollBarEnabled = false }
            scroll.addView(label(key, 14f, Fonts.mono(this@KeyActivity), Palette.TEXT_DIM).apply { setTextIsSelectable(true) })
            keyRow.addView(scroll, lp(0, WRAP, 1f))
            val copy = IconView(this@KeyActivity, IconView.Icon.COPY).apply {
                setPadding(dp(8), dp(8), dp(8), dp(8))
                background = pressable(rounded(0x00000000, dp(6).toFloat()))
                contentDescription = "copy key"
            }
            val download = IconView(this@KeyActivity, IconView.Icon.DOWNLOAD).apply {
                background = pressable(rounded(0x00000000, dp(6).toFloat()))
                contentDescription = "download key"
            }
            keyRow.addView(copy, lp(dp(38), dp(38)))
            keyRow.addView(download, lp(dp(38), dp(38)))
            addView(keyRow, lp().margins(t = dp(18)))

            small("make sure to copy or download the key before signing in.", center = true)
            small("if you ever forget your key, we'll help you with security questions!", center = true)

            continueButton = primaryButton("continue")
            addView(continueButton, lp().margins(t = dp(18)))

            copy.setOnClickListener {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("turnip security key", key))
                toast("key copied")
                markSaved()
            }
            download.setOnClickListener {
                val i = Intent(Intent.ACTION_CREATE_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("text/plain")
                    .putExtra(Intent.EXTRA_TITLE, "turnip-key-$user.txt")
                try { startActivityForResult(i, REQ_SAVE) } catch (e: Exception) { toast("no file app found to save the key") }
            }
        }
        continueButton.setEnabledLook(saved)
        continueButton.setOnClickListener {
            if (store.account(user)?.question == null) {
                startActivity(Intent(this, SecurityQuestionActivity::class.java).putExtra(KeyActivity.EXTRA_USER, user))
                finish()
            } else {
                enterHome(user)
            }
        }
    }

    private fun markSaved() {
        saved = true
        continueButton.setEnabledLook(true)
    }

    @Deprecated("framework callback")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data
        if (requestCode == REQ_SAVE && resultCode == RESULT_OK && uri != null) {
            try {
                contentResolver.openOutputStream(uri)?.use {
                    it.write("turnip security key for @$user\n\n$key\n\nkeep this private. anyone with this key can log in as you.\n".toByteArray())
                }
                toast("key saved")
                markSaved()
            } catch (e: Exception) {
                toast("couldn't save the file")
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean("saved", saved)
    }

    @Deprecated("framework callback")
    override fun onBackPressed() {
        if (!saved) toast("copy or download your key first") else continueButton.performClick()
    }

    companion object {
        const val EXTRA_USER = "user"
        const val EXTRA_KEY = "key"
        private const val REQ_SAVE = 7
    }
}
