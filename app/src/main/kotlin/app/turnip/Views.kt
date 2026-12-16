package app.turnip

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.os.SystemClock
import android.util.TypedValue
import android.view.View
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** Builds the turnip mark (bulb with a pointed root and two leaves) in a 100 x 100 box. */
object TurnipShape {
    val bulb: Path = Path().apply {
        moveTo(50f, 97f)
        cubicTo(30f, 84f, 8f, 68f, 8f, 53f)
        cubicTo(8f, 38f, 25f, 31f, 50f, 31f)
        cubicTo(75f, 31f, 92f, 38f, 92f, 53f)
        cubicTo(92f, 68f, 70f, 84f, 50f, 97f)
        close()
    }
    val leaves: Path = Path().apply {
        // stem
        addRoundRect(RectF(47.5f, 16f, 52.5f, 33f), 2.5f, 2.5f, Path.Direction.CW)
        // left leaf
        val left = Path()
        left.moveTo(48f, 22f)
        left.cubicTo(42f, 8f, 30f, 6f, 24f, 9f)
        left.cubicTo(27f, 20f, 38f, 25f, 48f, 22f)
        left.close()
        addPath(left)
        // right leaf
        val right = Path()
        right.moveTo(52f, 22f)
        right.cubicTo(58f, 8f, 70f, 6f, 76f, 9f)
        right.cubicTo(73f, 20f, 62f, 25f, 52f, 22f)
        right.close()
        addPath(right)
    }

    fun draw(canvas: Canvas, bounds: RectF, paint: Paint) {
        val s = min(bounds.width(), bounds.height()) / 100f
        val m = Matrix()
        m.setScale(s, s)
        m.postTranslate(bounds.centerX() - 50f * s, bounds.centerY() - 50f * s)
        val b = Path(bulb); b.transform(m)
        val l = Path(leaves); l.transform(m)
        canvas.drawPath(b, paint)
        canvas.drawPath(l, paint)
    }
}

class TurnipIconView(ctx: Context, var color: Int = Palette.WHITE) : View(ctx) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    override fun onDraw(canvas: Canvas) {
        paint.color = color
        TurnipShape.draw(canvas, RectF(0f, 0f, width.toFloat(), height.toFloat()), paint)
    }
}

/** The "turnip" wordmark: bold Space Mono with the underline that runs into the p. */
class LogoView(ctx: Context, sizeSp: Float, var color: Int = Palette.WHITE) : View(ctx) {
    private val text = "turnip"
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Fonts.monoBold(ctx)
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sizeSp, ctx.resources.displayMetrics)
    }
    private val pBounds = Rect()
    private val textBounds = Rect()

    init {
        paint.getTextBounds("p", 0, 1, pBounds)
        paint.getTextBounds(text, 0, text.length, textBounds)
    }

    private val thick get() = paint.textSize * 0.085f

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = paint.measureText(text) + paddingLeft + paddingRight
        val h = (-textBounds.top + pBounds.bottom + thick * 0.2f) + paddingTop + paddingBottom
        setMeasuredDimension(w.toInt() + 1, h.toInt() + 1)
    }

    override fun onDraw(canvas: Canvas) {
        paint.color = color
        val baseline = paddingTop - textBounds.top.toFloat()
        val x0 = paddingLeft.toFloat()
        canvas.drawText(text, x0, baseline, paint)
        val adv = paint.measureText("t")
        val bottom = baseline + pBounds.bottom
        val stemRight = x0 + adv * 5 + pBounds.left + thick * 1.45f
        canvas.drawRect(x0 + adv * 0.06f, bottom - thick, stemRight, bottom, paint)
    }
}

/** The grey sound-wave bars behind the welcome screen, gently moving. */
class WaveView(ctx: Context) : View(ctx) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pattern = floatArrayOf(
        0.10f, 0.22f, 0.08f, 0.30f, 0.12f, 0.18f, 0.05f, 0.24f, 0.42f, 0.16f, 0.70f, 0.30f, 0.52f, 0.36f,
        0.20f, 0.40f, 0.14f, 0.26f, 0.48f, 0.34f, 0.62f, 0.28f, 0.44f, 0.20f, 0.56f, 0.38f, 0.66f, 0.30f,
    )
    var animate = true
    private val start = SystemClock.uptimeMillis()

    override fun onDraw(canvas: Canvas) {
        val barW = dp(9).toFloat()
        val gap = dp(9).toFloat()
        val step = barW + gap
        val count = (width / step).toInt() + 2
        val cy = height / 2f
        val t = (SystemClock.uptimeMillis() - start) / 1000f
        val offset = (width - (count - 1) * step) / 2f
        for (i in 0 until count) {
            val base = pattern[i % pattern.size]
            val wobble = if (animate) 0.06f * sin(t * 1.6f + i * 0.55f) else 0f
            val frac = (base + wobble).coerceIn(0.03f, 0.85f)
            val h = maxOf(barW, frac * height)
            val x = offset + i * step - barW / 2f
            // fade the bars toward the middle so the text stays readable
            val dist = abs((x + barW / 2f) - width / 2f) / (width / 2f)
            paint.color = colorWithAlpha(Palette.WAVE, (120 + 135 * dist).toInt().coerceAtMost(255))
            canvas.drawRoundRect(RectF(x, cy - h / 2f, x + barW, cy + h / 2f), barW / 2f, barW / 2f, paint)
        }
        if (animate) postInvalidateOnAnimation()
    }
}

/** A round avatar: the turnip mark for the built-in helper, otherwise a coloured initial. */
class AvatarView(ctx: Context, var name: String = "", var isBot: Boolean = false) : View(ctx) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Fonts.semibold(ctx)
        color = Palette.WHITE
        textAlign = Paint.Align.CENTER
    }

    override fun onDraw(canvas: Canvas) {
        val r = min(width, height) / 2f
        val cx = width / 2f
        val cy = height / 2f
        if (isBot) {
            paint.shader = null
            paint.color = Palette.PURPLE
            canvas.drawCircle(cx, cy, r, paint)
            paint.color = Palette.WHITE
            val s = r * 1.05f
            TurnipShape.draw(canvas, RectF(cx - s / 2, cy - s / 2, cx + s / 2, cy + s / 2), paint)
            return
        }
        val c = colorFor(name)
        paint.shader = LinearGradient(0f, 0f, width.toFloat(), height.toFloat(), c.first, c.second, Shader.TileMode.CLAMP)
        canvas.drawCircle(cx, cy, r, paint)
        paint.shader = null
        textPaint.textSize = r * 0.95f
        val letter = name.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "?"
        val fm = textPaint.fontMetrics
        canvas.drawText(letter, cx, cy - (fm.ascent + fm.descent) / 2f, textPaint)
    }

    companion object {
        private val pairs = listOf(
            0xFFF59E0B.toInt() to 0xFFB45309.toInt(),
            0xFF22C55E.toInt() to 0xFF15803D.toInt(),
            0xFF3B82F6.toInt() to 0xFF1D4ED8.toInt(),
            0xFFEC4899.toInt() to 0xFFBE185D.toInt(),
            0xFF8B5CF6.toInt() to 0xFF6D28D9.toInt(),
            0xFF14B8A6.toInt() to 0xFF0F766E.toInt(),
            0xFFEF4444.toInt() to 0xFFB91C1C.toInt(),
        )
        fun colorFor(name: String): Pair<Int, Int> = pairs[abs(name.lowercase().hashCode() % pairs.size)]
    }
}

/** Simple line icons drawn in code, so the app ships with no icon images. */
class IconView(ctx: Context, var icon: Icon, var color: Int = Palette.WHITE) : View(ctx) {
    enum class Icon { COPY, DOWNLOAD, COMPASS, PLUS, GEAR, MIC, MIC_OFF, BACK, SEND, CHECK, CLOSE }

    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    override fun onDraw(canvas: Canvas) {
        val s = min(width, height).toFloat()
        val ox = (width - s) / 2f
        val oy = (height - s) / 2f
        canvas.save()
        canvas.translate(ox, oy)
        canvas.scale(s / 24f, s / 24f)
        p.color = color
        p.strokeWidth = 2f
        p.style = Paint.Style.STROKE
        when (icon) {
            Icon.COPY -> {
                canvas.drawRoundRect(RectF(8f, 8f, 20f, 20f), 2.5f, 2.5f, p)
                val path = Path().apply { moveTo(16f, 8f); lineTo(16f, 6f); quadTo(16f, 4f, 14f, 4f); lineTo(6f, 4f); quadTo(4f, 4f, 4f, 6f); lineTo(4f, 14f); quadTo(4f, 16f, 6f, 16f); lineTo(8f, 16f) }
                canvas.drawPath(path, p)
            }
            Icon.DOWNLOAD -> {
                canvas.drawLine(12f, 4f, 12f, 15f, p)
                canvas.drawPath(Path().apply { moveTo(7.5f, 10.5f); lineTo(12f, 15f); lineTo(16.5f, 10.5f) }, p)
                canvas.drawPath(Path().apply { moveTo(4f, 15f); lineTo(4f, 19f); lineTo(20f, 19f); lineTo(20f, 15f) }, p)
            }
            Icon.COMPASS -> {
                canvas.drawCircle(12f, 12f, 9f, p)
                p.style = Paint.Style.FILL
                canvas.drawPath(Path().apply { moveTo(15.5f, 8.5f); lineTo(13.2f, 13.2f); lineTo(8.5f, 15.5f); lineTo(10.8f, 10.8f); close() }, p)
            }
            Icon.PLUS -> {
                p.strokeWidth = 2.4f
                canvas.drawLine(12f, 5f, 12f, 19f, p)
                canvas.drawLine(5f, 12f, 19f, 12f, p)
            }
            Icon.GEAR -> {
                p.style = Paint.Style.FILL
                for (i in 0 until 8) {
                    canvas.save()
                    canvas.rotate(i * 45f, 12f, 12f)
                    canvas.drawRoundRect(RectF(10.4f, 2f, 13.6f, 6f), 1f, 1f, p)
                    canvas.restore()
                }
                canvas.drawCircle(12f, 12f, 7.2f, p)
                p.color = Palette.RAIL
                canvas.drawCircle(12f, 12f, 3f, p)
            }
            Icon.MIC, Icon.MIC_OFF -> {
                canvas.drawRoundRect(RectF(9f, 3f, 15f, 14f), 3f, 3f, p)
                canvas.drawPath(Path().apply { moveTo(5.5f, 11f); quadTo(5.5f, 17.5f, 12f, 17.5f); quadTo(18.5f, 17.5f, 18.5f, 11f) }, p)
                canvas.drawLine(12f, 17.5f, 12f, 21f, p)
                if (icon == Icon.MIC_OFF) canvas.drawLine(4f, 4f, 20f, 20f, p)
            }
            Icon.BACK -> {
                p.strokeWidth = 2.4f
                canvas.drawPath(Path().apply { moveTo(15f, 5f); lineTo(8f, 12f); lineTo(15f, 19f) }, p)
            }
            Icon.SEND -> {
                p.strokeWidth = 2.4f
                canvas.drawLine(12f, 19f, 12f, 6f, p)
                canvas.drawPath(Path().apply { moveTo(6f, 11.5f); lineTo(12f, 5.5f); lineTo(18f, 11.5f) }, p)
            }
            Icon.CHECK -> {
                p.strokeWidth = 2.6f
                canvas.drawPath(Path().apply { moveTo(5f, 12.5f); lineTo(10f, 17.5f); lineTo(19f, 7f) }, p)
            }
            Icon.CLOSE -> {
                p.strokeWidth = 2.4f
                canvas.drawLine(6f, 6f, 18f, 18f, p)
                canvas.drawLine(18f, 6f, 6f, 18f, p)
            }
        }
        canvas.restore()
    }
}

/** The sign up illustration: a soft grey person with a purple shield and sparkles. */
class PersonShieldView(ctx: Context) : View(ctx) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val start = SystemClock.uptimeMillis()

    private fun sparkle(cx: Float, cy: Float, r: Float): Path = Path().apply {
        moveTo(cx, cy - r)
        quadTo(cx, cy, cx + r * 0.85f, cy)
        quadTo(cx, cy, cx, cy + r)
        quadTo(cx, cy, cx - r * 0.85f, cy)
        quadTo(cx, cy, cx, cy - r)
        close()
    }

    override fun onDraw(canvas: Canvas) {
        val s = min(width, height) / 100f
        canvas.save()
        canvas.translate((width - 100f * s) / 2f, (height - 100f * s) / 2f)
        canvas.scale(s, s)
        val t = (SystemClock.uptimeMillis() - start) / 1000f
        val bob = sin(t * 1.4f) * 1.2f
        canvas.translate(0f, bob)

        // purple glow offset behind the figure
        paint.shader = null
        paint.color = Palette.PURPLE_DARK
        canvas.drawCircle(51.5f, 31.5f, 16f, paint)
        canvas.drawRoundRect(RectF(26.5f, 53.5f, 79.5f, 93.5f), 18f, 18f, paint)

        // grey figure with a light-to-dark gradient for a soft 3D look
        paint.shader = LinearGradient(20f, 10f, 80f, 95f, 0xFFE6E6E6.toInt(), 0xFF9C9C9C.toInt(), Shader.TileMode.CLAMP)
        canvas.drawCircle(48f, 30f, 16f, paint)
        canvas.drawRoundRect(RectF(23f, 52f, 76f, 92f), 18f, 18f, paint)
        paint.shader = null

        // shield with a check on the chest
        val shield = Path().apply {
            moveTo(50f, 60f)
            lineTo(60f, 64f)
            cubicTo(60f, 74f, 56f, 80f, 50f, 84f)
            cubicTo(44f, 80f, 40f, 74f, 40f, 64f)
            close()
        }
        paint.color = Palette.PURPLE
        canvas.drawPath(shield, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2.2f
        paint.strokeCap = Paint.Cap.ROUND
        paint.color = Palette.WHITE
        canvas.drawPath(Path().apply { moveTo(45.5f, 71f); lineTo(48.8f, 74.5f); lineTo(54.8f, 67.5f) }, paint)
        paint.style = Paint.Style.FILL

        // sparkles
        val pulse = 1f + 0.12f * cos(t * 2.2f)
        paint.color = Palette.PURPLE
        canvas.drawPath(sparkle(66f, 22f, 8f * pulse), paint)
        canvas.drawPath(sparkle(76f, 12f, 4.5f * pulse), paint)
        canvas.drawPath(sparkle(71f, 33f, 3.5f * pulse), paint)
        canvas.restore()
        postInvalidateOnAnimation()
    }
}

/** A small green (online) or grey (offline) status dot. */
class DotView(ctx: Context, var on: Boolean) : View(ctx) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    override fun onDraw(canvas: Canvas) {
        paint.color = if (on) Palette.GREEN else Palette.TEXT_MUTED
        canvas.drawCircle(width / 2f, height / 2f, min(width, height) / 2f, paint)
    }
}
