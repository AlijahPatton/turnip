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
    private val rows = ArrayList<Msg>()
    private val onState: (String) -> Unit = { t ->
        when (t) {
            "conv:$convId" -> reload(stick = true)
            "typing:$convId" -> showTyping()
            "servers", "presence", "rel", "profile" -> { header(); adapter.notifyDataSetChanged() }
        }
    }
    private val tick = object : Runnable { override fun run() { showTyping(); listView.postDelayed(this, 2000) } }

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
        top.addIcon(iconButton(R.drawable.ic_search, "search") { search() })
        root.addView(top, lp())
        root.addView(View(this).apply { setBackgroundColor(Palette.DIVIDER) }, lp(MATCH, dp(1)))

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

        val composer = horizontal().apply { setPadding(dp(8), dp(8), dp(8), dp(10)) }
        composer.addIcon(iconButton(R.drawable.ic_add, "send a picture", Palette.WHITE, 22, 40) { pickImage() }.apply { background = pressable(oval(Palette.PANEL)) })
        val box = horizontal().apply { background = rounded(Palette.FIELD, dp(22).toFloat()); setPadding(dp(14), 0, dp(4), 0) }
        input = EditText(this).apply {
            background = null; setTextColor(Palette.WHITE); setHintTextColor(Palette.TEXT_MUTED); typeface = Fonts.regular(this@ChatActivity)
            textSize = 15f * prefs.textScale; maxLines = 5; setPadding(0, dp(10), 0, dp(10))
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            if (prefs.enterSends) { imeOptions = EditorInfo.IME_ACTION_SEND; inputType = inputType and android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE.inv(); setRawInputType(android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES) }
            setOnEditorActionListener { _, id, ev -> if (id == EditorInfo.IME_ACTION_SEND || (ev?.keyCode == KeyEvent.KEYCODE_ENTER && prefs.enterSends)) { send(); true } else false }
        }
        input.onChange { typed() }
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
        listView.postDelayed(tick, 2000)
    }

    override fun onStop() {
        super.onStop(); State.unlisten(onState); listView.removeCallbacks(tick)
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
            if (d == null) { if (err != null && before == null) toast(err); return@call }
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

    private fun typed() {
        if (!prefs.sendTyping || input.text.isEmpty()) return
        val now = System.currentTimeMillis()
        if (now - lastTypingSent < 3500) return
        lastTypingSent = now
        if (dmWith != null) Net.call("typing", "to" to dmWith) else Net.call("typing", "cid" to cid)
    }

    private fun clearCompose() { replyTo = null; editing = null; replyBar.gone(); if (input.tag == "edit") { input.setText(""); input.tag = null } }

    private fun send(img: String? = null, sticker: Sticker? = null) {
        val text = if (sticker != null) "" else input.text.toString().trim()
        if (text.isEmpty() && img == null && sticker == null) return
        editing?.let { m ->
            Net.call("msg_edit", "conv" to convId, "id" to m.id, "text" to text) { _, err -> if (err != null) toast(err) }
            input.setText(""); clearCompose(); return
        }
        val nonce = Keys.nonce()
        val local = Msg("local-$nonce", State.myName, text, System.currentTimeMillis(), img, img != null, 0, replyTo?.id, nonce, pending = true, sticker = sticker)
        State.conv(convId).let { if (it.loaded) it.msgs.add(local) }
        reload(stick = true)
        val p = JSONObject().put("text", text).put("nonce", nonce)
        if (img != null) p.put("img", img)
        if (sticker != null) p.put("sticker", sticker.id)
        replyTo?.let { p.put("replyTo", it.id) }
        if (dmWith != null) p.put("to", dmWith) else p.put("cid", cid)
        if (sticker == null) input.setText("")
        clearCompose()
        Net.call(if (dmWith != null) "dm_send" else "ch_send", p) { d, err ->
            val msgs = State.conv(convId).msgs
            if (d == null) { msgs.remove(local); reload(false); toast(err ?: "couldn't send that"); if (text.isNotEmpty() && input.text.isEmpty()) input.setText(text); return@call }
            val m = Msg.from(d.getJSONObject("msg")); State.addMsg(convId, m)
            if (prefs.soundSent) Sounds.play(this, "sent")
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
        val uri = data?.data ?: return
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

    private fun search() {
        prompt("search this chat", "words to find", ok = "search") { q ->
            val f = q.trim().lowercase(); if (f.isEmpty()) return@prompt
            val i = rows.indexOfLast { it.text.lowercase().contains(f) }
            if (i < 0) toast(if (State.conv(convId).more) "not in the loaded messages. scroll up to load older ones." else "no matches") else listView.setSelection(i)
        }
    }

    // ---- long press menu ----
    private fun menu(m: Msg) {
        if (m.pending || m.sys) return
        val mine = m.from == State.myName
        val owner = (cid != null && State.serverOfChannel(cid!!)?.can("manage_messages") == true) || State.me?.isOwner == true
        val items = mutableListOf("reply", "copy text", "view profile")
        if (mine && m.text.isNotEmpty()) items.add("edit")
        if (mine || owner) items.add("delete")
        dialog().setItems(items.toTypedArray()) { _, i ->
            when (items[i]) {
                "reply" -> { replyTo = m; editing = null; replyText.text = "replying to ${State.user(m.from).name}: ${m.text.ifBlank { if (m.sticker != null) "a sticker" else "a picture" }}"; replyBar.gone(false); showKeyboard(input) }
                "copy text" -> { (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("message", m.text)); toast("copied") }
                "view profile" -> Sheets.profile(this, m.from, server())
                "edit" -> { editing = m; replyTo = null; input.tag = "edit"; input.setText(m.text); input.setSelection(m.text.length); replyText.text = "editing your message"; replyBar.gone(false); showKeyboard(input) }
                "delete" -> {
                    val go = { Net.call("msg_delete", "conv" to convId, "id" to m.id) { _, err -> if (err != null) toast(err) } }
                    if (prefs.confirmDelete) confirm("delete this message?", "this can't be undone.", "delete", true) { go() } else go()
                }
            }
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
        if (m.replyTo != null) {
            val orig = State.conv(convId).msgs.firstOrNull { it.id == m.replyTo }
            col.addView(label("↪ " + (orig?.let { "${State.user(it.from).name}: ${it.text.ifBlank { if (it.sticker != null) "a sticker" else "a picture" }}" } ?: "a message that isn't loaded"), 12f, Fonts.regular(this), Palette.TEXT_MUTED).apply { setSingleLine(); ellipsize = TextUtils.TruncateAt.END }, lp().margins(b = dp(2)))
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
        if (requestCode != REQ_CALL && requestCode != REQ_VIDEO_CALL) return
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) { toast("turnip needs the microphone for calls"); return }
        dmWith?.let { u -> Rtc.startCall(this, u, requestCode == REQ_VIDEO_CALL)?.let { toast(it) } }
    }

    companion object {
        private const val REQ_IMG = 11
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
