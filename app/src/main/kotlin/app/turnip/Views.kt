package app.turnip

import android.graphics.PorterDuffColorFilter

import android.graphics.PorterDuff

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.os.SystemClock
import android.util.Base64
import android.util.LruCache
import android.util.TypedValue
import android.view.View
import android.widget.ImageView
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** The turnip mark: white, or purple and green in color mode. */
class TurnipMark(ctx: Context) : ImageView(ctx) {
    init {
        setImageResource(if (Palette.colorMode) R.drawable.turnip_color else R.drawable.turnip_white)
        scaleType = ScaleType.FIT_CENTER
        adjustViewBounds = true
        contentDescription = "turnip"
    }
}

/**
 * The turnip logo from AliP's artwork: the slab "turnip" wordmark, its underline joined to the p,
 * and the turnip to the right. White normally; in color mode the underline turns purple and the
 * turnip uses its purple-and-green version. sizeSp sets the wordmark's height.
 */
class LogoView(ctx: Context, sizeSp: Float, var color: Int = Palette.WHITE, private val withMark: Boolean = true) : View(ctx) {
    private val word = BitmapFactory.decodeResource(ctx.resources, R.drawable.logo_word)
    private val mark = BitmapFactory.decodeResource(ctx.resources,
        if (Palette.colorMode) R.drawable.turnip_color else R.drawable.logo_mark)
    private val h = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sizeSp * 0.95f, ctx.resources.displayMetrics)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val dst = RectF()

    init { contentDescription = "turnip" }

    // Proportions measured from the artwork, in wordmark heights.
    private companion object {
        const val WORD_W = 2.8107f
        const val BAR_TOP = 0.8755f
        const val MARK_X = 3.1056f
        const val MARK_Y = 0.1077f
        const val MARK_W = 0.6298f
        const val MARK_H = 0.7678f
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = (if (withMark) (MARK_X + MARK_W) * h else WORD_W * h) + paddingLeft + paddingRight
        setMeasuredDimension(w.toInt() + 1, (h + paddingTop + paddingBottom).toInt() + 1)
    }

    override fun onDraw(canvas: Canvas) {
        val x0 = paddingLeft.toFloat(); val y0 = paddingTop.toFloat()
        dst.set(x0, y0, x0 + WORD_W * h, y0 + h)
        val split = y0 + BAR_TOP * h
        canvas.save(); canvas.clipRect(dst.left, dst.top, dst.right, split)
        paint.colorFilter = PorterDuffColorFilter(color, PorterDuff.Mode.SRC_IN)
        canvas.drawBitmap(word, null, dst, paint); canvas.restore()
        canvas.save(); canvas.clipRect(dst.left, split, dst.right, dst.bottom)
        val bar = if (Palette.colorMode) Palette.TURNIP_PURPLE else color
        paint.colorFilter = PorterDuffColorFilter(bar, PorterDuff.Mode.SRC_IN)
        canvas.drawBitmap(word, null, dst, paint); canvas.restore()
        if (!withMark) return
        // Fit the turnip into its box without stretching.
        val bw = MARK_W * h; val bh = MARK_H * h
        val sc = minOf(bw / mark.width, bh / mark.height)
        val mw = mark.width * sc; val mh = mark.height * sc
        val mx = x0 + MARK_X * h + (bw - mw) / 2; val my = y0 + MARK_Y * h + (bh - mh) / 2
        dst.set(mx, my, mx + mw, my + mh)
        paint.colorFilter = if (Palette.colorMode) null else PorterDuffColorFilter(color, PorterDuff.Mode.SRC_IN)
        canvas.drawBitmap(mark, null, dst, paint)
    }
}

/** The grey sound-wave bars behind the welcome screen. They hold still when reduce motion is on. */
class WaveView(ctx: Context) : View(ctx) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pattern = floatArrayOf(
        0.10f, 0.22f, 0.08f, 0.30f, 0.12f, 0.18f, 0.05f, 0.24f, 0.42f, 0.16f, 0.70f, 0.30f, 0.52f, 0.36f,
        0.20f, 0.40f, 0.14f, 0.26f, 0.48f, 0.34f, 0.62f, 0.28f, 0.44f, 0.20f, 0.56f, 0.38f, 0.66f, 0.30f,
    )
    private val animate = !Prefs.get(ctx).reduceMotion
    private val start = SystemClock.uptimeMillis()

    override fun onDraw(canvas: Canvas) {
        val barW = dp(9).toFloat()
        val step = barW + dp(9)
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
            val dist = abs((x + barW / 2f) - width / 2f) / (width / 2f)
            val c = if (Palette.colorMode && i % 5 == 2) Palette.TURNIP_PURPLE else if (Palette.colorMode && i % 7 == 4) Palette.TURNIP_GREEN else Palette.WAVE
            paint.color = colorWithAlpha(c, (120 + 135 * dist).toInt().coerceAtMost(255))
            canvas.drawRoundRect(RectF(x, cy - h / 2f, x + barW, cy + h / 2f), barW / 2f, barW / 2f, paint)
        }
        if (animate) postInvalidateOnAnimation()
    }
}

object Avatars {
    private val cache = LruCache<String, Bitmap>(60)
    fun bitmap(b64: String?): Bitmap? {
        if (b64.isNullOrEmpty()) return null
        val key = b64.length.toString() + b64.takeLast(24)
        cache.get(key)?.let { return it }
        return try {
            val bytes = Base64.decode(b64.substringAfter(","), Base64.DEFAULT)
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.also { cache.put(key, it) }
        } catch (e: Exception) { null }
    }
}

/**
 * A profile picture: the person's photo, the turnip mark for the helper bot, or their initial on their colour.
 * It can show a status dot and a green ring while they talk.
 */
class AvatarView(ctx: Context) : View(ctx) {
    var user: User? = null; set(v) { field = v; invalidate() }
    var showStatus = false; set(v) { field = v; invalidate() }
    var speaking = false; set(v) { if (field != v) { field = v; invalidate() } }
    var ringColor = 0; set(v) { field = v; invalidate() }
    var overrideStatus: String? = null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Fonts.bold(ctx); textAlign = Paint.Align.CENTER }
    private val round = Prefs.get(ctx).roundAvatars
    private val mark = BitmapFactory.decodeResource(resources, if (Palette.colorMode) R.drawable.turnip_color else R.drawable.turnip_white)

    private fun shape(canvas: Canvas, r: RectF, p: Paint) {
        if (round) canvas.drawOval(r, p) else canvas.drawRoundRect(r, r.width() * 0.28f, r.width() * 0.28f, p)
    }

    override fun onDraw(canvas: Canvas) {
        val u = user ?: return
        val size = min(width, height).toFloat()
        val ring = if (speaking || ringColor != 0) size * 0.07f else 0f
        val inset = if (ring > 0) ring * 1.6f else 0f
        val r = RectF(inset, inset, size - inset, size - inset)
        if (ring > 0) {
            paint.shader = null; paint.style = Paint.Style.STROKE; paint.strokeWidth = ring
            paint.color = if (speaking) Palette.GREEN else ringColor
            val rr = RectF(ring / 2, ring / 2, size - ring / 2, size - ring / 2)
            shape(canvas, rr, paint); paint.style = Paint.Style.FILL
        }
        val bmp = Avatars.bitmap(u.avatar)
        if (bmp != null) {
            val sh = BitmapShader(bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            val m = Matrix(); val sc = maxOf(r.width() / bmp.width, r.height() / bmp.height)
            m.setScale(sc, sc); m.postTranslate(r.left + (r.width() - bmp.width * sc) / 2, r.top + (r.height() - bmp.height * sc) / 2)
            sh.setLocalMatrix(m); paint.shader = sh; shape(canvas, r, paint); paint.shader = null
        } else if (u.bot && u.u == "turnip") {
            paint.shader = null; paint.color = if (Palette.colorMode) 0xFF2A2140.toInt() else 0xFF2A2A2A.toInt(); shape(canvas, r, paint)
            val s = r.width() * 0.62f
            val dst = RectF(r.centerX() - s / 2, r.centerY() - s / 2, r.centerX() + s / 2, r.centerY() + s / 2)
            val ar = mark.width.toFloat() / mark.height
            if (ar < 1) { val w = dst.height() * ar; dst.left = r.centerX() - w / 2; dst.right = r.centerX() + w / 2 }
            canvas.drawBitmap(mark, null, dst, paint)
        } else {
            val c = parseColor(u.color)
            paint.shader = LinearGradient(0f, 0f, size, size, c, shade(c, 0.6f), Shader.TileMode.CLAMP)
            shape(canvas, r, paint); paint.shader = null
            textPaint.color = textOn(c)
            textPaint.textSize = r.width() * 0.46f
            val letter = u.name.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "?"
            val fm = textPaint.fontMetrics
            canvas.drawText(letter, r.centerX(), r.centerY() - (fm.ascent + fm.descent) / 2f, textPaint)
        }
        if (showStatus) {
            val st = overrideStatus ?: u.status
            val d = size * 0.30f
            val cx = size - d / 2 - inset * 0.3f; val cy = size - d / 2 - inset * 0.3f
            paint.color = Palette.BLACK; canvas.drawCircle(cx, cy, d / 2, paint)
            paint.color = Palette.status(st); canvas.drawCircle(cx, cy, d / 2 - size * 0.045f, paint)
            if (st == "dnd") { paint.color = Palette.BLACK; canvas.drawRoundRect(RectF(cx - d * 0.2f, cy - d * 0.06f, cx + d * 0.2f, cy + d * 0.06f), d * 0.06f, d * 0.06f, paint) }
            if (st == "offline" || st == "invisible") { paint.color = Palette.BLACK; canvas.drawCircle(cx, cy, d * 0.16f, paint) }
        }
    }
}

/** A server's round icon: its picture, or its first letters on its colour. */
class ServerIconView(ctx: Context) : View(ctx) {
    var server: Server? = null; set(v) { field = v; invalidate() }
    var picked = false; set(v) { field = v; invalidate() }
    var unread = false; set(v) { field = v; invalidate() }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Fonts.bold(ctx); textAlign = Paint.Align.CENTER }

    override fun onDraw(canvas: Canvas) {
        val s = server ?: return
        val size = min(width, height).toFloat()
        val pad = size * 0.08f
        val r = RectF(pad, pad, size - pad, size - pad)
        val rad = if (picked) r.width() * 0.3f else r.width() / 2f
        val bmp = Avatars.bitmap(s.icon)
        if (bmp != null) {
            val sh = BitmapShader(bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            val m = Matrix(); val sc = maxOf(r.width() / bmp.width, r.height() / bmp.height)
            m.setScale(sc, sc); m.postTranslate(r.left + (r.width() - bmp.width * sc) / 2, r.top + (r.height() - bmp.height * sc) / 2)
            sh.setLocalMatrix(m); paint.shader = sh
            canvas.drawRoundRect(r, rad, rad, paint); paint.shader = null
        } else {
            val c = parseColor(s.color)
            paint.color = c; canvas.drawRoundRect(r, rad, rad, paint)
            textPaint.color = textOn(c)
            val initials = s.name.split(" ").filter { it.isNotBlank() }.take(2).joinToString("") { it.first().uppercase() }.ifEmpty { "?" }
            textPaint.textSize = r.width() * (if (initials.length > 1) 0.34f else 0.42f)
            val fm = textPaint.fontMetrics
            canvas.drawText(initials, r.centerX(), r.centerY() - (fm.ascent + fm.descent) / 2f, textPaint)
        }
        if (picked || unread) {
            paint.color = Palette.WHITE
            val h = if (picked) size * 0.5f else size * 0.16f
            canvas.drawRoundRect(RectF(-size * 0.06f, size / 2 - h / 2, size * 0.04f, size / 2 + h / 2), size * 0.05f, size * 0.05f, paint)
        }
    }
}

/** The sign up picture: a soft grey person with a shield and sparkles. */
class PersonShieldView(ctx: Context) : View(ctx) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val start = SystemClock.uptimeMillis()
    private val animate = !Prefs.get(ctx).reduceMotion
    private val accent get() = if (Palette.colorMode) Palette.TURNIP_PURPLE else 0xFFDADADA.toInt()
    private val accentDark get() = if (Palette.colorMode) 0xFF4B3A66.toInt() else 0xFF3A3A3A.toInt()

    private fun sparkle(cx: Float, cy: Float, r: Float): Path = Path().apply {
        moveTo(cx, cy - r); quadTo(cx, cy, cx + r * 0.85f, cy); quadTo(cx, cy, cx, cy + r)
        quadTo(cx, cy, cx - r * 0.85f, cy); quadTo(cx, cy, cx, cy - r); close()
    }

    override fun onDraw(canvas: Canvas) {
        val s = min(width, height) / 100f
        canvas.save()
        canvas.translate((width - 100f * s) / 2f, (height - 100f * s) / 2f)
        canvas.scale(s, s)
        val t = if (animate) (SystemClock.uptimeMillis() - start) / 1000f else 0f
        canvas.translate(0f, sin(t * 1.4f) * 1.2f)
        paint.shader = null; paint.color = accentDark
        canvas.drawCircle(51.5f, 31.5f, 16f, paint)
        canvas.drawRoundRect(RectF(26.5f, 53.5f, 79.5f, 93.5f), 18f, 18f, paint)
        paint.shader = LinearGradient(20f, 10f, 80f, 95f, 0xFFE6E6E6.toInt(), 0xFF9C9C9C.toInt(), Shader.TileMode.CLAMP)
        canvas.drawCircle(48f, 30f, 16f, paint)
        canvas.drawRoundRect(RectF(23f, 52f, 76f, 92f), 18f, 18f, paint)
        paint.shader = null
        val shield = Path().apply { moveTo(50f, 60f); lineTo(60f, 64f); cubicTo(60f, 74f, 56f, 80f, 50f, 84f); cubicTo(44f, 80f, 40f, 74f, 40f, 64f); close() }
        paint.color = if (Palette.colorMode) Palette.TURNIP_PURPLE else 0xFF2E2E2E.toInt()
        canvas.drawPath(shield, paint)
        paint.style = Paint.Style.STROKE; paint.strokeWidth = 2.2f; paint.strokeCap = Paint.Cap.ROUND; paint.color = Palette.WHITE
        canvas.drawPath(Path().apply { moveTo(45.5f, 71f); lineTo(48.8f, 74.5f); lineTo(54.8f, 67.5f) }, paint)
        paint.style = Paint.Style.FILL
        val pulse = 1f + 0.12f * cos(t * 2.2f)
        paint.color = if (Palette.colorMode) Palette.TURNIP_GREEN else accent
        canvas.drawPath(sparkle(66f, 22f, 8f * pulse), paint)
        canvas.drawPath(sparkle(76f, 12f, 4.5f * pulse), paint)
        canvas.drawPath(sparkle(71f, 33f, 3.5f * pulse), paint)
        canvas.restore()
        if (animate) postInvalidateOnAnimation()
    }
}

/** A small status dot. */
class DotView(ctx: Context, var status: String) : View(ctx) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    override fun onDraw(canvas: Canvas) {
        paint.color = Palette.status(status)
        canvas.drawCircle(width / 2f, height / 2f, min(width, height) / 2f, paint)
    }
}
