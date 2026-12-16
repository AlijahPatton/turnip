package app.turnip

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ListView

/** A one-to-one chat. Messages are saved on this phone. */
class ChatActivity : BaseActivity() {
    private lateinit var me: String
    private lateinit var friend: String
    private var isBot = false
    private var messages: List<Store.Message> = emptyList()
    private lateinit var listView: ListView
    private val handler = Handler(Looper.getMainLooper())
    private val adapter = MessageAdapter()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        me = store.session ?: run { finish(); return }
        friend = intent.getStringExtra(EXTRA_FRIEND) ?: run { finish(); return }
        isBot = friend == Store.BOT
        val f = store.friends(me).firstOrNull { it.username == friend }

        val root = vertical().apply { setBackgroundColor(Palette.BLACK) }

        // header
        val header = horizontal().apply {
            setPadding(dp(6), dp(8), dp(14), dp(8))
            setBackgroundColor(0xFF141414.toInt())
        }
        val back = IconView(this, IconView.Icon.BACK).apply {
            setPadding(dp(10), dp(10), dp(10), dp(10))
            background = pressable(oval(0x00000000))
            contentDescription = "back"
            setOnClickListener { finish() }
        }
        header.addView(back, lp(dp(44), dp(44)))
        header.addView(AvatarView(this, friend, isBot), lp(dp(38), dp(38)).margins(l = dp(4)))
        val titles = vertical()
        titles.addView(label(friend, 16f, Fonts.semibold(this)), lp(WRAP, WRAP))
        val status = when {
            isBot -> "online · turnip helper"
            f?.online == true -> "online"
            else -> "offline · messages stay on this phone"
        }
        val statusRow = horizontal()
        if (isBot || f?.online == true) statusRow.addView(DotView(this, true), lp(dp(7), dp(7)).margins(r = dp(5)))
        statusRow.addView(label(status, 12f, Fonts.regular(this), Palette.TEXT_DIM), lp(WRAP, WRAP))
        titles.addView(statusRow, lp(WRAP, WRAP).margins(t = dp(2)))
        header.addView(titles, lp(0, WRAP, 1f).margins(l = dp(10)))
        root.addView(header, lp())

        // messages
        listView = ListView(this).apply {
            divider = null
            dividerHeight = 0
            transcriptMode = ListView.TRANSCRIPT_MODE_ALWAYS_SCROLL
            isStackFromBottom = true
            selector = rounded(0x00000000, 0f)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            clipToPadding = false
            adapter = this@ChatActivity.adapter
        }
        root.addView(listView, lp(MATCH, 0, 1f))

        // composer
        val composer = horizontal().apply {
            setPadding(dp(10), dp(8), dp(10), dp(10))
            setBackgroundColor(0xFF141414.toInt())
        }
        val input = field("message @$friend").apply {
            setSingleLine(false)
            maxLines = 4
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            imeOptions = EditorInfo.IME_ACTION_SEND
            background = rounded(0xFF222222.toInt(), dp(22).toFloat())
            setPadding(dp(16), dp(11), dp(16), dp(11))
        }
        composer.addView(input, lp(0, WRAP, 1f))
        val send = FrameLayout(this).apply {
            background = pressable(oval(Palette.WHITE), 0x33000000)
            isClickable = true
            contentDescription = "send"
            addView(IconView(this@ChatActivity, IconView.Icon.SEND, Palette.BLACK), flp(MATCH, MATCH).apply { setMargins(dp(10), dp(10), dp(10), dp(10)) })
        }
        composer.addView(send, lp(dp(44), dp(44)).margins(l = dp(8)))
        root.addView(composer, lp())
        setContentView(root)

        fun sendNow() {
            val text = input.text.toString().trim()
            if (text.isEmpty()) return
            store.addMessage(me, friend, me, text)
            input.setText("")
            reload()
            if (isBot) handler.postDelayed({
                if (!isFinishing) { store.addMessage(me, friend, friend, botReply(text)); reload() }
            }, 900)
        }
        send.alpha = 0.5f
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) { send.alpha = if (s.isNullOrBlank()) 0.5f else 1f }
        })
        send.setOnClickListener { sendNow() }
        input.setOnEditorActionListener { _, actionId, event ->
            if (actionId == EditorInfo.IME_ACTION_SEND || (event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)) {
                sendNow(); true
            } else false
        }
        reload()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private fun reload() {
        messages = store.messages(me, friend)
        adapter.notifyDataSetChanged()
        listView.setSelection(adapter.count - 1)
    }

    private fun botReply(text: String): String {
        val t = text.lowercase()
        return when {
            t.contains("help") || t.contains("how") ->
                "tap + on the left of your home screen to add a friend by username. requests you send show under Requests Sent."
            t.contains("key") || t.contains("password") ->
                "your security key is your password. turnip never stores it, only a scrambled version, so keep your copy safe."
            t.contains("data") || t.contains("privacy") || t.contains("safe") ->
                "no email, no phone number, no ID. what you see here stays on this phone."
            Regex("\\b(hi|hey|yo|hello|wsp|sup|wassup)\\b").containsMatchIn(t) -> "yo! what's up?"
            else -> listOf("nice", "lol fr", "true", "say \"help\" if you want a quick tour.")[((t.hashCode() % 4) + 4) % 4]
        }
    }

    private inner class MessageAdapter : BaseAdapter() {
        override fun getCount() = messages.size
        override fun getItem(position: Int) = messages[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getViewTypeCount() = 2
        override fun getItemViewType(position: Int) = if (messages[position].from == me) 0 else 1

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val m = messages[position]
            val mine = m.from == me
            val ctx = this@ChatActivity
            val wrap = ctx.vertical().apply {
                setGravity(if (mine) Gravity.END else Gravity.START)
                setPadding(0, dp(4), 0, dp(4))
            }
            val bubble = ctx.label(m.text, 15f, Fonts.regular(ctx), if (mine) Palette.BLACK else Palette.WHITE).apply {
                setLineSpacing(0f, 1.15f)
                setPadding(dp(14), dp(10), dp(14), dp(10))
                background = rounded(if (mine) Palette.WHITE else 0xFF2A2A2A.toInt(), dp(18).toFloat())
                maxWidth = (resources.displayMetrics.widthPixels * 0.75f).toInt()
                setTextIsSelectable(false)
            }
            wrap.addView(bubble, LinearLayout.LayoutParams(WRAP, WRAP))
            val showTime = position == messages.size - 1 || messages[position + 1].from != m.from ||
                messages[position + 1].at - m.at > 5 * 60_000
            if (showTime) wrap.addView(ctx.label(Store.ago(m.at), 11f, Fonts.regular(ctx), Palette.TEXT_MUTED),
                LinearLayout.LayoutParams(WRAP, WRAP).margins(t = dp(3), l = dp(6), r = dp(6)))
            return wrap
        }
    }

    companion object { const val EXTRA_FRIEND = "friend" }
}
