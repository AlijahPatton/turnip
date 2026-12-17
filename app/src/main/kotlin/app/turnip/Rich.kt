package app.turnip

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ReplacementSpan
import android.text.style.StyleSpan
import android.text.TextPaint
import android.text.method.LinkMovementMethod
import android.text.style.ClickableSpan
import android.text.util.Linkify
import android.view.View
import android.widget.TextView

/** A rounded chip behind mentions like @everyone, as in the design. */
class ChipSpan(private val bg: Int, private val fg: Int, private val padX: Float, private val radius: Float) : ReplacementSpan() {
    override fun getSize(paint: Paint, text: CharSequence, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int =
        (paint.measureText(text, start, end) + padX * 2).toInt()

    override fun draw(canvas: Canvas, text: CharSequence, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: Paint) {
        val w = paint.measureText(text, start, end)
        val fm = paint.fontMetrics
        val r = RectF(x, y + fm.ascent - padX * 0.25f, x + w + padX * 2, y + fm.descent + padX * 0.25f)
        val old = paint.color
        paint.color = bg
        canvas.drawRoundRect(r, radius, radius, paint)
        paint.color = fg
        canvas.drawText(text, start, end, x + padX, y.toFloat(), paint)
        paint.color = old
    }
}

/** A server's custom emoji, drawn from its picture once it's loaded. */
class EmojiSpan(private val id: String, private val size: Int, host: TextView) : ReplacementSpan() {
    private val ref = java.lang.ref.WeakReference(host)
    private var asked = false
    override fun getSize(paint: Paint, text: CharSequence, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int {
        if (fm != null) { val pfm = paint.fontMetricsInt; val extra = size - (pfm.descent - pfm.ascent); fm.ascent = pfm.ascent - maxOf(0, extra); fm.descent = pfm.descent; fm.top = fm.ascent; fm.bottom = fm.descent }
        return size + size / 8
    }
    override fun draw(canvas: Canvas, text: CharSequence, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: Paint) {
        val bmp = Assets.cached(id)
        val t = (bottom - size).toFloat()
        if (bmp == null) {
            if (!asked) { asked = true; ref.get()?.let { tv -> Assets.get(tv.context, id) { if (it != null) { tv.invalidate(); tv.requestLayout() } } } }
            val old = paint.color; paint.color = 0x33FFFFFF
            canvas.drawRoundRect(RectF(x, t, x + size, t + size), size / 4f, size / 4f, paint); paint.color = old
            return
        }
        val sc = minOf(size.toFloat() / bmp.width, size.toFloat() / bmp.height)
        val w = bmp.width * sc; val h = bmp.height * sc
        canvas.drawBitmap(bmp, null, RectF(x + (size - w) / 2, t + (size - h) / 2, x + (size + w) / 2, t + (size + h) / 2), null)
    }
}

object Rich {
    private val mention = Regex("@([a-z0-9._]{1,20})")
    private val bold = Regex("\\*\\*(.+?)\\*\\*")
    private val custom = Regex(":([a-z0-9_]{2,32}):")
    private val invite = Regex("turnip://invite/([A-Za-z0-9-]{3,40})")

    /** The custom emojis usable here: one server's, or (in DMs) every server you're in. */
    fun emojisFor(server: Server?): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        val list = if (server != null) listOf(server) else State.servers.values.toList()
        for (s in list) for (e in s.emojis) if (!out.containsKey(e.name)) out[e.name] = e.id
        return out
    }

    /** True when a message is only a few emojis, so it can show large. */
    fun onlyEmoji(text: String, emojis: Map<String, String>): Boolean {
        var count = 0
        val rest = custom.replace(text) { m -> if (emojis.containsKey(m.groupValues[1])) { count++; "" } else m.value }.trim()
        var i = 0
        while (i < rest.length) {
            val cp = rest.codePointAt(i)
            when {
                Character.isWhitespace(cp) || cp == 0x200D || cp in 0xFE00..0xFE0F || cp in 0x1F3FB..0x1F3FF -> {}
                cp >= 0x2190 && !Character.isLetterOrDigit(cp) -> count++
                else -> return false
            }
            i += Character.charCount(cp)
        }
        return count in 1..6
    }

    /** Message text with mention chips, **bold** and clickable links. */
    fun format(ctx: Context, text: String): CharSequence {
        val sb = SpannableStringBuilder()
        var last = 0
        // bold first: strip the asterisks and remember ranges
        val boldRanges = ArrayList<IntRange>()
        for (m in bold.findAll(text)) {
            sb.append(text, last, m.range.first)
            val s = sb.length; sb.append(m.groupValues[1]); boldRanges.add(s until sb.length)
            last = m.range.last + 1
        }
        sb.append(text, last, text.length)
        for (r in boldRanges) sb.setSpan(StyleSpan(android.graphics.Typeface.BOLD), r.first, r.last + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        val pad = ctx.dp(4).toFloat()
        for (m in mention.findAll(sb.toString())) {
            val name = m.groupValues[1]
            val isAll = name == "everyone" || name == "here"
            val isUser = State.users.containsKey(name) || name == State.myName
            if (!isAll && !isUser) continue
            val mine = name == State.myName
            val bg = if (isAll) Palette.MENTION_ALL else Palette.MENTION_USER
            sb.setSpan(ChipSpan(if (mine && !Palette.colorMode) 0xFF6A6A6A.toInt() else bg, Palette.WHITE, pad, pad), m.range.first, m.range.last + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return sb
    }

    /**
     * Shows a message: mentions, bold, web links, the server's :emojis: and tappable turnip invite links.
     * [server] is the channel's server, or null in a DM.
     */
    fun apply(tv: TextView, text: String, server: Server? = null, big: Boolean = false) {
        val ctx = tv.context
        val p = Prefs.get(ctx)
        val sb = SpannableStringBuilder(format(ctx, text))
        if (p.customEmojis) {
            val map = emojisFor(server)
            if (map.isNotEmpty()) {
                val size = (tv.textSize * if (big) 2.2f else 1.35f).toInt()
                for (m in custom.findAll(sb.toString())) {
                    val id = map[m.groupValues[1]] ?: continue
                    sb.setSpan(EmojiSpan(id, size, tv), m.range.first, m.range.last + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }
        }
        val a = ctx as? BaseActivity
        if (p.inviteLinks && a != null) for (m in invite.findAll(sb.toString())) {
            val code = m.groupValues[1]
            sb.setSpan(object : ClickableSpan() {
                override fun onClick(widget: View) { Joins.join(a, code) }
                override fun updateDrawState(ds: TextPaint) { ds.color = Palette.ACCENT; ds.isUnderlineText = false; ds.isFakeBoldText = true }
            }, m.range.first, m.range.last + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        if (p.turnipEmoji) EmojiSet.decorate(ctx, sb, (tv.textSize * if (big) 2.2f else 1.3f).toInt())
        tv.text = sb
        Linkify.addLinks(tv, Linkify.WEB_URLS)
        if (p.inviteLinks && invite.containsMatchIn(text)) tv.movementMethod = LinkMovementMethod.getInstance()
        tv.setLinkTextColor(if (Palette.colorMode) 0xFFC4A8F0.toInt() else 0xFF9AC7FF.toInt())
    }
}
