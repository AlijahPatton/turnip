package app.turnip

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.LruCache
import android.view.View
import java.io.File
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Customization looks. A profile or server has two theme colours and a banner pattern, and can
 * have a banner picture on top. A profile with no theme is turnip's default grey, like the app.
 */
object Looks {
    val GREY = listOf("#5C5C5C", "#2B2B2B")
    val PATTERNS = listOf("plain" to "plain", "stripes" to "stripes", "dots" to "dots", "waves" to "waves", "grid" to "grid", "diagonal" to "lines", "stars" to "stars")
    /** Ready-made colour pairs for the pickers. The first is the default grey. */
    val PRESETS = listOf(
        listOf("#5C5C5C", "#2B2B2B"), listOf("#F2C400", "#1A1A1A"), listOf("#A080C2", "#1B1426"), listOf("#8BB678", "#101A0C"),
        listOf("#EF4444", "#1F0A0A"), listOf("#3B82F6", "#0B1530"), listOf("#14B8A6", "#06201D"), listOf("#EC4899", "#250A18"),
        listOf("#F59E0B", "#24170A"), listOf("#9D74E0", "#F2C400"), listOf("#22C55E", "#0E1E14"), listOf("#FFFFFF", "#2B2B2B"),
    )

    fun colors(theme: List<String>?): IntArray {
        val t = theme ?: GREY
        return intArrayOf(parseColor(t.getOrNull(0), 0xFF5C5C5C.toInt()), parseColor(t.getOrNull(1), 0xFF2B2B2B.toInt()))
    }
    /** The profile bar and profile card gradient. */
    fun gradient(theme: List<String>?, o: GradientDrawable.Orientation = GradientDrawable.Orientation.LEFT_RIGHT): GradientDrawable {
        val c = colors(theme); return GradientDrawable(o, intArrayOf(c[0], c[1]))
    }
    /** Readable text over a theme: picked from the first colour. */
    fun textOver(theme: List<String>?) = textOn(colors(theme)[0])
}

/** Banners, custom emojis and stickers, fetched from the server by id and kept on the phone. */
object Assets {
    private val mem = LruCache<String, Bitmap>(120)
    private val waiting = HashMap<String, MutableList<(Bitmap?) -> Unit>>()
    private val main = Handler(Looper.getMainLooper())
    private val safe = Regex("^[A-Za-z0-9_-]{4,24}$")

    private fun dir(ctx: Context) = File(ctx.cacheDir, "assets").apply { mkdirs() }

    fun cached(id: String?): Bitmap? = if (id == null) null else mem.get(id)

    /** Calls back on the main thread with the picture, or null. */
    fun get(ctx: Context, id: String?, cb: (Bitmap?) -> Unit) {
        if (id == null || !safe.matches(id)) { cb(null); return }
        mem.get(id)?.let { cb(it); return }
        val list = waiting[id]
        if (list != null) { list.add(cb); return }
        waiting[id] = mutableListOf(cb)
        val f = File(dir(ctx), id)
        Thread {
            val bmp = if (f.exists()) try { BitmapFactory.decodeFile(f.path) } catch (e: Exception) { null } else null
            main.post {
                if (bmp != null) done(id, bmp)
                else Net.call("asset", "id" to id) { d, _ ->
                    val data = d?.optString("data")
                    if (data.isNullOrEmpty()) { done(id, null); return@call }
                    Thread {
                        val b = try {
                            val bytes = Base64.decode(data.substringAfter(","), Base64.DEFAULT)
                            f.writeBytes(bytes)
                            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                        } catch (e: Exception) { null }
                        main.post { done(id, b) }
                    }.start()
                }
            }
        }.start()
    }

    private fun done(id: String, b: Bitmap?) {
        if (b != null) mem.put(id, b)
        val cbs = waiting.remove(id) ?: return
        for (c in cbs) c(b)
    }

    fun clear(ctx: Context): Long {
        mem.evictAll()
        var n = 0L
        dir(ctx).listFiles()?.forEach { n += it.length(); it.delete() }
        return n
    }

    fun size(ctx: Context): Long = dir(ctx).listFiles()?.sumOf { it.length() } ?: 0L
}

/**
 * A banner: the theme gradient with its pattern, and the banner picture on top when there is one.
 * Used on profiles, the profile bar, server headers and explore.
 */
class BannerView(ctx: Context) : View(ctx) {
    var theme: List<String>? = null; set(v) { field = v; invalidate() }
    var pattern: String = "plain"; set(v) { field = v; invalidate() }
    var seed: String = ""; set(v) { field = v; invalidate() }
    var radiusTop = 0f; set(v) { field = v; invalidate() }
    var radiusBottom = 0f; set(v) { field = v; invalidate() }
    /** fade the bottom into black, as on the server header */
    var fadeBottom = false; set(v) { field = v; invalidate() }
    var picture: Bitmap? = null; set(v) { field = v; invalidate() }
    private var pictureId: String? = null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val showBanners = Prefs.get(ctx).showBanners

    fun banner(id: String?) {
        if (id == pictureId) return
        pictureId = id; picture = null
        if (id == null || !showBanners) return
        Assets.cached(id)?.let { picture = it; return }
        Assets.get(context, id) { b -> if (pictureId == id) picture = b }
    }

    fun set(theme: List<String>?, pattern: String, banner: String?, seed: String = "") {
        this.theme = theme; this.pattern = pattern; this.seed = seed; banner(banner)
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat(); val h = height.toFloat(); if (w <= 0 || h <= 0) return
        val path = Path().apply {
            addRoundRect(RectF(0f, 0f, w, h), floatArrayOf(radiusTop, radiusTop, radiusTop, radiusTop, radiusBottom, radiusBottom, radiusBottom, radiusBottom), Path.Direction.CW)
        }
        canvas.save(); canvas.clipPath(path)
        val c = Looks.colors(theme)
        paint.shader = LinearGradient(0f, 0f, w, h, c[0], c[1], Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, w, h, paint); paint.shader = null
        val pic = picture
        if (pic != null) {
            val sc = maxOf(w / pic.width, h / pic.height)
            val dw = pic.width * sc; val dh = pic.height * sc
            canvas.drawBitmap(pic, null, RectF((w - dw) / 2, (h - dh) / 2, (w + dw) / 2, (h + dh) / 2), paint)
        } else drawPattern(canvas, w, h, c)
        if (fadeBottom) {
            paint.shader = LinearGradient(0f, h * 0.35f, 0f, h, 0x00000000, Palette.BLACK, Shader.TileMode.CLAMP)
            canvas.drawRect(0f, 0f, w, h, paint); paint.shader = null
        }
        canvas.restore()
    }

    private fun drawPattern(canvas: Canvas, w: Float, h: Float, c: IntArray) {
        val rnd = java.util.Random(seed.hashCode().toLong())
        val ink = colorWithAlpha(c[1], 150)
        val light = colorWithAlpha(c[0], 110)
        paint.style = Paint.Style.FILL
        val u = dp(1).toFloat()
        when (pattern) {
            "stripes" -> { // bold diagonal stripes, like the yellow and black banner in the design
                paint.color = ink
                val sw = 26 * u
                var x = -h
                while (x < w + h) {
                    canvas.drawPath(Path().apply { moveTo(x, h); lineTo(x + sw, h); lineTo(x + sw + h, 0f); lineTo(x + h, 0f); close() }, paint)
                    x += sw * 2
                }
            }
            "dots" -> {
                paint.color = ink; val gap = 18 * u
                var y = gap / 2; var row = 0
                while (y < h + gap) { var x = if (row % 2 == 0) gap / 2 else gap; while (x < w + gap) { canvas.drawCircle(x, y, 3.2f * u, paint); x += gap }; y += gap; row++ }
            }
            "waves" -> {
                paint.style = Paint.Style.STROKE; paint.strokeWidth = 3 * u; paint.color = ink
                var y = 10 * u
                while (y < h + 20 * u) {
                    val p = Path(); p.moveTo(0f, y)
                    var x = 0f; while (x <= w) { p.lineTo(x, y + sin(x / (22 * u)) * 6 * u); x += 4 * u }
                    canvas.drawPath(p, paint); y += 16 * u
                }
                paint.style = Paint.Style.FILL
            }
            "grid" -> {
                paint.color = ink; val gap = 22 * u
                var x = 0f; while (x < w) { canvas.drawRect(x, 0f, x + u, h, paint); x += gap }
                var y = 0f; while (y < h) { canvas.drawRect(0f, y, w, y + u, paint); y += gap }
            }
            "diagonal" -> {
                paint.style = Paint.Style.STROKE; paint.strokeWidth = 1.5f * u; paint.color = ink
                var x = -h; while (x < w) { canvas.drawLine(x, h, x + h, 0f, paint); x += 12 * u }
                paint.style = Paint.Style.FILL
            }
            "stars" -> {
                val n = ((w * h) / (900 * u * u)).toInt().coerceIn(8, 90)
                for (i in 0 until n) {
                    val x = rnd.nextFloat() * w; val y = rnd.nextFloat() * h; val r = (2 + rnd.nextFloat() * 5) * u
                    paint.color = if (i % 3 == 0) light else ink
                    canvas.drawPath(star(x, y, r), paint)
                }
            }
            else -> {}
        }
    }

    private fun star(cx: Float, cy: Float, r: Float): Path = Path().apply {
        for (i in 0 until 10) {
            val a = Math.PI / 5 * i - Math.PI / 2
            val rr = if (i % 2 == 0) r else r * 0.45f
            val x = cx + (cos(a) * rr).toFloat(); val y = cy + (sin(a) * rr).toFloat()
            if (i == 0) moveTo(x, y) else lineTo(x, y)
        }
        close()
    }
}

/** A small rounded badge: icon plus words, on a see-through dark chip. */
fun BaseActivity.badgeChip(res: Int, text: String, tint: Int = Palette.WHITE): View {
    val b = horizontal().apply { setPadding(dp(8), dp(4), dp(10), dp(4)); background = rounded(colorWithAlpha(Palette.BLACK, 150), dp(12).toFloat()) }
    b.addIcon(icon(res, tint, 14, 18), 18)
    b.addView(label(text, 12f, Fonts.bold(this)), lp(WRAP, WRAP).margins(l = dp(4)))
    return b
}

/** What each profile badge looks like. */
object Badges {
    fun info(b: String): Pair<Int, String>? = when (b) {
        "owner" -> R.drawable.ic_crown to "turnip owner"
        "bot" -> R.drawable.ic_bolt to "turnip bot"
        "staff" -> R.drawable.ic_shield to "turnip staff"
        "supporter" -> R.drawable.ic_favorite to "supporter"
        "bug_hunter" -> R.drawable.ic_bug to "bug hunter"
        "artist" -> R.drawable.ic_palette to "artist"
        "tester" -> R.drawable.ic_science to "tester"
        "early" -> R.drawable.ic_schedule to "early member"
        else -> null
    }
    fun color(b: String): Int = when (b) {
        "owner" -> Palette.YELLOW
        "staff" -> Palette.TURNIP_PURPLE
        "supporter" -> 0xFFEC4899.toInt()
        "bug_hunter" -> Palette.GREEN
        "artist" -> 0xFF3B82F6.toInt()
        "tester" -> 0xFF14B8A6.toInt()
        else -> Palette.WHITE
    }
}

@Suppress("unused")
private fun minOf3(a: Float, b: Float, c: Float) = min(a, min(b, c))
