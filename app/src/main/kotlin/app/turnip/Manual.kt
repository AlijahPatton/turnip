package app.turnip

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ScrollView
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * A bot's manual: read it here, open it as a PDF, or save the PDF to the phone.
 * The PDF is made on this phone from what the bot's maker wrote, so it always matches the bot as it is now.
 */
class ManualActivity : BaseActivity() {
    private lateinit var u: String
    private lateinit var body: LinearLayout
    private var pdf: File? = null
    private var fileName = "manual.pdf"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (prefs.token == null) return
        u = intent.getStringExtra("u") ?: run { finish(); return }
        val root = vertical().apply { setBackgroundColor(Palette.BLACK) }
        root.addView(topBar("manual"), lp())
        body = vertical().apply { setPadding(dp(16), dp(4), dp(16), dp(30)) }
        root.addView(ScrollView(this).apply { addView(body) }, lp(MATCH, 0, 1f))
        setContentView(root)
        body.addView(label("getting the manual...", 13f, Fonts.regular(this), Palette.TEXT_MUTED), lp().margins(t = dp(12)))
        Net.call("bot_manual", "u" to u) { d, err ->
            body.removeAllViews()
            if (d == null) { body.addView(label(Errors.plain(err) ?: "couldn't get the manual", 13f, Fonts.regular(this), Palette.RED), lp().margins(t = dp(12))); return@call }
            show(d)
        }
    }

    private fun show(d: JSONObject) {
        val name = d.optString("name", u)
        fileName = "${name.replace(Regex("[^A-Za-z0-9 ._-]"), "").ifBlank { "bot" }} manual.pdf"
        val color = parseColor(State.users[u]?.color ?: "#9CA3AF", Palette.ACCENT)
        val head = vertical().apply { setPadding(dp(16), dp(16), dp(16), dp(16)); background = rounded(shade(color, 0.45f), dp(16).toFloat()) }
        head.addView(label("$name manual", 22f, Fonts.bold(this), Palette.WHITE), lp())
        head.addView(label("@$u · " + (if (d.optBoolean("official")) "an official turnip bot" else "made by @${d.optString("owner")}"), 12.5f, Fonts.mono(this), Palette.WHITE), lp().margins(t = dp(4)))
        body.addView(head, lp().margins(t = dp(10)))

        val acts = horizontal()
        val open = primaryButton("open PDF"); val save = secondaryButton("save PDF")
        open.setOnClickListener { withPdf(d) { f -> openPdf(f) } }
        save.setOnClickListener { withPdf(d) { f -> savePdf(f) } }
        acts.addView(open, lp(0, WRAP, 1f).margins(r = dp(4))); acts.addView(save, lp(0, WRAP, 1f).margins(l = dp(4)))
        body.addView(acts, lp().margins(t = dp(12)))
        body.addView(label("lost it later? type /manual-setup @$u in any chat to get it back.", 12f, Fonts.regular(this), Palette.TEXT_MUTED).apply { gravity = Gravity.CENTER }, lp().margins(t = dp(8)))

        val man = d.optJSONObject("manual") ?: JSONObject()
        fun h(t: String) = body.addView(label(t, 16f, Fonts.bold(this)), lp().margins(t = dp(20), b = dp(4)))
        fun p(t: String, c: Int = Palette.TEXT_DIM) = body.addView(label(t, 14f, Fonts.regular(this), c).apply { setLineSpacing(0f, 1.25f) }, lp().margins(t = dp(2)))
        if (man.optString("intro").isNotBlank()) { h("about"); p(man.optString("intro")) } else if (d.optString("desc").isNotBlank()) { h("about"); p(d.optString("desc")) }
        val perms = d.optJSONArray("perms")?.strings() ?: emptyList()
        if (perms.isNotEmpty() && u != "turnip") { h("what it asks for in a server"); for (x in perms) p("· " + (Bots.PERM_WORDS[x] ?: x)) }
        val cmds = BotInfo.cmds(d.optJSONArray("commands"))
        if (cmds.isNotEmpty()) { h("commands"); for (c in cmds) body.addView(Bots.cmdLine(this, c), lp().margins(t = dp(6))) }
        for (s in man.optJSONArray("sections")?.objects() ?: emptyList()) { h(s.optString("title")); p(s.optString("text")) }
        Motion.stagger(body, 14)
    }

    private fun withPdf(d: JSONObject, then: (File) -> Unit) {
        pdf?.let { then(it); return }
        toast("making the PDF...")
        bg.execute {
            val f = try { ManualPdf.make(this, u, d) } catch (e: Exception) { null }
            main.post { if (f == null) toast("couldn't make the PDF", Popup.Kind.ERROR) else { pdf = f; then(f) } }
        }
    }

    private fun openPdf(f: File) {
        val i = Intent(Intent.ACTION_VIEW).setDataAndType(AttProvider.manualUri(this, f.name), "application/pdf").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try { startActivity(Intent.createChooser(i, "open $fileName")) } catch (e: Exception) { toast("no app on this phone opens PDFs. save it instead.") }
    }

    private fun savePdf(f: File) {
        val i = Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/pdf").putExtra(Intent.EXTRA_TITLE, fileName)
        try { startActivityForResult(i, REQ_SAVE) } catch (e: Exception) { toast("this phone has no place to save files") }
    }

    @Deprecated("framework callback")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_SAVE || resultCode != Activity.RESULT_OK) return
        val uri = data?.data ?: return; val f = pdf ?: return
        bg.execute {
            val ok = try { contentResolver.openOutputStream(uri)?.use { out -> f.inputStream().use { it.copyTo(out) } } != null } catch (e: Exception) { false }
            main.post { if (ok) toast("manual saved to your phone", Popup.Kind.OK) else toast("couldn't save it there", Popup.Kind.ERROR) }
        }
    }

    companion object {
        private const val REQ_SAVE = 9401
        private val bg = Executors.newSingleThreadExecutor()
        private val main = Handler(Looper.getMainLooper())
        fun open(a: BaseActivity, u: String) = a.startActivity(Intent(a, ManualActivity::class.java).putExtra("u", u))
    }
}

/** Draws a manual onto A4 pages with Android's own PDF maker. */
object ManualPdf {
    private const val W = 595; private const val H = 842; private const val M = 48f

    fun dir(ctx: Context) = File(ctx.cacheDir, "manuals").apply { mkdirs() }

    fun make(ctx: Context, u: String, d: JSONObject): File {
        val name = d.optString("name", u)
        val color = parseColor(State.users[u]?.color ?: "#8B5CF6", 0xFF8B5CF6.toInt())
        val doc = PdfDocument()
        var pageNo = 0
        var page: PdfDocument.Page? = null
        var canvas: Canvas? = null
        var y = 0f
        val width = (W - 2 * M).toInt()
        val foot = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 8.5f; this.color = 0xFF888888.toInt(); typeface = Fonts.mono(ctx) }

        fun endPage() { page?.let { p -> canvas?.drawText("$name manual · page $pageNo · made with turnip", M, H - 24f, foot); doc.finishPage(p) }; page = null }
        fun newPage() {
            endPage(); pageNo++
            page = doc.startPage(PdfDocument.PageInfo.Builder(W, H, pageNo).create()); canvas = page!!.canvas
            canvas!!.drawColor(0xFFFFFFFF.toInt()); y = M
            if (pageNo > 1) { val bar = Paint().apply { this.color = color }; canvas!!.drawRect(0f, 0f, W.toFloat(), 6f, bar) }
        }
        fun layout(text: String, size: Float, tf: android.graphics.Typeface, col: Int, spacing: Float = 1.25f): StaticLayout {
            val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = size; typeface = tf; this.color = col }
            @Suppress("DEPRECATION")
            return if (Build.VERSION.SDK_INT >= 23) StaticLayout.Builder.obtain(text, 0, text.length, tp, width).setLineSpacing(0f, spacing).build()
            else StaticLayout(text, tp, width, Layout.Alignment.ALIGN_NORMAL, spacing, 0f, false)
        }
        /** Draws text line by line, starting a new page when one fills up. */
        fun write(text: String, size: Float, tf: android.graphics.Typeface, col: Int, after: Float, keepWithNext: Float = 0f) {
            if (text.isBlank()) return
            val l = layout(text, size, tf, col)
            if (y + minOf(l.height.toFloat(), 3 * size) + keepWithNext > H - M - 20) newPage()
            for (i in 0 until l.lineCount) {
                val top = l.getLineTop(i); val bottom = l.getLineBottom(i); val lh = (bottom - top).toFloat()
                if (y + lh > H - M - 20) newPage()
                val c = canvas!!
                c.save(); c.translate(M, y - top); c.clipRect(0f, top.toFloat(), width.toFloat(), bottom.toFloat()); l.draw(c); c.restore()
                y += lh
            }
            y += after
        }

        newPage()
        // cover band
        val c0 = canvas!!
        c0.drawRect(0f, 0f, W.toFloat(), 150f, Paint().apply { this.color = color })
        val onC = textOn(color)
        c0.drawRoundRect(RectF(M, 36f, M + 62f, 98f), 16f, 16f, Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = shade(color, 0.7f) })
        val initial = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 30f; typeface = Fonts.bold(ctx); this.color = onC; textAlign = Paint.Align.CENTER }
        c0.drawText(name.take(1).uppercase(), M + 31f, 78f, initial)
        c0.drawText(name, M + 80f, 66f, TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 26f; typeface = Fonts.bold(ctx); this.color = onC })
        c0.drawText("manual", M + 80f, 92f, TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 15f; typeface = Fonts.regular(ctx); this.color = onC })
        val by = "@$u · " + (if (d.optBoolean("official")) "an official turnip bot" else "made by @${d.optString("owner")}") + " · " + SimpleDateFormat("MMMM d, yyyy", Locale.getDefault()).format(Date())
        c0.drawText(by, M, 128f, TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 9.5f; typeface = Fonts.mono(ctx); this.color = onC })
        y = 180f

        val ink = 0xFF1A1A1A.toInt(); val dim = 0xFF444444.toInt()
        val man = d.optJSONObject("manual") ?: JSONObject()
        fun heading(t: String) { y += 6f; write(t, 15f, Fonts.bold(ctx), color.let { shade(it, 0.75f) }, 6f, 40f) }
        val intro = man.optString("intro").ifBlank { d.optString("desc") }
        if (intro.isNotBlank()) { heading("about"); write(intro, 11f, Fonts.regular(ctx), dim, 12f) }
        val perms = d.optJSONArray("perms")?.strings() ?: emptyList()
        if (perms.isNotEmpty() && u != "turnip") {
            heading("what it asks for in a server")
            for (p in perms) write("•  " + (Bots.PERM_WORDS[p] ?: p), 11f, Fonts.regular(ctx), dim, 3f)
            write("you pick which of these it gets when you add it, and you can change them in server settings > bots.", 9.5f, Fonts.regular(ctx), 0xFF777777.toInt(), 12f)
        }
        val cmds = BotInfo.cmds(d.optJSONArray("commands"))
        if (cmds.isNotEmpty()) {
            heading("commands")
            write("type / in a chat to see these. in a server, the bot has to be added there first.", 9.5f, Fonts.regular(ctx), 0xFF777777.toInt(), 8f)
            for (cm in cmds) {
                write("/" + cm.name + if (cm.args.isNotBlank()) " " + cm.args else "", 10.5f, Fonts.monoBold(ctx), ink, 1f, 14f)
                write(cm.desc.ifBlank { " " }, 10.5f, Fonts.regular(ctx), dim, 7f)
            }
        }
        for (s in man.optJSONArray("sections")?.objects() ?: emptyList()) { heading(s.optString("title")); write(s.optString("text"), 11f, Fonts.regular(ctx), dim, 12f) }
        y += 8f
        write("lost this manual? type /manual-setup @${u} in any turnip chat to get it back.", 9.5f, Fonts.regular(ctx), 0xFF777777.toInt(), 0f)
        endPage()

        val out = File(dir(ctx), "$u.pdf")
        out.outputStream().use { doc.writeTo(it) }
        doc.close()
        return out
    }
}
