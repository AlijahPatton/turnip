package app.turnip

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ReplacementSpan
import android.text.style.StyleSpan
import android.text.util.Linkify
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

object Rich {
    private val mention = Regex("@([a-z0-9._]{1,20})")
    private val bold = Regex("\\*\\*(.+?)\\*\\*")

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

    fun apply(tv: TextView, text: String) {
        tv.text = format(tv.context, text)
        Linkify.addLinks(tv, Linkify.WEB_URLS)
        tv.setLinkTextColor(if (Palette.colorMode) 0xFFC4A8F0.toInt() else 0xFF9AC7FF.toInt())
    }
}
