package app.turnip

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.MediaController
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.VideoView
import org.json.JSONArray
import org.json.JSONObject

/** Plays a video message full screen, after downloading and unlocking it on this phone. */
class VideoActivity : BaseActivity() {
    private lateinit var id: String
    private lateinit var video: VideoView
    private lateinit var status: TextView
    private lateinit var bar: ProgressBar
    private val onState: (String) -> Unit = { t -> if (t == "att:$id") progress() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        id = intent.getStringExtra("id") ?: run { finish(); return }
        val root = FrameLayout(this).apply { setBackgroundColor(Palette.BLACK) }
        video = VideoView(this)
        root.addView(video, flp(MATCH, MATCH, Gravity.CENTER))
        val mid = vertical().apply { gravity = Gravity.CENTER_HORIZONTAL }
        bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100; progressDrawable?.setTint(Palette.ACCENT) }
        mid.addView(bar, lp(dp(200), dp(6)))
        status = label("unlocking...", 13f, Fonts.regular(this), Palette.TEXT_DIM).apply { gravity = Gravity.CENTER }
        mid.addView(status, lp(dp(260), WRAP).margins(t = dp(10)))
        root.addView(mid, flp(WRAP, WRAP, Gravity.CENTER))
        val top = horizontal().apply { setPadding(dp(4), dp(8), dp(6), dp(8)); background = android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(colorWithAlpha(Palette.BLACK, 200), 0)) }
        top.addIcon(iconButton(R.drawable.ic_arrow_back, "back") { finish() })
        top.addView(label(intent.getStringExtra("title") ?: "video", 15f, Fonts.bold(this)).apply { setSingleLine(); ellipsize = TextUtils.TruncateAt.END }, lp(0, WRAP, 1f).margins(l = dp(6)))
        top.addIcon(iconButton(R.drawable.ic_download, "save to phone") { Att.save(this, id) })
        root.addView(top, flp(MATCH, WRAP, Gravity.TOP))
        setContentView(root)
        load()
    }

    private fun load() {
        status.text = "unlocking..."; status.gone(false); bar.gone(false)
        Att.fetch(this, id) { f, err ->
            if (isFinishing) return@fetch
            if (f == null) { bar.gone(); status.text = Att.plain(err); Errors.show(this, err, "couldn't play that video", if (Errors.kind(this, err) == Errors.Kind.EXPIRED) null else ({ load() })); return@fetch }
            bar.gone(); status.gone()
            video.setMediaController(MediaController(this).also { it.setAnchorView(video) })
            video.setVideoPath(f.absolutePath)
            video.setOnErrorListener { _, _, _ -> status.text = "this phone can't play that video. you can still save it."; status.gone(false); true }
            video.setOnPreparedListener { video.start() }
        }
        progress()
    }

    private fun progress() { val p = Att.down[id]; if (p != null) { bar.progress = (p * 100).toInt(); status.text = "downloading ${(p * 100).toInt()}%" } }

    override fun onStart() { super.onStart(); State.listen(onState) }
    override fun onStop() { super.onStop(); State.unlisten(onState); if (video.isPlaying) video.pause() }

    @Deprecated("framework callback")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        Att.onSaveResult(this, requestCode, resultCode, data)
    }

    companion object {
        fun open(ctx: Context, id: String, title: String) = ctx.startActivity(Intent(ctx, VideoActivity::class.java).putExtra("id", id).putExtra("title", title))
    }
}

/** Messages you saved for later. They're kept on this phone only. */
object Saved {
    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences("saved", Context.MODE_PRIVATE)
    private fun key() = "list_" + State.myName

    fun all(ctx: Context): List<JSONObject> = try { JSONArray(sp(ctx).getString(key(), "[]")).objects() } catch (e: Exception) { emptyList() }
    fun has(ctx: Context, id: String) = all(ctx).any { it.optString("id") == id }

    fun toggle(ctx: Context, conv: String, where: String, m: Msg): Boolean {
        val list = all(ctx).toMutableList()
        val had = list.removeAll { it.optString("id") == m.id }
        if (!had) list.add(0, JSONObject().put("id", m.id).put("conv", conv).put("where", where).put("from", m.from).put("ts", m.ts)
            .put("text", m.text.take(600)).put("kind", m.att?.kind ?: when { m.hasImg -> "picture"; m.sticker != null -> "sticker"; m.poll != null -> "poll"; else -> "" }))
        sp(ctx).edit().putString(key(), JSONArray(list.take(300)).toString()).apply()
        return !had
    }

    fun remove(ctx: Context, id: String) { sp(ctx).edit().putString(key(), JSONArray(all(ctx).filter { it.optString("id") != id }).toString()).apply() }

    fun sheet(a: BaseActivity) {
        val box = a.vertical().apply { setPadding(a.dp(14), a.dp(6), a.dp(14), a.dp(14)) }
        box.addView(a.label("saved messages", 18f, Fonts.bold(a)), lp().margins(b = a.dp(4)))
        box.addView(a.label("only on this phone. long-press any message to save it.", 12.5f, Fonts.regular(a), Palette.TEXT_MUTED), lp().margins(b = a.dp(10)))
        var d: android.app.Dialog? = null
        val list = all(a)
        if (list.isEmpty()) box.addView(a.label("nothing saved yet.", 13.5f, Fonts.regular(a), Palette.TEXT_DIM).apply { setPadding(a.dp(4), a.dp(14), a.dp(4), a.dp(14)) }, lp())
        for (s in list) {
            val row = a.horizontal().apply { setPadding(a.dp(12), a.dp(10), a.dp(6), a.dp(10)); background = a.pressable(rounded(Palette.FIELD, a.dp(12).toFloat())); isClickable = true }
            val col = a.vertical()
            val head = a.horizontal()
            head.addView(a.label(State.user(s.optString("from")).name, 13.5f, Fonts.bold(a)), lp(WRAP, WRAP))
            head.addView(a.label(s.optString("where") + " · " + Time.ago(s.optLong("ts")), 11f, Fonts.regular(a), Palette.TEXT_MUTED).apply { setSingleLine(); ellipsize = TextUtils.TruncateAt.END }, lp(0, WRAP, 1f).margins(l = a.dp(8)))
            col.addView(head, lp())
            val kind = s.optString("kind")
            val text = s.optString("text").ifBlank { if (kind.isEmpty()) "a message" else "a $kind" }
            col.addView(a.label((if (kind.isNotEmpty() && s.optString("text").isNotBlank()) "[$kind] " else "") + text, 13.5f, Fonts.regular(a), Palette.TEXT_DIM).apply { maxLines = 3; ellipsize = TextUtils.TruncateAt.END }, lp().margins(t = a.dp(2)))
            row.addView(col, lp(0, WRAP, 1f))
            row.addIcon(a.iconButton(R.drawable.ic_bookmark_remove, "remove from saved", Palette.TEXT_DIM, 20, 36) { remove(a, s.optString("id")); d?.dismiss(); sheet(a) }, 36)
            row.setOnClickListener {
                d?.dismiss()
                val conv = s.optString("conv")
                when {
                    conv.startsWith("dm:") -> conv.removePrefix("dm:").split('|').firstOrNull { it != State.myName }?.let { a.startActivity(ChatActivity.dmIntent(a, it)) }
                    conv.startsWith("ch:") -> if (State.serverOfChannel(conv.removePrefix("ch:")) != null) a.startActivity(ChatActivity.channelIntent(a, conv.removePrefix("ch:"))) else a.toast("you're not in that server anymore")
                }
            }
            box.addView(row, lp().margins(b = a.dp(6)))
        }
        d = Sheets.sheet(a, box)
    }
}

/** A progress line with a cancel button, shown while a video or file is being prepared or sent. */
class UploadBar(val a: BaseActivity) : LinearLayout(a) {
    val text: TextView
    private val bar: ProgressBar
    var onCancel: (() -> Unit)? = null
    init {
        orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        setPadding(a.dp(14), a.dp(6), a.dp(6), a.dp(6)); setBackgroundColor(Palette.PANEL)
        val col = a.vertical()
        text = a.label("", 12.5f, Fonts.regular(a), Palette.TEXT_DIM).apply { setSingleLine(); ellipsize = TextUtils.TruncateAt.END }
        bar = ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100; progressDrawable?.setTint(Palette.ACCENT) }
        col.addView(text, lp()); col.addView(bar, lp(MATCH, a.dp(4)).margins(t = a.dp(4)))
        addView(col, lp(0, WRAP, 1f))
        addView(a.iconButton(R.drawable.ic_close, "cancel", Palette.TEXT_DIM, 18, 32) { onCancel?.invoke() }, lp(a.dp(32), a.dp(32)))
        visibility = View.GONE
    }
    fun set(t: String, p: Float?) {
        visibility = View.VISIBLE; text.text = t
        bar.isIndeterminate = p == null; if (p != null) bar.progress = (p * 100).toInt()
    }
    fun hide() { visibility = View.GONE }
}
