package app.turnip

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.text.TextUtils
import android.util.Base64
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File

/** Page 6 of the design: a DM or a server channel, with mentions, pictures, replies and typing. */
class ChatActivity : BaseActivity() {
    private var dmWith: String? = null
    private var cid: String? = null
    private lateinit var convId: String
    private lateinit var listView: ListView
    private lateinit var input: EditText
    private lateinit var typingLine: TextView
    private lateinit var headerTitle: TextView
    private lateinit var headerSub: TextView
    private lateinit var replyBar: LinearLayout
    private lateinit var replyText: TextView
    private var replyTo: Msg? = null
    private var editing: Msg? = null
    private var lastTypingSent = 0L
    private val adapter = MsgAdapter()
    private lateinit var uploadBar: UploadBar
    private lateinit var connBar: TextView
    private val attErr = HashMap<String, String>()
    private lateinit var cmdBox: LinearLayout
    private var cmds: List<JSONObject>? = null
    private var cmdsAt = 0L
    private var recorder: android.media.MediaRecorder? = null
    private val onNet: (Net.St) -> Unit = { conn() }
    private val rows = ArrayList<Msg>()
    private val onState: (String) -> Unit = { t ->
        when (t) {
            "conv:$convId" -> reload(stick = !listView.canScrollVertically(1))
            "typing:$convId" -> showTyping()
            "servers", "presence", "rel", "profile" -> { header(); adapter.notifyDataSetChanged() }
            else -> {
                if (t.startsWith("attshared:")) attErr.remove(t.removePrefix("attshared:"))
                if (t.startsWith("att:")) adapter.notifyDataSetChanged()
            }
        }
    }
    private val tick = object : Runnable { override fun run() { showTyping(); listView.postDelayed(this, 2000) } }
    private val voiceTick = object : Runnable { override fun run() { if (Att.playing != null) adapter.notifyDataSetChanged(); listView.postDelayed(this, 500) } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (prefs.token == null) return
        dmWith = intent.getStringExtra("dm"); cid = intent.getStringExtra("cid")
        convId = if (dmWith != null) Keys.dmConv(State.myName.ifEmpty { prefs.lastUser }, dmWith!!) else "ch:$cid"

        val root = vertical().apply { setBackgroundColor(Palette.BLACK) }
        val top = horizontal().apply { setPadding(dp(4), dp(6), dp(6), dp(6)); setBackgroundColor(Palette.BLACK) }
        top.addIcon(iconButton(R.drawable.ic_arrow_back, "back") { finish() })
        val titles = vertical().apply { isClickable = true; setOnClickListener { titleTapped() } }
        headerTitle = label("", 17f, Fonts.bold(this)).apply { setSingleLine(); ellipsize = TextUtils.TruncateAt.END }
        headerSub = label("", 12f, Fonts.regular(this), Palette.TEXT_MUTED).apply { setSingleLine(); ellipsize = TextUtils.TruncateAt.END }
        titles.addView(headerTitle, lp()); titles.addView(headerSub, lp())
        top.addView(titles, lp(0, WRAP, 1f).margins(l = dp(4)))
        if (cid != null) {
            top.addIcon(iconButton(R.drawable.ic_group, "members") { State.serverOfChannel(cid!!)?.let { Sheets.members(this, it) } })
        } else {
            top.addIcon(iconButton(R.drawable.ic_call, "voice call") { call(false) })
            top.addIcon(iconButton(R.drawable.ic_videocam, "video call") { call(true) })
            top.addIcon(iconButton(R.drawable.ic_person, "profile") { Sheets.profile(this, dmWith!!) })
        }
        top.addIcon(iconButton(R.drawable.ic_perm_media, "videos and files") { mediaList() })
        top.addIcon(iconButton(R.drawable.ic_push_pin, "pinned messages") { pins() })
        top.addIcon(iconButton(R.drawable.ic_search, "search") { search() })
        root.addView(top, lp())
        root.addView(View(this).apply { setBackgroundColor(Palette.DIVIDER) }, lp(MATCH, dp(1)))
        connBar = label("", 12.5f, Fonts.bold(this), Palette.ON_ACCENT).apply {
            gravity = Gravity.CENTER; setPadding(dp(12), dp(6), dp(12), dp(6)); setBackgroundColor(Palette.IDLE); gone(); isClickable = true
            setOnClickListener { if (Net.state == Net.St.OFFLINE) Net.reconnectNow(this@ChatActivity) }
        }
        root.addView(connBar, lp())

        listView = ListView(this).apply {
            divider = null; dividerHeight = 0; isStackFromBottom = true
            transcriptMode = AbsListView.TRANSCRIPT_MODE_NORMAL
            selector = android.graphics.drawable.ColorDrawable(0)
            adapter = this@ChatActivity.adapter
            setOnScrollListener(object : AbsListView.OnScrollListener {
                override fun onScrollStateChanged(v: AbsListView?, s: Int) {}
                override fun onScroll(v: AbsListView?, first: Int, visible: Int, total: Int) { if (first == 0 && total > 0) loadMore() }
            })
        }
        root.addView(listView, lp(MATCH, 0, 1f))

        typingLine = label("", 12f, Fonts.regular(this), Palette.TEXT_DIM).apply { setPadding(dp(16), dp(2), dp(16), dp(2)); gone() }
        root.addView(typingLine, lp())

        replyBar = horizontal().apply { setPadding(dp(14), dp(6), dp(6), dp(6)); setBackgroundColor(Palette.PANEL); gone() }
        replyText = label("", 12.5f, Fonts.regular(this), Palette.TEXT_DIM).apply { setSingleLine(); ellipsize = TextUtils.TruncateAt.END }
        replyBar.addView(replyText, lp(0, WRAP, 1f))
        replyBar.addIcon(iconButton(R.drawable.ic_close, "cancel", Palette.TEXT_DIM, 18, 32) { clearCompose() }, 32)
        root.addView(replyBar, lp())
        uploadBar = UploadBar(this)
        root.addView(uploadBar, lp())

        cmdBox = vertical().apply { setBackgroundColor(Palette.PANEL); setPadding(dp(6), dp(4), dp(6), dp(4)); gone() }
        root.addView(cmdBox, lp())
        val composer = horizontal().apply { setPadding(dp(8), dp(8), dp(8), dp(10)) }
        composer.addIcon(iconButton(R.drawable.ic_add, "send a picture, video, voice message, file or poll", Palette.WHITE, 22, 40) { attach() }.apply { background = pressable(oval(Palette.PANEL)) })
        val box = horizontal().apply { background = rounded(Palette.FIELD, dp(22).toFloat()); setPadding(dp(14), 0, dp(4), 0) }
        input = EditText(this).apply {
            background = null; setTextColor(Palette.WHITE); setHintTextColor(Palette.TEXT_MUTED); typeface = Fonts.regular(this@ChatActivity)
            textSize = 15f * prefs.textScale; maxLines = 5; setPadding(0, dp(10), 0, dp(10))
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            if (prefs.enterSends) { imeOptions = EditorInfo.IME_ACTION_SEND; inputType = inputType and android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE.inv(); setRawInputType(android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES) }
            setOnEditorActionListener { _, id, ev -> if (id == EditorInfo.IME_ACTION_SEND || (ev?.keyCode == KeyEvent.KEYCODE_ENTER && prefs.enterSends)) { send(); true } else false }
        }
        input.onChange { typed() }
        input.twemoji()
        box.addView(input, lp(0, WRAP, 1f))
        box.addIcon(iconButton(R.drawable.ic_mood, "emoji", Palette.TEXT_DIM, 22, 38) { emoji() }, 38)
        composer.addView(box, lp(0, WRAP, 1f).margins(l = dp(8), r = dp(8)))
        composer.addIcon(iconButton(R.drawable.ic_send, "send", Palette.ON_ACCENT, 20, 42) { send() }.apply { background = pressable(oval(Palette.ACCENT)) }, 42)
        root.addView(composer, lp())
        setContentView(root)
        window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)

        header()
        input.hint = if (cid != null) "send something in #${channel()?.name ?: ""}..." else "message ${State.user(dmWith!!).name}..."
        intent.getStringExtra("share")?.let { input.setText(it) }
    }

    override fun onStart() {
        super.onStart()
        State.listen(onState)
        State.openConv = convId; State.unread.remove(convId); Notifier.clear(this, convId)
        val c = State.conv(convId)
        if (!c.loaded) loadHistory(null) else reload(stick = true)
        listView.postDelayed(tick, 2000); listView.postDelayed(voiceTick, 500)
        Net.onState(onNet); conn()
    }

    private fun conn() {
        val line = Errors.connectionLine(this)
        connBar.gone(line == null); connBar.text = line ?: ""
        connBar.setBackgroundColor(if (Net.state == Net.St.OFFLINE) Palette.RED else Palette.IDLE)
    }

    override fun onStop() {
        super.onStop(); State.unlisten(onState); listView.removeCallbacks(tick); listView.removeCallbacks(voiceTick); Net.offState(onNet)
        stopRecording(false)
        if (State.openConv == convId) State.openConv = null
        State.fire("dms"); State.fire("servers")
    }

    private fun server(): Server? = cid?.let { State.serverOfChannel(it) }

    private fun channel(): Channel? = cid?.let { id -> State.serverOfChannel(id)?.channels?.firstOrNull { it.id == id } }

    private fun header() {
        if (cid != null) {
            val s = State.serverOfChannel(cid!!); val ch = channel()
            if (s == null || ch == null) { headerTitle.text = "channel"; headerSub.text = "you're not in this server anymore"; return }
            headerTitle.text = "#${ch.name} - ${s.onlineCount()} online"
            headerSub.text = ch.topic.ifBlank { s.name }
        } else {
            val u = State.user(dmWith!!)
            headerTitle.text = u.name
            headerSub.text = "@${u.u} · " + HomeActivity.statusWord(u.status)
        }
    }

    private fun titleTapped() {
        if (dmWith != null) Sheets.profile(this, dmWith!!)
        else { val s = State.serverOfChannel(cid!!) ?: return; val ch = channel() ?: return
            if (s.can("manage_channels") || s.owner == State.myName) ServerSettingsActivity.channelMenu(this, s, ch) else if (ch.topic.isNotBlank()) dialog().setTitle("#${ch.name}").setMessage(ch.topic).setPositiveButton("ok", null).show() else ServerSettingsActivity.channelMenu(this, s, ch) }
    }

    private fun loadHistory(before: String?) {
        val c = State.conv(convId)
        if (c.loading) return
        c.loading = true
        val (t, kv) = if (dmWith != null) "dm_history" to ("with" to dmWith) else "ch_history" to ("cid" to cid)
        Net.call(t, kv, "before" to before) { d, err ->
            c.loading = false
            if (d == null) { if (err != null && before == null) Errors.show(this, err, "couldn't load messages") { loadHistory(before) }; return@call }
            val got = d.getJSONArray("msgs").objects().map { Msg.from(it) }
            if (before == null) { c.msgs.clear(); c.msgs.addAll(got) } else c.msgs.addAll(0, got)
            c.more = d.optBoolean("more"); c.loaded = true
            if (before == null) reload(stick = true) else {
                val firstVisible = listView.firstVisiblePosition
                reload(stick = false)
                listView.setSelection(firstVisible + got.size)
            }
        }
    }

    private fun loadMore() { val c = State.conv(convId); if (c.loaded && c.more && !c.loading && c.msgs.isNotEmpty()) loadHistory(c.msgs.first().id) }

    private fun reload(stick: Boolean) {
        rows.clear(); rows.addAll(State.conv(convId).msgs)
        adapter.notifyDataSetChanged()
        if (stick) listView.post { listView.setSelection(adapter.count - 1) }
    }

    private fun showTyping() {
        if (!prefs.showTyping) { typingLine.gone(); return }
        val names = State.typingNames(convId).map { State.user(it).name }
        typingLine.gone(names.isEmpty())
        typingLine.text = when (names.size) { 0 -> ""; 1 -> "${names[0]} is saying something..."; 2 -> "${names[0]} and ${names[1]} are saying something..."; else -> "a few people are saying something..." }
    }

    // ---- slash commands ----
    /** While you type a / command, shows the commands you can use here, from turnip and the bots in this chat. */
    private fun slash() {
        val t = input.text.toString()
        if (!t.startsWith("/") || t.contains(' ') || t.contains('\n') || editing != null) { cmdBox.gone(); return }
        val list = cmds
        if (list == null || System.currentTimeMillis() - cmdsAt > 60_000) {
            cmdsAt = System.currentTimeMillis()
            Net.call("bot_commands", "conv" to convId) { d, _ -> cmds = d?.optJSONArray("commands")?.objects() ?: emptyList(); slash() }
            if (list == null) return
        }
        val q = t.removePrefix("/").lowercase()
        val hits = list.filter { it.optString("name").startsWith(q) }.take(30)
        cmdBox.removeAllViews()
        if (hits.isEmpty()) { cmdBox.gone(); return }
        val inner = vertical()
        for (c in hits) {
            val name = c.optString("name")
            val r = horizontal().apply {
                gravity = Gravity.CENTER_VERTICAL; setPadding(dp(8), dp(7), dp(8), dp(7)); background = pressable(rounded(0, dp(10).toFloat())); isClickable = true
                setOnClickListener { input.setText("/$name "); input.setSelection(input.text.length); cmdBox.gone() }
            }
            r.addView(AvatarView(this).apply { user = State.users[c.optString("bot")] ?: User(c.optString("bot"), c.optString("botName"), bot = true) }, lp(dp(26), dp(26)))
            val col = vertical()
            col.addView(label("/$name" + c.optString("args").let { if (it.isNotBlank()) " $it" else "" }, 13.5f, Fonts.monoBold(this)), lp())
            col.addView(label(c.optString("botName") + " · " + c.optString("desc"), 12f, Fonts.regular(this), Palette.TEXT_MUTED).apply { setSingleLine(); ellipsize = TextUtils.TruncateAt.END }, lp())
            r.addView(col, lp(0, WRAP, 1f).margins(l = dp(10)))
            inner.addView(r, lp())
        }
        cmdBox.addView(ScrollView(this).apply { addView(inner) }, lp(MATCH, if (hits.size > 4) dp(220) else WRAP))
        cmdBox.gone(false)
    }

    private fun typed() {
        slash()
        if (!prefs.sendTyping || input.text.isEmpty()) return
        val now = System.currentTimeMillis()
        if (now - lastTypingSent < 3500) return
        lastTypingSent = now
        if (dmWith != null) Net.call("typing", "to" to dmWith) else Net.call("typing", "cid" to cid)
    }

    private fun clearCompose() { replyTo = null; editing = null; replyBar.gone(); if (input.tag == "edit") { input.setText(""); input.tag = null } }

    private fun send(img: String? = null, sticker: Sticker? = null, poll: JSONObject? = null, att: AttRef? = null) {
        val text = if (sticker != null || poll != null || att != null) "" else input.text.toString().trim()
        if (text.isEmpty() && img == null && sticker == null && poll == null && att == null) return
        editing?.let { m ->
            Net.call("msg_edit", "conv" to convId, "id" to m.id, "text" to text) { _, err -> if (err != null) toast(err) }
            input.setText(""); clearCompose(); return
        }
        val nonce = Keys.nonce()
        val local = Msg("local-$nonce", State.myName, text, System.currentTimeMillis(), img, img != null, 0, replyTo?.id, nonce, pending = true, sticker = sticker, att = att,
            poll = poll?.let { Poll(it.optString("q"), it.getJSONArray("opts").strings(), it.optBoolean("multi"), System.currentTimeMillis() + it.optInt("hours") * 3_600_000L, emptyMap()) })
        State.conv(convId).let { if (it.loaded) it.msgs.add(local) }
        reload(stick = true)
        val p = JSONObject().put("text", text).put("nonce", nonce)
        if (img != null) p.put("img", img)
        if (sticker != null) p.put("sticker", sticker.id)
        if (poll != null) p.put("poll", poll)
        if (att != null) p.put("att", att.id)
        replyTo?.let { p.put("replyTo", it.id) }
        if (dmWith != null) p.put("to", dmWith) else p.put("cid", cid)
        if (sticker == null && poll == null && att == null) input.setText("")
        cmdBox.gone()
        clearCompose()
        Net.call(if (dmWith != null) "dm_send" else "ch_send", p) { d, err ->
            val msgs = State.conv(convId).msgs
            if (d == null) {
                msgs.remove(local); reload(false)
                if (text.isNotEmpty() && input.text.isEmpty()) input.setText(text)
                val again: (() -> Unit)? = if (text.isEmpty()) ({ send(img, sticker, poll, att) }) else null
                Errors.show(this, err, "couldn't send that", again); return@call
            }
            if (d.optBoolean("cmd")) { msgs.removeAll { it.id == local.id }; reload(stick = true); return@call }
            val m = Msg.from(d.getJSONObject("msg")); State.addMsg(convId, m)
            msgs.removeAll { it.id == local.id }
            if (dmWith != null) { State.dmLast[dmWith!!] = m }
            reload(stick = true)
        }
    }

    // ---- pictures ----
    private fun pickImage() {
        val i = Intent(Intent.ACTION_GET_CONTENT).setType("image/*").addCategory(Intent.CATEGORY_OPENABLE)
        try { startActivityForResult(Intent.createChooser(i, "send a picture"), REQ_IMG) } catch (e: Exception) { toast("no app found to pick a picture") }
    }

    @Deprecated("framework callback")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (Att.onSaveResult(this, requestCode, resultCode, data)) return
        val uri = data?.data ?: return
        if (resultCode == RESULT_OK && requestCode == REQ_VIDEO) { prepareVideo(uri); return }
        if (resultCode == RESULT_OK && requestCode == REQ_FILE) { prepareFile(uri); return }
        if (requestCode == REQ_IMG && resultCode == RESULT_OK && PhotoEditorActivity.maybeEdit(this, requestCode, uri, "free", "edit before sending")) return
        if ((requestCode == REQ_IMG || requestCode == REQ_IMG + 1000) && resultCode == RESULT_OK) {
            val b64 = Images.encode(this, uri, 1280, 290_000)
            if (b64 == null) toast("couldn't read that picture") else send(b64)
        }
    }

    // ---- emoji and stickers ----
    private fun emoji() {
        val list = "😀 😂 🥲 😊 😍 😎 🤔 😴 😭 😡 🥺 😳 🤯 🥳 😇 🤡 👍 👎 👏 🙏 💪 👀 🫡 🤝 ❤️ 💜 💚 💛 🔥 ✨ ⭐ 🎉 🎮 🎧 🍕 🍔 🥔 🌱 🐸 🐱 🐶 💀 👻 🤖 ✅ ❌ ❓ 💯".split(" ")
        val s = server()
        val customs = Rich.emojisFor(s)
        val stickers = (if (s != null) listOf(s) else State.servers.values.toList()).flatMap { it.stickers }.distinctBy { it.id }
        val canSticker = s == null || s.can("use_stickers")
        val box = vertical().apply { setPadding(dp(10), dp(4), dp(10), dp(10)) }
        val tabs = horizontal().apply { setPadding(dp(4), 0, dp(4), dp(8)) }
        val page = FrameLayout(this)
        box.addView(android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(tabs) }, lp())
        box.addView(page, lp(MATCH, dp(320)))
        val d = Sheets.sheet(this, box)
        fun insert(t: String) { val at = input.selectionStart.coerceAtLeast(0); input.text.insert(at, t); d.dismiss(); showKeyboard(input) }
        fun grid(cols: Int) = GridLayout(this).apply { columnCount = cols }
        fun scroll(v: View) = ScrollView(this).apply { addView(v) }
        fun cell(r: Int) = pressable(rounded(0, dp(r).toFloat()))
        val pages = linkedMapOf<String, () -> View>()
        val recent = prefs.recentEmoji
        fun pickEmoji(e: String) { prefs.addRecentEmoji(e); insert(e) }
        if (EmojiSet.loaded && prefs.turnipEmoji) pages["emoji"] = { emojiPage(recent) { pickEmoji(it) } }
        else pages["emoji"] = { scroll(grid(8).also { g -> for (e in (recent + list).distinct()) g.addView(label(e, 24f).apply {
            gravity = Gravity.CENTER; setPadding(dp(6), dp(6), dp(6), dp(6)); isClickable = true; background = cell(10); setOnClickListener { pickEmoji(e) } }) }) }
        if (customs.isNotEmpty() && prefs.customEmojis) pages[if (s != null) "server" else "my servers"] = { scroll(grid(6).also { g ->
            for ((name, id) in customs) g.addView(ImageView(this).apply {
                setPadding(dp(8), dp(8), dp(8), dp(8)); contentDescription = ":$name:"; isClickable = true; background = cell(10)
                Assets.get(this@ChatActivity, id) { b -> if (b != null) setImageBitmap(b) }
                setOnClickListener { insert(":$name: ") }
                setOnLongClickListener { toast(":$name:"); true }
            }, GridLayout.LayoutParams().apply { width = dp(48); height = dp(48) })
        }) }
        fun stickerGrid(items: List<Sticker>, builtin: Boolean) = scroll(grid(4).also { g ->
            for (st in items) g.addView(ImageView(this).apply {
                setPadding(dp(6), dp(6), dp(6), dp(6)); contentDescription = st.name; isClickable = true; background = cell(12)
                if (builtin) Stickers.show(this, st.id, false) else Assets.get(this@ChatActivity, st.id) { b -> if (b != null) setImageBitmap(b) }
                setOnClickListener { d.dismiss(); send(sticker = st) }
                setOnLongClickListener { toast(st.name); true }
            }, GridLayout.LayoutParams().apply { width = dp(78); height = dp(78) })
        })
        val noStickers: () -> View = { label("you can't use stickers in this server.", 13f, Fonts.regular(this), Palette.TEXT_MUTED).apply { setPadding(dp(8), dp(16), dp(8), dp(8)) } }
        if (stickers.isNotEmpty() && prefs.showStickers) pages["stickers"] = { if (!canSticker) noStickers() else stickerGrid(stickers.map { Sticker(it.id, it.name) }, false) }
        if (prefs.showStickers) for (pk in Stickers.packs(this)) pages[pk.title] = { if (!canSticker) noStickers() else stickerGrid(pk.items, true) }
        fun show(k: String) {
            page.removeAllViews(); page.addView(pages[k]!!(), flp(MATCH, MATCH))
            for (i in 0 until tabs.childCount) { val t = tabs.getChildAt(i) as TextView; val on = t.tag == k
                t.background = rounded(if (on) Palette.ACCENT else Palette.PANEL, dp(16).toFloat()); t.setTextColor(if (on) Palette.ON_ACCENT else Palette.TEXT_DIM) }
            Motion.pop(page)
        }
        for (k in pages.keys) tabs.addView(label(k, 13f, Fonts.bold(this)).apply {
            tag = k; setPadding(dp(14), dp(7), dp(14), dp(7)); isClickable = true; setOnClickListener { show(k) }
        }, lp(WRAP, WRAP).margins(r = dp(6)))
        show(pages.keys.first())
    }

    /** turnip's own emoji: a search box, category chips and a scrolling grid of pictures. */
    private fun emojiPage(recent: List<String>, pick: (String) -> Unit): View {
        val v = vertical()
        val search = field("search emoji").apply { textSize = 14f }
        v.addView(search, lp().margins(b = dp(6)))
        val chips = horizontal()
        v.addView(android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(chips) }, lp().margins(b = dp(6)))
        val items = ArrayList<Pair<String, String?>>() // text to file
        val size = dp(36)
        val gv = android.widget.GridView(this).apply {
            numColumns = android.widget.GridView.AUTO_FIT; columnWidth = dp(44); stretchMode = android.widget.GridView.STRETCH_COLUMN_WIDTH
            selector = android.graphics.drawable.ColorDrawable(0); isVerticalScrollBarEnabled = false
        }
        val ad = object : android.widget.BaseAdapter() {
            override fun getCount() = items.size
            override fun getItem(i: Int) = items[i]
            override fun getItemId(i: Int) = i.toLong()
            override fun getView(i: Int, cv: View?, parent: android.view.ViewGroup): View {
                val iv = (cv as? ImageView) ?: ImageView(this@ChatActivity).apply {
                    layoutParams = android.widget.AbsListView.LayoutParams(MATCH, dp(44)); setPadding(dp(4), dp(4), dp(4), dp(4)); background = pressable(rounded(0, dp(10).toFloat()))
                }
                val (t, f) = items[i]
                iv.contentDescription = t
                iv.setImageBitmap(f?.let { EmojiSet.bitmap(this@ChatActivity, it, size) })
                return iv
            }
        }
        gv.adapter = ad
        gv.setOnItemClickListener { _, _, i, _ -> pick(items[i].first) }
        gv.setOnItemLongClickListener { _, _, i, _ -> EmojiSet.nameOf(items[i].first)?.let { toast(":$it:") }; true }
        v.addView(gv, lp(MATCH, 0, 1f))
        var cat: String? = if (recent.isNotEmpty()) "recent" else EmojiSet.CATEGORIES.first().first
        fun fill() {
            items.clear()
            val q = search.text.toString()
            if (q.isNotBlank()) for (e in EmojiSet.pick(null, q)) items.add(e.text to e.file)
            else if (cat == "recent") for (e in recent) items.add(e to EmojiSet.fileOf(e))
            else for (e in EmojiSet.pick(cat)) items.add(e.text to e.file)
            ad.notifyDataSetChanged(); gv.setSelection(0)
            for (i in 0 until chips.childCount) { val c = chips.getChildAt(i); val on = c.tag == cat && q.isBlank()
                c.background = rounded(if (on) Palette.CHIP_ON else 0, dp(14).toFloat()) }
        }
        val all = (if (recent.isNotEmpty()) listOf("recent" to "recent") else emptyList()) + EmojiSet.CATEGORIES
        for ((key, short) in all) {
            val first = if (key == "recent") recent.firstOrNull() else EmojiSet.pick(key).firstOrNull()?.text
            chips.addView(ImageView(this).apply {
                tag = key; contentDescription = short; setPadding(dp(6), dp(6), dp(6), dp(6)); isClickable = true
                first?.let { f -> EmojiSet.fileOf(f)?.let { setImageBitmap(EmojiSet.bitmap(this@ChatActivity, it, dp(24))) } }
                setOnClickListener { cat = key; if (search.text.isNotEmpty()) search.setText("") else fill() }
            }, lp(dp(36), dp(36)).margins(r = dp(2)))
        }
        search.onChange { fill() }
        fill()
        return v
    }

    // ---- search and pins (both ask the server, so older messages are found too) ----
    private fun msgList(box: LinearLayout, msgs: List<Msg>, empty: String, d: () -> android.app.Dialog?) {
        if (msgs.isEmpty()) { box.addView(label(empty, 13f, Fonts.regular(this), Palette.TEXT_MUTED).apply { setPadding(dp(4), dp(14), dp(4), dp(14)) }, lp()); return }
        for (m in msgs) {
            val row = vertical().apply { setPadding(dp(12), dp(10), dp(12), dp(10)); background = pressable(rounded(Palette.PANEL, dp(12).toFloat())); isClickable = true }
            val head = horizontal()
            head.addView(label(State.user(m.from).name, 13.5f, Fonts.bold(this)), lp(WRAP, WRAP))
            head.addView(label(Time.ago(m.ts), 11f, Fonts.regular(this), Palette.TEXT_MUTED), lp(WRAP, WRAP).margins(l = dp(8)))
            row.addView(head, lp())
            row.addView(label(preview(m), 13.5f, Fonts.regular(this), Palette.TEXT_DIM).apply { maxLines = 4; ellipsize = TextUtils.TruncateAt.END }, lp().margins(t = dp(3)))
            row.setOnClickListener { d()?.dismiss(); jumpTo(m) }
            box.addView(row, lp().margins(b = dp(6)))
        }
    }

    private fun preview(m: Msg) = when {
        m.poll != null -> "poll: " + m.poll.q
        m.text.isNotBlank() -> m.text
        m.sticker != null -> "sticker: " + m.sticker.name
        m.hasImg -> "a picture"
        m.att != null -> Att.word(m) ?: "a file"
        else -> "a message"
    }

    /** Scrolls to a message if it's loaded, or shows it on its own. */
    private fun jumpTo(m: Msg) {
        val i = rows.indexOfFirst { it.id == m.id }
        if (i >= 0) { listView.setSelection(i + 1); return }
        dialog().setTitle(State.user(m.from).name + " · " + Time.ago(m.ts)).setMessage(preview(m)).setPositiveButton("ok", null).show()
    }

    private fun search() {
        val box = vertical().apply { setPadding(dp(16), dp(16), dp(16), dp(16)) }
        box.addView(label("search this chat", 18f, Fonts.bold(this)), lp().margins(b = dp(10)))
        val q = field("words to find")
        val from = field("from someone (a username, optional)")
        box.addView(q, lp().margins(b = dp(6))); box.addView(from, lp().margins(b = dp(8)))
        val go = primaryButton("search")
        box.addView(go, lp().margins(b = dp(10)))
        val results = vertical()
        box.addView(results, lp())
        var d: android.app.Dialog? = null
        go.setOnClickListener {
            Net.call("msg_search", "conv" to convId, "q" to q.text.toString().trim(), "from" to from.text.toString().trim()) { r, err ->
                if (r == null) { toast(err ?: "couldn't search"); return@call }
                results.removeAllViews()
                val msgs = r.getJSONArray("msgs").objects().map { Msg.from(it) }
                val total = r.optInt("total")
                if (msgs.isNotEmpty()) results.addView(label(if (total > msgs.size) "the newest ${msgs.size} of $total matches" else "$total ${if (total == 1) "match" else "matches"}", 12f, Fonts.bold(this), Palette.TEXT_MUTED), lp().margins(b = dp(6)))
                msgList(results, msgs, "nothing matches that.") { d }
                Motion.stagger(results)
            }
        }
        d = Sheets.sheet(this, box)
        showKeyboard(q)
    }

    private fun canPin() = cid == null || server()?.can("manage_messages") == true

    private fun pins() {
        val box = vertical().apply { setPadding(dp(16), dp(16), dp(16), dp(16)) }
        box.addView(label("pinned messages", 18f, Fonts.bold(this)), lp().margins(b = dp(10)))
        val list = vertical(); box.addView(list, lp())
        list.addView(label("loading...", 13f, Fonts.regular(this), Palette.TEXT_MUTED), lp())
        var d: android.app.Dialog? = null
        d = Sheets.sheet(this, box)
        Net.call("pins", "conv" to convId) { r, err ->
            list.removeAllViews()
            if (r == null) { list.addView(label(err ?: "couldn't load pins", 13f, Fonts.regular(this), Palette.TEXT_MUTED), lp()); return@call }
            msgList(list, r.getJSONArray("msgs").objects().map { Msg.from(it) }, if (canPin()) "nothing pinned yet. long-press a message to pin it." else "nothing pinned yet.") { d }
        }
    }

    // ---- pictures and polls ----
    private fun attach() {
        val box = vertical().apply { setPadding(dp(12), dp(14), dp(12), dp(14)) }
        var d: android.app.Dialog? = null
        box.addView(label("send something", 16f, Fonts.bold(this)), lp().margins(l = dp(10), b = dp(4)))
        box.addView(label("videos, voice messages and files are locked on your phone, so only this chat can open them.", 12f, Fonts.regular(this), Palette.TEXT_MUTED), lp().margins(l = dp(10), r = dp(10), b = dp(8)))
        box.addView(sheetRow(R.drawable.ic_image, "send a picture") { d?.dismiss(); pickImage() }, lp())
        box.addView(sheetRow(R.drawable.ic_videocam, "send a video · up to 3 minutes") { d?.dismiss(); pickVideo() }, lp())
        box.addView(sheetRow(R.drawable.ic_mic, "record a voice message") { d?.dismiss(); recordVoice() }, lp())
        box.addView(sheetRow(R.drawable.ic_attach_file, "send a file · up to 15 MB") { d?.dismiss(); pickFile() }, lp())
        box.addView(sheetRow(R.drawable.ic_poll, "make a poll") { d?.dismiss(); makePoll() }, lp())
        d = Sheets.sheet(this, box)
    }

    // ---- videos, voice messages and files ----
    private fun pickVideo() {
        val i = Intent(Intent.ACTION_GET_CONTENT).setType("video/*").addCategory(Intent.CATEGORY_OPENABLE)
        try { startActivityForResult(Intent.createChooser(i, "send a video"), REQ_VIDEO) } catch (e: Exception) { toast("no app found to pick a video") }
    }

    private fun pickFile() {
        val i = Intent(Intent.ACTION_GET_CONTENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE)
        try { startActivityForResult(Intent.createChooser(i, "send a file"), REQ_FILE) } catch (e: Exception) { toast("no app found to pick a file") }
    }

    private fun prepareVideo(uri: Uri) {
        val probe = Compress.probe(this, uri)
        if (probe == null) { Errors.show(this, "turnip couldn't read that video", "couldn't send that video"); return }
        val note = if (probe.durMs > Compress.MAX_MS) " (the first 3 minutes)" else ""
        val out = File(Att.dir(this), "vid-" + Keys.nonce() + ".mp4")
        var stopped = false
        uploadBar.set("shrinking your video$note...", 0f)
        uploadBar.onCancel = { stopped = true; Compress.cancel(); out.delete(); uploadBar.hide() }
        Compress.video(this, uri, out, { p -> if (!stopped) uploadBar.set("shrinking your video$note · ${(p * 100).toInt()}%", p) }) { f, err ->
            if (stopped) return@video
            if (f != null && f.length() in 1..Att.MAX_PLAIN) { sendAtt("video", f, Att.videoMeta(f, "video.mp4")); return@video }
            f?.delete()
            // the phone couldn't shrink it: send the original if it's small and short enough
            if (probe.durMs > Compress.MAX_MS) { uploadBar.hide(); Errors.show(this, err ?: "that video is too long. videos can be up to 3 minutes.", "couldn't send that video"); return@video }
            Att.copyIn(this, uri) { cf, name, mime, cerr ->
                if (cf == null) { uploadBar.hide(); Errors.show(this, if (cerr?.contains("too big") == true) "this phone couldn't shrink that video, and it's over 15 MB." else (err ?: cerr), "couldn't send that video"); return@copyIn }
                sendAtt("video", cf, Att.videoMeta(cf, name).put("mime", mime))
            }
        }
    }

    private fun prepareFile(uri: Uri) {
        uploadBar.set("reading your file...", null); uploadBar.onCancel = { uploadBar.hide() }
        Att.copyIn(this, uri) { f, name, mime, err ->
            if (f == null) { uploadBar.hide(); Errors.show(this, err, "couldn't send that file"); return@copyIn }
            sendAtt("file", f, JSONObject().put("name", name).put("mime", mime).put("bytes", f.length()))
        }
    }

    /** Locks and uploads a file, then sends the message that points at it. */
    private fun sendAtt(kind: String, file: File, meta: JSONObject) {
        val tag = "up-" + Keys.nonce()
        val what = when (kind) { "video" -> "video"; "voice" -> "voice message"; else -> meta.optString("name", "file") }
        var stopped = false
        uploadBar.set("locking and sending your $what...", 0f)
        uploadBar.onCancel = { stopped = true; Att.cancel(tag); uploadBar.hide() }
        Att.upload(this, convId, kind, file, meta, tag, { p -> if (!stopped) uploadBar.set("sending your $what · ${(p * 100).toInt()}% of ${Att.sizeText(file.length())}", p) }) { id, err ->
            if (stopped || err == "cancelled") return@upload
            uploadBar.hide()
            if (id == null) { Errors.show(this, err, "couldn't send your $what") { sendAtt(kind, file, meta) }; return@upload }
            file.delete()
            send(att = AttRef(id, kind, file.length()))
        }
    }

    private fun recordVoice() {
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO), REQ_MIC); return
        }
        if (Rtc.inDmCall || Voice.channelId != null) { toast("leave your call first to record a voice message"); return }
        val out = File(Att.dir(this), "rec-" + Keys.nonce() + ".m4a")
        val r = try {
            @Suppress("DEPRECATION") android.media.MediaRecorder().apply {
                setAudioSource(android.media.MediaRecorder.AudioSource.MIC)
                setOutputFormat(android.media.MediaRecorder.OutputFormat.MPEG_4)
                setAudioEncoder(android.media.MediaRecorder.AudioEncoder.AAC)
                setAudioEncodingBitRate(48_000); setAudioSamplingRate(44_100); setAudioChannels(1)
                setMaxDuration(5 * 60_000); setOutputFile(out.absolutePath); prepare(); start()
            }
        } catch (e: Exception) { out.delete(); Errors.show(this, "your microphone is busy or turned off", "couldn't record"); return }
        recorder = r
        val started = System.currentTimeMillis()
        val box = vertical().apply { setPadding(dp(16), dp(4), dp(16), dp(16)); gravity = Gravity.CENTER_HORIZONTAL }
        box.addView(label("recording a voice message", 16f, Fonts.bold(this)), lp(WRAP, WRAP))
        val dot = View(this).apply { background = oval(Palette.RED) }
        val clock = label("0:00", 34f, Fonts.monoBold(this))
        box.addView(horizontal().apply { gravity = Gravity.CENTER_VERTICAL; addView(dot, lp(dp(14), dp(14))); addView(clock, lp(WRAP, WRAP).margins(l = dp(10))) }, lp(WRAP, WRAP).margins(t = dp(14), b = dp(4)))
        box.addView(label("up to 5 minutes", 12f, Fonts.regular(this), Palette.TEXT_MUTED), lp(WRAP, WRAP).margins(b = dp(14)))
        var d: android.app.Dialog? = null
        var sent = false
        val ticker = object : Runnable { override fun run() {
            if (recorder !== r) return
            val ms = System.currentTimeMillis() - started; clock.text = Att.durText(ms); dot.alpha = if ((ms / 500) % 2 == 0L) 1f else 0.3f
            if (ms >= 5 * 60_000) { sent = true; d?.dismiss(); finishRecording(r, out, ms) } else clock.postDelayed(this, 250)
        } }
        clock.post(ticker)
        val row = horizontal()
        row.addView(secondaryButton("cancel").apply { setOnClickListener { d?.dismiss() } }, lp(0, WRAP, 1f).margins(r = dp(8)))
        row.addView(primaryButton("send").apply { setOnClickListener { sent = true; d?.dismiss(); finishRecording(r, out, System.currentTimeMillis() - started) } }, lp(0, WRAP, 1f))
        box.addView(row, lp())
        d = Sheets.sheet(this, box)
        d.setOnDismissListener { if (!sent && recorder === r) { stopRecording(false); out.delete() } }
    }

    private fun finishRecording(r: android.media.MediaRecorder, out: File, ms: Long) {
        if (recorder !== r) return
        if (!stopRecording(true) || ms < 700) { out.delete(); toast("that was too short to send"); return }
        sendAtt("voice", out, JSONObject().put("name", "voice message.m4a").put("mime", "audio/mp4").put("dur", ms))
    }

    /** Stops the recorder. Gives false if nothing usable was recorded. */
    private fun stopRecording(keep: Boolean): Boolean {
        val r = recorder ?: return false; recorder = null
        val ok = try { r.stop(); true } catch (e: RuntimeException) { false }
        try { r.release() } catch (_: Exception) {}
        return ok && keep
    }

    private fun attTitle(m: Msg) = State.user(m.from).name + " · " + Time.clock(m.ts, prefs.time24)

    /** How a video, voice message or file looks in the chat. */
    private fun attView(m: Msg, a: AttRef): View {
        val card = vertical().apply { background = rounded(Palette.PANEL, dp(12).toFloat(), Palette.CARD_BORDER, dp(1)); setOnLongClickListener { menu(m); true } }
        if (m.pending) {
            card.setPadding(dp(12), dp(10), dp(12), dp(10))
            card.addView(label("sending your ${Att.word(m)?.removePrefix("a ") ?: "file"}...", 13f, Fonts.regular(this), Palette.TEXT_DIM), lp(WRAP, WRAP))
            return card
        }
        val info = Att.known(a.id)
        val problem = attErr[a.id]
        if (info == null && problem == null) Att.info(this, a.id) { i, err -> if (i == null) attErr[a.id] = err ?: "couldn't open this"; adapter.notifyDataSetChanged() }
        if (problem != null) {
            card.setPadding(dp(12), dp(10), dp(12), dp(10))
            val row = horizontal().apply { gravity = Gravity.CENTER_VERTICAL }
            row.addIcon(icon(if (problem.contains("expired")) R.drawable.ic_schedule else R.drawable.ic_lock, Palette.TEXT_MUTED, 20, 26), 26)
            row.addView(label((Att.word(m) ?: "a file") + " · " + (if (problem.contains("expired")) "expired" else if (problem == Att.WAITING) "waiting for the key" else problem), 13f, Fonts.regular(this), Palette.TEXT_MUTED), lp(0, WRAP, 1f).margins(l = dp(8)))
            card.addView(row, lp(dp(260), WRAP))
            if (problem == Att.WAITING) card.setOnClickListener { toast("this was $problem.", Popup.Kind.INFO) }
            else if (!problem.contains("expired")) card.setOnClickListener { attErr.remove(a.id); adapter.notifyDataSetChanged() }
            return card
        }
        val dl = Att.down[a.id]
        when (a.kind) {
            "video" -> {
                val w = info?.meta?.optInt("w") ?: 0; val h = info?.meta?.optInt("h") ?: 0
                val boxW = dp(240); val boxH = if (w > 0 && h > 0) (boxW * h / w).coerceIn(dp(120), dp(320)) else dp(135)
                val frame = FrameLayout(this).apply { clipToOutline = true; background = rounded(Palette.BLACK, dp(12).toFloat()); isClickable = true
                    setOnClickListener { VideoActivity.open(this@ChatActivity, a.id, attTitle(m)) }
                    setOnLongClickListener { menu(m); true } }
                info?.thumb?.let { frame.addView(ImageView(this).apply { setImageBitmap(it); scaleType = ImageView.ScaleType.CENTER_CROP }, flp(MATCH, MATCH)) }
                frame.addView(FrameLayout(this).apply { background = oval(colorWithAlpha(Palette.BLACK, 160)); addView(icon(R.drawable.ic_play_arrow, Palette.WHITE, 30, 52), flp(MATCH, MATCH)) }, flp(dp(52), dp(52), Gravity.CENTER))
                val tagText = listOfNotNull(info?.dur?.takeIf { it > 0 }?.let { Att.durText(it) }, Att.sizeText(a.size), dl?.let { "${(it * 100).toInt()}%" }).joinToString(" · ")
                frame.addView(label(tagText, 11f, Fonts.bold(this)).apply { setPadding(dp(6), dp(2), dp(6), dp(2)); background = rounded(colorWithAlpha(Palette.BLACK, 170), dp(6).toFloat()) }, flp(WRAP, WRAP, Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, dp(6), dp(6)) })
                frame.addView(icon(R.drawable.ic_lock, colorWithAlpha(Palette.WHITE, 200), 13, 16).apply { contentDescription = "locked to this chat" }, flp(dp(16), dp(16), Gravity.TOP or Gravity.START).apply { setMargins(dp(8), dp(8), 0, 0) })
                card.addView(frame, lp(boxW, boxH))
            }
            "voice" -> {
                card.setPadding(dp(8), dp(6), dp(12), dp(6))
                val row = horizontal().apply { gravity = Gravity.CENTER_VERTICAL }
                val playing = Att.playing == a.id
                row.addView(iconButton(if (playing) R.drawable.ic_pause else R.drawable.ic_play_arrow, if (playing) "pause" else "play", Palette.ON_ACCENT, 22, 38) {
                    Att.toggleVoice(this, a.id) { err -> Errors.show(this, err, "couldn't play that") }
                }.apply { background = pressable(oval(Palette.ACCENT)) }, lp(dp(38), dp(38)))
                val col = vertical()
                val bar = android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 1000; progressDrawable?.setTint(Palette.ACCENT)
                    progress = ((if (playing) Att.voicePosition() else dl ?: 0f) * 1000).toInt() }
                col.addView(bar, lp(dp(150), dp(4)))
                val dur = info?.dur ?: 0
                col.addView(label("voice message" + (if (dur > 0) " · " + Att.durText(dur) else "") + (dl?.let { " · loading" } ?: ""), 11.5f, Fonts.regular(this), Palette.TEXT_MUTED), lp().margins(t = dp(4)))
                row.addView(col, lp(WRAP, WRAP).margins(l = dp(10)))
                card.addView(row, lp(WRAP, WRAP))
            }
            else -> {
                card.setPadding(dp(10), dp(8), dp(8), dp(8)); card.isClickable = true; card.background = pressable(rounded(Palette.PANEL, dp(12).toFloat(), Palette.CARD_BORDER, dp(1)))
                val row = horizontal().apply { gravity = Gravity.CENTER_VERTICAL }
                row.addIcon(icon(R.drawable.ic_description, Palette.ACCENT, 26, 34), 34)
                val col = vertical()
                col.addView(label(info?.name ?: "file", 14f, Fonts.bold(this)).apply { setSingleLine(); ellipsize = TextUtils.TruncateAt.MIDDLE }, lp())
                col.addView(label(Att.sizeText(info?.meta?.optLong("bytes") ?: a.size) + (dl?.let { " · ${(it * 100).toInt()}%" } ?: "") + " · locked to this chat", 11.5f, Fonts.regular(this), Palette.TEXT_MUTED), lp())
                row.addView(col, lp(dp(190), WRAP).margins(l = dp(8)))
                row.addIcon(icon(R.drawable.ic_download, Palette.TEXT_DIM, 20, 28), 28)
                card.addView(row, lp(WRAP, WRAP))
                card.setOnClickListener { fileOptions(a) }
            }
        }
        return card
    }

    private fun fileOptions(a: AttRef) {
        dialog().setTitle(Att.known(a.id)?.name ?: "file").setItems(arrayOf("open on this phone", "save to phone")) { _, i ->
            if (i == 0) Att.openWith(this, a.id) else Att.save(this, a.id)
        }.show()
    }

    private fun openAtt(m: Msg) {
        val a = m.att ?: return
        when (a.kind) {
            "video" -> VideoActivity.open(this, a.id, attTitle(m))
            "voice" -> Att.toggleVoice(this, a.id) { err -> Errors.show(this, err, "couldn't play that") }
            else -> fileOptions(a)
        }
    }

    /** Every video, voice message and file sent in this chat. */
    private fun mediaList() {
        val box = vertical().apply { setPadding(dp(14), dp(6), dp(14), dp(14)) }
        box.addView(label("videos and files", 18f, Fonts.bold(this)), lp().margins(b = dp(4)))
        box.addView(label("locked to this chat. turnip keeps them for a while, then the oldest make room for new ones.", 12f, Fonts.regular(this), Palette.TEXT_MUTED), lp().margins(b = dp(10)))
        val list = vertical(); box.addView(list, lp())
        list.addView(label("loading...", 13f, Fonts.regular(this), Palette.TEXT_MUTED), lp())
        var d: android.app.Dialog? = null
        d = Sheets.sheet(this, box)
        Net.call("att_list", "conv" to convId) { r, err ->
            list.removeAllViews()
            if (r == null) { list.addView(label(Errors.title(Errors.kind(this, err), err ?: "couldn't load them"), 13f, Fonts.regular(this), Palette.TEXT_MUTED), lp()); return@call }
            val msgs = r.getJSONArray("msgs").objects().map { Msg.from(it) }
            if (msgs.isEmpty()) { list.addView(label("nothing sent here yet. tap + to send a video, voice message or file.", 13f, Fonts.regular(this), Palette.TEXT_DIM).apply { setPadding(dp(4), dp(14), dp(4), dp(14)) }, lp()); return@call }
            for (m in msgs) {
                val a = m.att ?: continue
                val row = horizontal().apply { setPadding(dp(12), dp(10), dp(12), dp(10)); gravity = Gravity.CENTER_VERTICAL; background = pressable(rounded(Palette.FIELD, dp(12).toFloat())); isClickable = true }
                row.addIcon(icon(when (a.kind) { "video" -> R.drawable.ic_videocam; "voice" -> R.drawable.ic_mic; else -> R.drawable.ic_description }, Palette.ACCENT, 22, 30), 30)
                val col = vertical()
                val name = label(when (a.kind) { "video" -> "video"; "voice" -> "voice message"; else -> Att.known(a.id)?.name ?: "file" }, 14f, Fonts.bold(this)).apply { setSingleLine(); ellipsize = TextUtils.TruncateAt.MIDDLE }
                if (a.kind == "file" && Att.known(a.id) == null) Att.info(this, a.id) { i, _ -> if (i != null) name.text = i.name }
                col.addView(name, lp())
                col.addView(label(State.user(m.from).name + " · " + Time.ago(m.ts) + " · " + Att.sizeText(a.size), 11.5f, Fonts.regular(this), Palette.TEXT_MUTED), lp())
                row.addView(col, lp(0, WRAP, 1f).margins(l = dp(10)))
                row.addIcon(iconButton(R.drawable.ic_download, "save to phone", Palette.TEXT_DIM, 20, 34) { Att.save(this, a.id) }, 34)
                row.setOnClickListener { d?.dismiss(); openAtt(m) }
                list.addView(row, lp().margins(b = dp(6)))
            }
            Motion.stagger(list)
        }
    }

    private fun where(): String = if (dmWith != null) "DM with " + State.user(dmWith!!).name else "#" + (channel()?.name ?: "") + " in " + (server()?.name ?: "a server")

    private fun sheetRow(res: Int, text: String, color: Int = Palette.WHITE, f: () -> Unit): View = horizontal().apply {
        setPadding(dp(10), dp(12), dp(10), dp(12)); background = pressable(rounded(0, dp(12).toFloat())); isClickable = true
        addIcon(icon(res, color, 22, 30), 30)
        addView(label(text, 15f, Fonts.regular(this@ChatActivity), color), lp(0, WRAP, 1f).margins(l = dp(12)))
        setOnClickListener { f() }
    }

    private fun makePoll() {
        val box = vertical().apply { setPadding(dp(16), dp(16), dp(16), dp(16)) }
        box.addView(label("make a poll", 18f, Fonts.bold(this)), lp().margins(b = dp(10)))
        val q = field("ask a question")
        box.addView(q, lp().margins(b = dp(10)))
        val opts = vertical(); box.addView(opts, lp())
        fun addOpt() { if (opts.childCount < 10) opts.addView(field("answer ${opts.childCount + 1}"), lp().margins(b = dp(6))) }
        addOpt(); addOpt()
        box.addView(secondaryButton("add an answer").apply { setOnClickListener { addOpt(); if (opts.childCount >= 10) gone() } }, lp().margins(b = dp(10)))
        box.addView(label("how long it runs", 12f, Fonts.bold(this), Palette.TEXT_MUTED), lp().margins(b = dp(6)))
        val lengths = listOf(1 to "1 hour", 4 to "4 hours", 24 to "1 day", 72 to "3 days", 168 to "1 week")
        var hours = 24
        val chips = horizontal()
        fun paint() { for (i in 0 until chips.childCount) { val c = chips.getChildAt(i) as TextView; val on = c.tag == hours
            c.background = rounded(if (on) Palette.ACCENT else Palette.PANEL, dp(14).toFloat()); c.setTextColor(if (on) Palette.ON_ACCENT else Palette.TEXT_DIM) } }
        for ((h, t) in lengths) chips.addView(label(t, 12.5f, Fonts.bold(this)).apply { tag = h; setPadding(dp(10), dp(6), dp(10), dp(6)); isClickable = true; setOnClickListener { hours = h; paint() } }, lp(WRAP, WRAP).margins(r = dp(6)))
        box.addView(android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(chips) }, lp().margins(b = dp(10)))
        paint()
        val multi = android.widget.Switch(this).apply { text = "let people pick more than one"; setTextColor(Palette.WHITE); typeface = Fonts.regular(this@ChatActivity) }
        box.addView(multi, lp().margins(b = dp(12)))
        var d: android.app.Dialog? = null
        box.addView(primaryButton("send poll").apply { setOnClickListener {
            val answers = (0 until opts.childCount).map { (opts.getChildAt(it) as EditText).text.toString().trim() }.filter { it.isNotEmpty() }.distinct()
            if (q.text.isBlank()) { toast("give your poll a question"); return@setOnClickListener }
            if (answers.size < 2) { toast("a poll needs at least 2 answers"); return@setOnClickListener }
            d?.dismiss()
            send(poll = JSONObject().put("q", q.text.toString().trim()).put("opts", org.json.JSONArray(answers)).put("hours", hours).put("multi", multi.isChecked))
        } }, lp())
        d = Sheets.sheet(this, box)
        showKeyboard(q)
    }

    private fun pollView(m: Msg, poll: Poll): View {
        val me = State.myName
        val card = vertical().apply { setPadding(dp(12), dp(10), dp(12), dp(10)); background = rounded(Palette.PANEL, dp(12).toFloat(), Palette.CARD_BORDER, dp(1)) }
        card.addView(horizontal().apply {
            addIcon(icon(R.drawable.ic_poll, Palette.ACCENT, 18, 22), 22)
            addView(label(poll.q, 15f, Fonts.bold(this@ChatActivity)), lp(0, WRAP, 1f).margins(l = dp(6)))
        }, lp().margins(b = dp(8)))
        val total = poll.voters.coerceAtLeast(1)
        val mine = poll.mine(me)
        poll.opts.forEachIndexed { i, o ->
            val n = poll.count(i); val picked = i in mine
            val row = vertical().apply {
                setPadding(dp(10), dp(8), dp(10), dp(8)); isClickable = !poll.ended && !m.pending
                background = pressable(rounded(if (picked) colorWithAlpha(Palette.ACCENT, 40) else Palette.FIELD, dp(10).toFloat(), if (picked) Palette.ACCENT else 0, if (picked) dp(1) else 0))
                setOnClickListener {
                    val next = if (poll.multi) (if (picked) mine - i else mine + i) else (if (picked) emptyList() else listOf(i))
                    Net.call("poll_vote", JSONObject().put("conv", convId).put("id", m.id).put("opts", org.json.JSONArray(next))) { _, err -> if (err != null) toast(err) }
                }
            }
            val line = horizontal()
            if (picked) line.addIcon(icon(R.drawable.ic_check, Palette.ACCENT, 16, 20), 20, r = dp(4))
            line.addView(label(o, 14f, Fonts.regular(this)), lp(0, WRAP, 1f))
            line.addView(label("${n * 100 / total}%", 12.5f, Fonts.monoBold(this), Palette.TEXT_DIM), lp(WRAP, WRAP))
            row.addView(line, lp())
            val bar = horizontal().apply { background = rounded(colorWithAlpha(Palette.WHITE, 20), dp(3).toFloat()) }
            bar.addView(View(this).apply { background = rounded(Palette.ACCENT, dp(3).toFloat()) }, lp(0, dp(5), n.toFloat()))
            bar.addView(View(this), lp(0, dp(5), (poll.voters - n).toFloat().coerceAtLeast(if (n == 0) 1f else 0f)))
            row.addView(bar, lp(MATCH, dp(5)).margins(t = dp(6)))
            card.addView(row, lp().margins(b = dp(6)))
        }
        val left = poll.ends - System.currentTimeMillis()
        val ends = if (poll.ended) "poll ended" else if (left < 3_600_000) "ends in ${left / 60_000 + 1}m" else if (left < 86_400_000) "ends in ${left / 3_600_000}h" else "ends in ${left / 86_400_000}d"
        card.addView(label("${poll.voters} ${if (poll.voters == 1) "vote" else "votes"} · $ends" + if (poll.multi) " · pick any" else "", 12f, Fonts.regular(this), Palette.TEXT_MUTED), lp().margins(t = dp(2)))
        card.setOnLongClickListener { menu(m); true }
        return card
    }

    // ---- reactions ----
    private fun react(m: Msg, e: String, on: Boolean? = null) {
        if (m.pending) return
        val p = JSONObject().put("conv", convId).put("id", m.id).put("emoji", e)
        if (on != null) p.put("on", on)
        Net.call("msg_react", p) { _, err -> if (err != null) toast(err) }
    }

    private fun customEmojiName(key: String): String? = server()?.emojis?.firstOrNull { "c:" + it.id == key }?.name

    private fun reactionsRow(m: Msg): View {
        val me = State.myName
        val strip = horizontal()
        for ((e, who) in m.reacts) {
            val mine = me in who
            val chip = horizontal().apply {
                setPadding(dp(8), dp(3), dp(9), dp(3)); isClickable = true
                background = pressable(rounded(if (mine) colorWithAlpha(Palette.ACCENT, 46) else Palette.PANEL, dp(12).toFloat(), if (mine) Palette.ACCENT else Palette.CARD_BORDER, dp(1)))
                setOnClickListener { react(m, e, !mine) }
                setOnLongClickListener {
                    val name = if (e.startsWith("c:")) ":" + (customEmojiName(e) ?: "emoji") + ":" else e
                    dialog().setTitle(name).setItems(who.map { State.user(it).name + "  @" + it }.toTypedArray()) { _, i -> Sheets.profile(this@ChatActivity, who[i], server()) }.show(); true
                }
            }
            if (e.startsWith("c:")) chip.addView(ImageView(this).apply { contentDescription = customEmojiName(e); Assets.get(this@ChatActivity, e.substring(2)) { b -> if (b != null) setImageBitmap(b) } }, lp(dp(18), dp(18)))
            else chip.addView(label(e, 15f), lp(WRAP, WRAP))
            chip.addView(label("${who.size}", 12.5f, Fonts.bold(this), if (mine) Palette.WHITE else Palette.TEXT_DIM), lp(WRAP, WRAP).margins(l = dp(5)))
            strip.addView(chip, lp(WRAP, WRAP).margins(r = dp(5)))
        }
        strip.addView(iconButton(R.drawable.ic_add_reaction, "add a reaction", Palette.TEXT_DIM, 17, 28) { reactionPicker(m) }.apply { background = pressable(rounded(Palette.PANEL, dp(12).toFloat())) }, lp(dp(34), dp(26)))
        return android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(strip) }
    }

    private fun reactionPicker(m: Msg) {
        val box = vertical().apply { setPadding(dp(10), dp(12), dp(10), dp(10)) }
        var d: android.app.Dialog? = null
        val customs = server()?.emojis ?: emptyList()
        if (customs.isNotEmpty() && prefs.customEmojis) {
            val row = horizontal()
            for (e in customs) row.addView(ImageView(this).apply {
                setPadding(dp(6), dp(6), dp(6), dp(6)); contentDescription = ":${e.name}:"; isClickable = true; background = pressable(rounded(0, dp(10).toFloat()))
                Assets.get(this@ChatActivity, e.id) { b -> if (b != null) setImageBitmap(b) }
                setOnClickListener { d?.dismiss(); react(m, "c:" + e.id, true) }
            }, lp(dp(42), dp(42)))
            box.addView(android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(row) }, lp().margins(b = dp(6)))
        }
        if (!EmojiSet.loaded) EmojiSet.load(this)
        box.addView(emojiPage(prefs.recentEmoji) { e -> prefs.addRecentEmoji(e); d?.dismiss(); react(m, e, true) }, lp(MATCH, dp(340)))
        d = Sheets.sheet(this, box)
    }

    // ---- long press menu ----
    private fun menu(m: Msg) {
        if (m.pending || m.sys || m.eph) return
        val mine = m.from == State.myName
        val sv = server()
        val mod = (sv?.can("manage_messages") == true) || State.me?.isOwner == true
        val box = vertical().apply { setPadding(dp(12), dp(14), dp(12), dp(12)) }
        var d: android.app.Dialog? = null
        fun go(f: () -> Unit) { d?.dismiss(); f() }
        if (prefs.showReactions) {
            val quick = horizontal().apply { setPadding(dp(4), 0, dp(4), dp(8)) }
            for (e in prefs.quickReactions) quick.addView(label(e, 24f).apply {
                gravity = Gravity.CENTER; isClickable = true; background = pressable(oval(Palette.PANEL))
                setOnClickListener { go { react(m, e, m.reacts[e]?.contains(State.myName) != true) } }
            }, lp(0, dp(48), 1f).margins(r = dp(4)))
            quick.addView(iconButton(R.drawable.ic_add_reaction, "more reactions", Palette.WHITE, 22, 48) { go { reactionPicker(m) } }.apply { background = pressable(oval(Palette.PANEL)) }, lp(dp(48), dp(48)))
            box.addView(quick, lp())
        }
        box.addView(sheetRow(R.drawable.ic_reply, "reply") { go { replyTo = m; editing = null; replyText.text = "replying to ${State.user(m.from).name}: ${preview(m)}"; replyBar.gone(false); showKeyboard(input) } }, lp())
        box.addView(sheetRow(R.drawable.ic_forward, "forward") { go { forward(m) } }, lp())
        m.att?.let { a ->
            box.addView(sheetRow(R.drawable.ic_download, "save to phone") { go { Att.save(this, a.id) } }, lp())
            if (a.kind == "file") box.addView(sheetRow(R.drawable.ic_description, "open on this phone") { go { Att.openWith(this, a.id) } }, lp())
        }
        val saved = Saved.has(this, m.id)
        box.addView(sheetRow(if (saved) R.drawable.ic_bookmark_remove else R.drawable.ic_bookmark_add, if (saved) "remove from saved" else "save message") { go {
            toast(if (Saved.toggle(this, convId, where(), m)) "saved. find it in your status menu under saved messages." else "removed from saved")
        } }, lp())
        if (m.text.isNotEmpty()) box.addView(sheetRow(R.drawable.ic_content_copy, "copy text") { go { (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("message", m.text)); toast("copied") } }, lp())
        if (canPin()) box.addView(sheetRow(R.drawable.ic_push_pin, if (m.pinned) "unpin" else "pin") { go { Net.call("msg_pin", "conv" to convId, "id" to m.id, "on" to !m.pinned) { _, err -> if (err != null) toast(err) else toast(if (m.pinned) "unpinned" else "pinned") } } }, lp())
        if (mine && m.text.isNotEmpty()) box.addView(sheetRow(R.drawable.ic_edit, "edit") { go { editing = m; replyTo = null; input.tag = "edit"; input.setText(m.text); input.setSelection(input.text.length); replyText.text = "editing your message"; replyBar.gone(false); showKeyboard(input) } }, lp())
        if (m.poll != null && !m.poll.ended && (mine || mod)) box.addView(sheetRow(R.drawable.ic_timer, "end poll now") { go { Net.call("poll_end", "conv" to convId, "id" to m.id) { _, err -> if (err != null) toast(err) } } }, lp())
        box.addView(sheetRow(R.drawable.ic_person, "view profile") { go { Sheets.profile(this, m.from, sv) } }, lp())
        if (mine || mod) box.addView(sheetRow(R.drawable.ic_delete, "delete", Palette.RED) { go {
            val del = { Net.call("msg_delete", "conv" to convId, "id" to m.id) { _, err -> if (err != null) toast(err) } }
            if (prefs.confirmDelete) confirm("delete this message?", "this can't be undone.", "delete", true) { del() } else del()
        } }, lp())
        if (!mine && !State.user(m.from).bot) box.addView(sheetRow(R.drawable.ic_flag, "report", Palette.RED) { go { Reports.open(this, "this message", JSONObject().put("kind", "msg").put("conv", convId).put("id", m.id)) } }, lp())
        d = Sheets.sheet(this, box)
    }

    /** Sends a copy of a message to a friend or a channel. */
    private fun forward(m: Msg) {
        val targets = ArrayList<Pair<String, JSONObject>>()
        for (f in State.friends().sortedBy { it.name.lowercase() }) targets.add("${f.name} (@${f.u})" to JSONObject().put("to", f.u))
        for (s in State.servers.values) if (s.can("send_messages")) for (ch in s.channels) if (!ch.isVoice && (!ch.readonly || s.can("manage_channels"))) targets.add("${s.name} · #${ch.name}" to JSONObject().put("cid", ch.id))
        if (targets.isEmpty()) { toast("add a friend or join a server first"); return }
        dialog().setTitle("forward to").setItems(targets.map { it.first }.toTypedArray()) { _, i ->
            if (m.att != null) {
                val t = targets[i].second
                val tConv = if (t.has("to")) Keys.dmConv(State.myName, t.getString("to")) else "ch:" + t.getString("cid")
                Att.forward(this, m, tConv, t, targets[i].first); return@setItems
            }
            val p = JSONObject(targets[i].second.toString()).put("nonce", Keys.nonce())
            if (m.text.isNotEmpty()) p.put("text", m.text)
            m.img?.let { p.put("img", it) }
            m.sticker?.let { p.put("sticker", it.id) }
            m.poll?.let { p.put("text", "poll: " + it.q + "\n" + it.opts.joinToString("\n") { o -> "• $o" }) }
            if (m.hasImg && m.img == null && m.text.isEmpty()) { toast("that picture hasn't loaded yet"); return@setItems }
            Net.call(if (p.has("to")) "dm_send" else "ch_send", p) { _, err -> if (err != null) Errors.show(this, err, "couldn't forward that") else toast("forwarded to ${targets[i].first}") }
        }.show()
    }

    // ---- the message list ----
    inner class MsgAdapter : BaseAdapter() {
        override fun getCount() = rows.size + 1
        override fun getItem(p: Int): Any? = if (p == 0) null else rows[p - 1]
        override fun getItemId(p: Int) = p.toLong()
        override fun getViewTypeCount() = 2
        override fun getItemViewType(p: Int) = if (p == 0) 0 else 1

        override fun getView(p: Int, convertView: View?, parent: ViewGroup?): View {
            if (p == 0) return startView()
            val m = rows[p - 1]
            val prev = if (p >= 2) rows[p - 2] else null
            val grouped = prev != null && prev.from == m.from && !prev.sys && m.ts - prev.ts < 5 * 60_000 && m.replyTo == null
            return msgView(m, grouped)
        }
    }

    private fun startView(): View {
        val c = State.conv(convId)
        val v = vertical().apply { setPadding(dp(16), dp(24), dp(16), dp(12)) }
        if (c.more || !c.loaded) {
            v.addView(label(if (c.loaded) "scroll up for older messages" else "loading...", 12f, Fonts.regular(this), Palette.TEXT_MUTED).apply { gravity = Gravity.CENTER }, lp())
            return v
        }
        if (cid != null) {
            val ch = channel()
            v.addView(FrameLayout(this).apply { background = oval(Palette.PANEL); addView(icon(R.drawable.ic_tag, Palette.WHITE, 34, 64), flp(MATCH, MATCH)) }, lp(dp(64), dp(64)))
            v.addView(label("the start of #${ch?.name ?: ""}...", 22f, Fonts.bold(this)), lp().margins(t = dp(12)))
            v.addView(label("what will happen here?", 14f, Fonts.regular(this), Palette.TEXT_DIM), lp().margins(t = dp(4)))
        } else {
            val u = State.user(dmWith!!)
            v.addView(AvatarView(this).apply { user = u }, lp(dp(72), dp(72)))
            v.addView(label(u.name, 22f, Fonts.bold(this)), lp().margins(t = dp(12)))
            v.addView(label("this is the start of your chat with @${u.u}.", 14f, Fonts.regular(this), Palette.TEXT_DIM), lp().margins(t = dp(4)))
        }
        return v
    }

    private fun msgView(m: Msg, grouped: Boolean): View {
        val u = State.user(m.from)
        val compact = prefs.compact
        val row = horizontal().apply {
            gravity = Gravity.TOP
            setPadding(dp(14), dp(if (grouped) 1 else if (compact) 6 else 10), dp(14), dp(2))
            alpha = if (m.pending) 0.55f else 1f
            background = pressable(rounded(0, 0f))
            isLongClickable = true
            setOnLongClickListener { menu(m); true }
        }
        val avSize = if (compact) 30 else 40
        if (prefs.showAvatars) {
            if (grouped) row.addView(View(this), lp(dp(avSize), 1))
            else row.addView(AvatarView(this).apply { user = u; isClickable = true; setOnClickListener { Sheets.profile(this@ChatActivity, u.u, server()) } }, lp(dp(avSize), dp(avSize)))
        }
        val col = vertical()
        m.cmd?.let { (who, name) ->
            col.addView(label("↪ " + State.user(who).name + " used /" + name, 12f, Fonts.regular(this), Palette.TEXT_MUTED).apply { setSingleLine(); ellipsize = TextUtils.TruncateAt.END }, lp().margins(b = dp(2)))
        }
        if (m.replyTo != null) {
            val orig = State.conv(convId).msgs.firstOrNull { it.id == m.replyTo }
            col.addView(label("↪ " + (orig?.let { "${State.user(it.from).name}: ${preview(it)}" } ?: "a message that isn't loaded"), 12f, Fonts.regular(this), Palette.TEXT_MUTED).apply { setSingleLine(); ellipsize = TextUtils.TruncateAt.END }, lp().margins(b = dp(2)))
        }
        if (!grouped) {
            val head = horizontal()
            val sv = server()
            val roleCol = if (prefs.roleColors) sv?.roleColor(u.u) else null
            val nameColor = roleCol?.let { parseColor(it, Palette.WHITE) } ?: if (Palette.colorMode) parseColor(u.color, Palette.WHITE) else Palette.WHITE
            head.addView(label(u.name, 15f, Fonts.bold(this), nameColor).apply { setSingleLine(); ellipsize = TextUtils.TruncateAt.END; isClickable = true; setOnClickListener { Sheets.profile(this@ChatActivity, u.u, sv) } }, lp(WRAP, WRAP))
            if (u.isOwner) head.addIcon(icon(R.drawable.ic_crown, Palette.TURNIP_PURPLE, 14, 18).apply { contentDescription = "turnip owner" }, 18, l = dp(4))
            else if (sv != null && sv.owner == u.u) head.addIcon(icon(R.drawable.ic_crown, Palette.YELLOW, 14, 18).apply { contentDescription = "server owner" }, 18, l = dp(4))
            if (u.bot) head.addView(label("BOT", 9.5f, Fonts.monoBold(this), Palette.ON_ACCENT).apply { setPadding(dp(4), dp(1), dp(4), dp(1)); background = rounded(Palette.ACCENT, dp(3).toFloat()) }, lp(WRAP, WRAP).margins(l = dp(6)))
            head.addView(label(if (m.pending) "sending..." else Time.clock(m.ts, prefs.time24), 11f, Fonts.regular(this), Palette.TEXT_MUTED), lp(WRAP, WRAP).margins(l = dp(8)))
            col.addView(head, lp().margins(b = dp(2)))
        }
        if (m.text.isNotEmpty()) {
            val sv = server()
            val big = prefs.bigEmoji && Rich.onlyEmoji(m.text, if (prefs.customEmojis) Rich.emojisFor(sv) else emptyMap())
            val t = label("", if (big) 30f else 15f, Fonts.regular(this)).apply { setLineSpacing(0f, 1.15f); setTextIsSelectable(false) }
            Rich.apply(t, m.text + if (m.edited > 0 && prefs.showEdited) " (edited)" else "", sv, big)
            t.setOnLongClickListener { menu(m); true }
            col.addView(t, lp())
        }
        m.sticker?.let { st ->
            if (!prefs.showStickers) col.addView(label("sticker: ${st.name}", 12.5f, Fonts.regular(this), Palette.TEXT_MUTED), lp())
            else {
                val iv = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_START; contentDescription = "sticker ${st.name}"; setOnLongClickListener { menu(m); true } }
                if (Stickers.isBuiltin(st.id)) { iv.setImageDrawable(null); Stickers.show(iv, st.id, prefs.animateStickers) }
                else Assets.get(this, st.id) { b -> if (b != null) { iv.setImageBitmap(b); Motion.pop(iv) } else iv.setImageDrawable(null) }
                col.addView(iv, lp(dp(150), dp(150)).margins(t = dp(4)))
            }
        }
        if (m.hasImg) {
            if (!prefs.showImages) col.addView(label("picture hidden · turn on pictures in settings", 12f, Fonts.regular(this), Palette.TEXT_MUTED), lp())
            else {
                val bmp = Avatars.bitmap(m.img)
                if (bmp != null) {
                    val iv = ImageView(this).apply {
                        setImageBitmap(bmp); scaleType = ImageView.ScaleType.FIT_START; adjustViewBounds = true
                        maxHeight = dp(280); clipToOutline = true; background = rounded(Palette.PANEL, dp(10).toFloat())
                        setOnClickListener { Images.show(this@ChatActivity, bmp) }
                        setOnLongClickListener { menu(m); true }
                    }
                    col.addView(iv, lp(WRAP, WRAP).margins(t = dp(4)))
                } else col.addView(label("picture", 12f, Fonts.regular(this), Palette.TEXT_MUTED), lp())
            }
        }
        m.att?.let { col.addView(attView(m, it), lp(WRAP, WRAP).margins(t = dp(4))) }
        for (b in m.manual) col.addView(manualCard(b), lp(WRAP, WRAP).margins(t = dp(4)))
        if (m.eph) col.addView(horizontal().apply {
            gravity = Gravity.CENTER_VERTICAL
            addIcon(icon(R.drawable.ic_visibility_off, Palette.TEXT_MUTED, 12, 14), 14)
            addView(label("only you can see this", 11f, Fonts.regular(this@ChatActivity), Palette.TEXT_MUTED), lp(WRAP, WRAP).margins(l = dp(4)))
        }, lp().margins(t = dp(3)))
        m.poll?.let { col.addView(pollView(m, it), lp().margins(t = dp(4))) }
        if (prefs.showReactions && m.reacts.isNotEmpty()) col.addView(reactionsRow(m), lp().margins(t = dp(5)))
        if (m.pinned) col.addView(horizontal().apply {
            addIcon(icon(R.drawable.ic_push_pin, Palette.TEXT_MUTED, 12, 14), 14)
            addView(label("pinned", 11f, Fonts.regular(this@ChatActivity), Palette.TEXT_MUTED), lp(WRAP, WRAP).margins(l = dp(3)))
        }, lp().margins(t = dp(3)))
        row.addView(col, lp(0, WRAP, 1f).margins(l = if (prefs.showAvatars) dp(12) else 0))
        return row
    }

    private fun call(video: Boolean) {
        val u = dmWith ?: return
        if (Rtc.inDmCall) { startActivity(Intent(this, CallActivity::class.java)); return }
        CallActivity.start(this, u, video, if (video) REQ_VIDEO_CALL else REQ_CALL)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_MIC) { if (grantResults.firstOrNull() == android.content.pm.PackageManager.PERMISSION_GRANTED) recordVoice() else toast("turnip needs the microphone to record voice messages"); return }
        if (requestCode != REQ_CALL && requestCode != REQ_VIDEO_CALL) return
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) { toast("turnip needs the microphone for calls"); return }
        dmWith?.let { u -> Rtc.startCall(this, u, requestCode == REQ_VIDEO_CALL)?.let { toast(it) } }
    }

    companion object {
        private const val REQ_IMG = 11
        private const val REQ_VIDEO = 12
        private const val REQ_FILE = 13
        private const val REQ_MIC = 14
        private const val REQ_CALL = 71
        private const val REQ_VIDEO_CALL = 72
        fun dmIntent(ctx: Context, u: String) = Intent(ctx, ChatActivity::class.java).putExtra("dm", u)
        fun channelIntent(ctx: Context, cid: String) = Intent(ctx, ChatActivity::class.java).putExtra("cid", cid)
    }
}

/** Shrinks pictures before sending, and shows them full screen. */
object Images {
    /** A picture as base64, shrunk until it fits. [png] keeps see-through parts, for emojis and stickers. */
    fun encode(ctx: Context, uri: Uri, maxSide: Int, maxChars: Int, png: Boolean = false): String? = try {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
        var sample = 1
        while (opts.outWidth / sample > maxSide * 2 || opts.outHeight / sample > maxSide * 2) sample *= 2
        val bmp = ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) }
        if (bmp == null) null else {
            var side = maxSide; var q = 82; var out: String
            while (true) {
                val sc = minOf(1f, side.toFloat() / maxOf(bmp.width, bmp.height))
                val s = if (sc < 1f) Bitmap.createScaledBitmap(bmp, (bmp.width * sc).toInt().coerceAtLeast(1), (bmp.height * sc).toInt().coerceAtLeast(1), true) else bmp
                val bo = ByteArrayOutputStream(); s.compress(if (png) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG, q, bo)
                out = Base64.encodeToString(bo.toByteArray(), Base64.NO_WRAP)
                if (out.length <= maxChars || side < (if (png) 48 else 160)) break
                if (q > 60 && !png) q -= 10 else side = (side * 0.75f).toInt()
            }
            if (out.length <= maxChars) out else null
        }
    } catch (e: Exception) { null }

    fun show(a: BaseActivity, bmp: Bitmap) {
        val d = android.app.Dialog(a, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        d.setContentView(ImageView(a).apply { setImageBitmap(bmp); scaleType = ImageView.ScaleType.FIT_CENTER; setBackgroundColor(Palette.BLACK); setOnClickListener { d.dismiss() } })
        d.show()
    }
}
