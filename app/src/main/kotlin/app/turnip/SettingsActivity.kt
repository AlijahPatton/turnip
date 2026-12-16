package app.turnip

import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView

/** Profile name, security question, log out and delete. */
class SettingsActivity : BaseActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val me = store.session ?: run { finish(); return }
        val acc = store.account(me) ?: run { finish(); return }

        val scroll = ScrollView(this).apply { background = screenBackground(); isFillViewport = true }
        val col = vertical().apply { setPadding(dp(16), dp(10), dp(16), dp(28)) }

        val header = horizontal()
        header.addView(IconView(this, IconView.Icon.BACK).apply {
            setPadding(dp(10), dp(10), dp(10), dp(10))
            background = pressable(oval(0x00000000))
            contentDescription = "back"
            setOnClickListener { finish() }
        }, lp(dp(44), dp(44)))
        header.addView(label("settings", 20f, Fonts.bold(this)), lp(WRAP, WRAP).margins(l = dp(6)))
        col.addView(header, lp())

        // profile
        val profile = card()
        val top = horizontal()
        val avatar = AvatarView(this, acc.displayName)
        top.addView(avatar, lp(dp(60), dp(60)))
        val names = vertical()
        val shownName = label(acc.displayName, 18f, Fonts.semibold(this))
        names.addView(shownName, lp(WRAP, WRAP))
        names.addView(label("@$me", 13f, Fonts.mono(this), Palette.TEXT_DIM), lp(WRAP, WRAP).margins(t = dp(2)))
        top.addView(names, lp(0, WRAP, 1f).margins(l = dp(14)))
        profile.addView(top, lp())
        profile.addView(label("display name", 12f, Fonts.medium(this), Palette.TEXT_MUTED), lp().margins(t = dp(18)))
        val nameField = field("display name").apply { setText(acc.displayName) }
        profile.addView(nameField, lp().margins(t = dp(6)))
        val saveName = primaryButton("save name")
        profile.addView(saveName, lp().margins(t = dp(10)))
        saveName.setOnClickListener {
            val n = nameField.text.toString().trim()
            if (n.isEmpty() || n.length > 32) { toast("use 1 to 32 characters"); return@setOnClickListener }
            store.setDisplayName(me, n)
            shownName.text = n
            avatar.name = n; avatar.invalidate()
            hideKeyboard(nameField)
            toast("name saved")
        }
        col.addView(profile, lp().margins(t = dp(12)))

        // account
        val account = card()
        account.addView(label("security", 16f, Fonts.semibold(this)), lp())
        val q = store.account(me)?.question
        account.addView(label(if (q == null) "no security question set." else "your question: $q", 13f, Fonts.regular(this), Palette.TEXT_DIM).apply {
            setLineSpacing(0f, 1.2f)
        }, lp().margins(t = dp(6)))
        val change = secondaryButton(if (q == null) "set security question" else "change security question")
        account.addView(change, lp().margins(t = dp(12)))
        change.setOnClickListener {
            startActivity(Intent(this, SecurityQuestionActivity::class.java)
                .putExtra(KeyActivity.EXTRA_USER, me).putExtra(SecurityQuestionActivity.EXTRA_CHANGE, true))
            finish()
        }
        val logout = secondaryButton("log out")
        account.addView(logout, lp().margins(t = dp(10)))
        logout.setOnClickListener {
            dialog().setTitle("log out?")
                .setMessage("you'll need your username and security key to log back in.")
                .setPositiveButton("log out") { _, _ -> store.session = null; goStart() }
                .setNegativeButton("cancel", null).show()
        }
        val delete = label("delete account from this phone", 14f, Fonts.medium(this), Palette.RED).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(14), 0, dp(4))
            isClickable = true
        }
        account.addView(delete, lp())
        delete.setOnClickListener {
            dialog().setTitle("delete @$me?")
                .setMessage("this deletes the account, friends and messages from this phone. it can't be undone.")
                .setPositiveButton("delete") { _, _ -> store.deleteAccount(me); goStart() }
                .setNegativeButton("cancel", null).show()
        }
        col.addView(account, lp().margins(t = dp(12)))

        col.addView(View(this), lp(MATCH, 0, 1f))
        val about = vertical().apply { setGravity(Gravity.CENTER_HORIZONTAL) }
        about.addView(LogoView(this, 22f), lp(WRAP, WRAP).margins(t = dp(24)))
        about.addView(label("version " + appVersion() + "\nwe won't ask for your data. so your identification is safe",
            12f, Fonts.regular(this), Palette.TEXT_MUTED).apply { gravity = Gravity.CENTER; setLineSpacing(0f, 1.3f) },
            lp().margins(t = dp(10)))
        col.addView(about, lp())

        scroll.addView(col, LinearLayout.LayoutParams(MATCH, MATCH))
        setContentView(scroll)
    }

    private fun appVersion(): String = try { packageManager.getPackageInfo(packageName, 0).versionName ?: "" } catch (e: Exception) { "" }

    private fun goStart() {
        startActivity(Intent(this, WelcomeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        finish()
    }
}
