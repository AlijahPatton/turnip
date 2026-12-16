package app.turnip

import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** Page 4 of the mockup: side rail, "Your home" panel with friend tabs, and the profile card. */
class HomeActivity : BaseActivity() {
    private enum class Tab(val title: String, val empty: String) {
        ONLINE("Currently Online", "nobody's online right now."),
        OFFLINE("Currently Offline", "no offline friends."),
        FRIENDS("Friends", "no friends yet. tap + on the left to add one."),
        SENT("Requests Sent", "you haven't sent any requests."),
        RECEIVED("Received", "no requests right now."),
    }

    private lateinit var me: String
    private var tab = Tab.ONLINE
    private val chips = HashMap<Tab, TextView>()
    private lateinit var list: LinearLayout
    private lateinit var myAvatar: AvatarView
    private lateinit var profileName: TextView
    private lateinit var mic: IconView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        me = store.session ?: run { goWelcome(); return }
        if (store.account(me) == null) { goWelcome(); return }
        savedInstanceState?.getString("tab")?.let { t -> Tab.values().firstOrNull { it.name == t }?.let { tab = it } }

        window.statusBarColor = Palette.BLACK
        val root = horizontal().apply {
            setGravity(Gravity.NO_GRAVITY)
            background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(Palette.BLACK, 0xFF151515.toInt()))
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }
        root.addView(buildRail(), lp(dp(60), MATCH))
        val right = vertical()
        right.addView(buildPanel(), lp(MATCH, 0, 1f))
        right.addView(buildProfileCard(), lp(MATCH, dp(64)).margins(t = dp(8)))
        root.addView(right, lp(0, MATCH, 1f).margins(l = dp(8)))
        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        if (!::list.isInitialized) return
        val acc = store.account(me) ?: run { goWelcome(); return }
        profileName.text = acc.displayName
        myAvatar.name = acc.displayName
        myAvatar.invalidate()
        refreshMic()
        render()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("tab", tab.name)
    }

    private fun goWelcome() {
        startActivity(Intent(this, WelcomeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        finish()
    }

    // ---------- rail ----------

    private fun railButton(content: View, bg: Int, size: Int, radius: Float, desc: String): FrameLayout =
        FrameLayout(this).apply {
            background = pressable(rounded(bg, radius))
            isClickable = true
            contentDescription = desc
            val pad = size / 5
            addView(content, flp(MATCH, MATCH).apply { setMargins(pad, pad, pad, pad) })
        }

    private fun buildRail(): View {
        val rail = vertical().apply {
            setGravity(Gravity.CENTER_HORIZONTAL)
            background = rounded(Palette.RAIL, dp(14).toFloat())
            setPadding(0, dp(10), 0, dp(10))
        }
        val home = railButton(TurnipIconView(this, Palette.BLACK), Palette.WHITE, dp(42), dp(12).toFloat(), "home")
        rail.addView(home, lp(dp(42), dp(42)))
        home.setOnClickListener { selectTab(Tab.ONLINE) }

        myAvatar = AvatarView(this, store.account(me)?.displayName ?: me)
        myAvatar.contentDescription = "your profile"
        rail.addView(myAvatar, lp(dp(40), dp(40)).margins(t = dp(12)))
        myAvatar.setOnClickListener { startActivity(Intent(this, SettingsActivity::class.java)) }

        val explore = railButton(IconView(this, IconView.Icon.COMPASS), 0xFF2C2C2C.toInt(), dp(40), dp(20).toFloat(), "explore")
        rail.addView(explore, lp(dp(40), dp(40)).margins(t = dp(12)))
        explore.setOnClickListener {
            dialog().setTitle("explore")
                .setMessage("public servers are coming soon. for now turnip is just you and your friends.")
                .setPositiveButton("ok", null).show()
        }

        val add = railButton(IconView(this, IconView.Icon.PLUS), 0xFF2C2C2C.toInt(), dp(40), dp(20).toFloat(), "add a friend")
        rail.addView(add, lp(dp(40), dp(40)).margins(t = dp(12)))
        add.setOnClickListener { addFriendDialog() }

        rail.addView(View(this), lp(MATCH, 0, 1f))
        val gear = railButton(IconView(this, IconView.Icon.GEAR), Palette.RAIL, dp(40), dp(20).toFloat(), "settings")
        rail.addView(gear, lp(dp(40), dp(40)))
        gear.setOnClickListener { startActivity(Intent(this, SettingsActivity::class.java)) }
        return rail
    }

    // ---------- panel ----------

    private fun buildPanel(): View {
        val panel = vertical().apply {
            background = rounded(Palette.PANEL, dp(14).toFloat())
            setPadding(dp(14), dp(14), dp(14), dp(6))
        }
        val header = horizontal()
        header.addView(LogoView(this, 20f), lp(WRAP, WRAP))
        header.addView(label("Your home", 14f, Fonts.medium(this)), lp(WRAP, WRAP).margins(l = dp(12)))
        panel.addView(header, lp())

        val chipScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val chipRow = horizontal()
        for (t in Tab.values()) {
            val chip = label(t.title, 12f, Fonts.medium(this)).apply {
                setPadding(dp(14), dp(9), dp(14), dp(9))
                isClickable = true
                setOnClickListener { selectTab(t) }
            }
            chips[t] = chip
            chipRow.addView(chip, lp(WRAP, WRAP).margins(r = dp(8)))
        }
        chipScroll.addView(chipRow)
        panel.addView(chipScroll, lp().margins(t = dp(14)))

        val scroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false }
        list = vertical()
        scroll.addView(list, FrameLayout.LayoutParams(MATCH, WRAP))
        panel.addView(scroll, lp(MATCH, 0, 1f).margins(t = dp(10)))
        return panel
    }

    private fun selectTab(t: Tab) {
        tab = t
        render()
    }

    private fun render() {
        for ((t, chip) in chips) {
            val on = t == tab
            chip.background = pressable(rounded(if (on) Palette.CHIP_ON else Palette.CHIP, dp(6).toFloat()))
            chip.setTextColor(if (on) Palette.WHITE else Palette.TEXT_DIM)
        }
        val all = store.friends(me)
        val shown = when (tab) {
            Tab.ONLINE -> all.filter { it.state == Store.FriendState.FRIEND && it.online }
            Tab.OFFLINE -> all.filter { it.state == Store.FriendState.FRIEND && !it.online }
            Tab.FRIENDS -> all.filter { it.state == Store.FriendState.FRIEND }
            Tab.SENT -> all.filter { it.state == Store.FriendState.SENT }
            Tab.RECEIVED -> all.filter { it.state == Store.FriendState.RECEIVED }
        }
        val received = all.count { it.state == Store.FriendState.RECEIVED }
        chips[Tab.RECEIVED]?.text = if (received > 0) "Received ($received)" else "Received"

        list.removeAllViews()
        if (shown.isEmpty()) {
            list.addView(label(tab.empty, 13f, Fonts.regular(this), Palette.TEXT_MUTED).apply {
                gravity = Gravity.CENTER
                setPadding(dp(12), dp(40), dp(12), dp(40))
            }, lp())
            return
        }
        for (f in shown) list.addView(row(f), lp())
    }

    private fun row(f: Store.Friend): View {
        val row = horizontal().apply {
            setPadding(dp(6), dp(10), dp(6), dp(10))
            background = pressable(rounded(0x00000000, dp(10).toFloat()))
            isClickable = true
        }
        row.addView(AvatarView(this, f.username, f.isBot), lp(dp(46), dp(46)))
        val text = vertical()
        val nameRow = horizontal()
        nameRow.addView(label(f.username, 15f, Fonts.semibold(this)).apply {
            setSingleLine(true); ellipsize = TextUtils.TruncateAt.END
        }, lp(WRAP, WRAP))
        if (f.state == Store.FriendState.FRIEND && f.online) nameRow.addView(DotView(this, true), lp(dp(8), dp(8)).margins(l = dp(6)))
        text.addView(nameRow, lp(WRAP, WRAP))

        val last = store.lastMessage(me, f.username)
        val sub = when (f.state) {
            Store.FriendState.SENT -> "request pending"
            Store.FriendState.RECEIVED -> "wants to be friends"
            Store.FriendState.FRIEND -> when {
                last == null -> if (f.online) "online" else "say hi!"
                last.from == me -> "you: ${last.text}"
                else -> last.text
            }
        }
        text.addView(label(sub, 13f, Fonts.regular(this), Palette.TEXT_DIM).apply {
            setSingleLine(true); ellipsize = TextUtils.TruncateAt.END
        }, lp(WRAP, WRAP).margins(t = dp(3)))
        row.addView(text, lp(0, WRAP, 1f).margins(l = dp(12)))

        when (f.state) {
            Store.FriendState.FRIEND -> {
                if (last != null) row.addView(label(Store.ago(last.at), 11.5f, Fonts.regular(this), Palette.TEXT_DIM), lp(WRAP, WRAP).margins(l = dp(8)))
                row.setOnClickListener {
                    startActivity(Intent(this, ChatActivity::class.java).putExtra(ChatActivity.EXTRA_FRIEND, f.username))
                }
                if (!f.isBot) row.setOnLongClickListener {
                    dialog().setTitle("remove @${f.username}?")
                        .setMessage("you'll stop being friends. your messages stay on this phone.")
                        .setPositiveButton("remove") { _, _ -> store.removeFriend(me, f.username); render() }
                        .setNegativeButton("cancel", null).show()
                    true
                }
            }
            Store.FriendState.RECEIVED -> {
                row.addView(roundIcon(IconView.Icon.CHECK, Palette.GREEN, "accept") {
                    store.accept(me, f.username); toast("you're now friends with @${f.username}"); render()
                }, lp(dp(36), dp(36)).margins(l = dp(6)))
                row.addView(roundIcon(IconView.Icon.CLOSE, 0xFF444444.toInt(), "decline") {
                    store.removeFriend(me, f.username); render()
                }, lp(dp(36), dp(36)).margins(l = dp(8)))
            }
            Store.FriendState.SENT -> {
                row.addView(roundIcon(IconView.Icon.CLOSE, 0xFF444444.toInt(), "cancel request") {
                    store.removeFriend(me, f.username); render()
                }, lp(dp(36), dp(36)).margins(l = dp(6)))
            }
        }
        return row
    }

    private fun roundIcon(icon: IconView.Icon, bg: Int, desc: String, onTap: () -> Unit): View =
        FrameLayout(this).apply {
            background = pressable(oval(bg))
            isClickable = true
            contentDescription = desc
            addView(IconView(this@HomeActivity, icon), flp(MATCH, MATCH).apply { setMargins(dp(8), dp(8), dp(8), dp(8)) })
            setOnClickListener { onTap() }
        }

    private fun addFriendDialog() {
        val input = field("their username").apply { setBackgroundColor(0x00000000) }
        val box = FrameLayout(this).apply {
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(input)
        }
        dialog().setTitle("add a friend")
            .setMessage("type their turnip username.")
            .setView(box)
            .setPositiveButton("send request") { _, _ ->
                val name = Store.normalize(input.text.toString())
                when (store.sendRequest(me, name)) {
                    Store.AddResult.Sent -> { toast("request sent to @$name"); selectTab(Tab.SENT) }
                    Store.AddResult.Accepted -> { toast("you're now friends with @$name"); selectTab(Tab.FRIENDS) }
                    Store.AddResult.AlreadyFriends -> toast("you're already friends with @$name")
                    Store.AddResult.AlreadySent -> toast("you already sent @$name a request")
                    Store.AddResult.Self -> toast("that's you!")
                    Store.AddResult.Invalid -> toast("usernames are 3 to 20 letters, numbers, dots or underscores")
                }
            }
            .setNegativeButton("cancel", null)
            .show()
    }

    // ---------- profile card ----------

    private fun buildProfileCard(): View {
        val card = horizontal().apply {
            background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(Palette.YELLOW, 0xFF6B5A12.toInt(), 0xFF2A2A2A.toInt(), 0xFF2A2A2A.toInt())).apply {
                setCornerRadius(dp(12).toFloat())
            }
            setPadding(dp(10), 0, dp(10), 0)
        }
        val acc = store.account(me)
        val avatar = AvatarView(this, acc?.displayName ?: me)
        card.addView(avatar, lp(dp(42), dp(42)))
        val text = vertical()
        profileName = label(acc?.displayName ?: me, 14.5f, Fonts.semibold(this)).apply {
            setSingleLine(true); ellipsize = TextUtils.TruncateAt.END
            setShadowLayer(4f, 0f, 1f, 0x66000000)
        }
        text.addView(profileName, lp(WRAP, WRAP))
        text.addView(label("@$me", 11.5f, Fonts.mono(this), 0xFFE8E8E8.toInt()).apply {
            setShadowLayer(4f, 0f, 1f, 0x66000000)
        }, lp(WRAP, WRAP).margins(t = dp(2)))
        card.addView(text, lp(0, WRAP, 1f).margins(l = dp(10)))
        mic = IconView(this, IconView.Icon.MIC_OFF, Palette.RED).apply {
            setPadding(dp(8), dp(8), dp(8), dp(8))
            background = pressable(oval(0x00000000))
            contentDescription = "mute"
            setOnClickListener {
                store.setMuted(me, !store.isMuted(me))
                refreshMic()
                toast(if (store.isMuted(me)) "muted" else "unmuted")
            }
        }
        card.addView(mic, lp(dp(40), dp(40)))
        card.setOnClickListener { startActivity(Intent(this, SettingsActivity::class.java)) }
        return card
    }

    private fun refreshMic() {
        val muted = store.isMuted(me)
        mic.icon = if (muted) IconView.Icon.MIC_OFF else IconView.Icon.MIC
        mic.color = if (muted) Palette.RED else Palette.WHITE
        mic.invalidate()
    }
}
