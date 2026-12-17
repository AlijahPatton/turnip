package app.turnip

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.Spannable
import android.text.Spanned
import android.text.style.ReplacementSpan
import android.util.LruCache
import android.widget.ImageView
import android.widget.TextView
import org.json.JSONArray

/**
 * turnip's emoji set: every emoji drawn as Twemoji (assets/emoji/<code>.webp, flat art by Twitter and
 * the jdecked/twemoji project, CC-BY 4.0), so they look the same on every phone.
 * emoji.tsv lists code, file, name, category and order.
 */
object EmojiSet {
    class E(val text: String, val file: String, val name: String, val category: String, val order: Int)

    val CATEGORIES = listOf(
        "Smileys & Emotion" to "smileys", "People & Body" to "people", "Animals & Nature" to "nature", "Food & Drink" to "food",
        "Activities" to "activities", "Travel & Places" to "places", "Objects" to "objects", "Symbols" to "symbols", "Flags" to "flags",
    )
    @Volatile private var list: List<E> = emptyList()
    /** codepoints without FE0F, joined by '-', to the file */
    private val byKey = HashMap<String, String>()
    private var longest = 1
    @Volatile var loaded = false; private set
    private val cache = object : LruCache<String, Bitmap>(12 * 1024 * 1024) { override fun sizeOf(k: String, v: Bitmap) = v.byteCount }
    private val main = Handler(Looper.getMainLooper())

    private fun key(cps: List<Int>) = cps.filter { it != 0xFE0F }.joinToString("-") { Integer.toHexString(it) }

    /** Reads the emoji list once. Safe to call from any thread. */
    @Synchronized fun load(ctx: Context) {
        if (loaded) return
        val out = ArrayList<E>(3400)
        try {
            ctx.assets.open("emoji.tsv").bufferedReader().useLines { lines ->
                for (line in lines) {
                    val f = line.split('\t'); if (f.size < 5) continue
                    val cps = f[0].split('-').map { it.toInt(16) }
                    val text = String(cps.toIntArray(), 0, cps.size)
                    byKey[key(cps)] = f[1]; longest = maxOf(longest, cps.count { it != 0xFE0F })
                    out.add(E(text, f[1], f[2], f[3], f[4].toIntOrNull() ?: 0))
                }
            }
        } catch (_: Exception) {}
        list = out; loaded = true
    }

    fun fileOf(text: String): String? {
        val cps = ArrayList<Int>(); var i = 0
        while (i < text.length) { val c = text.codePointAt(i); cps.add(c); i += Character.charCount(c) }
        return byKey[key(cps)]
    }

    fun nameOf(text: String): String? { val f = fileOf(text) ?: return null; return list.firstOrNull { it.file == f }?.name }

    fun warm(ctx: Context) { if (!loaded) Thread { load(ctx.applicationContext) }.start() }

    /** Emojis for the picker: one category, or every name containing [search]. Skin-tone versions are left out. */
    fun pick(category: String?, search: String = ""): List<E> {
        val q = search.trim().lowercase().replace(' ', '_')
        return list.filter { it.category.isNotEmpty() && (if (q.isNotEmpty()) it.name.contains(q) else it.category == category) }.sortedBy { it.order }
    }

    fun bitmap(ctx: Context, file: String, size: Int): Bitmap? {
        val bucket = if (size <= 48) 48 else if (size <= 96) 96 else 160
        val k = "$file@$bucket"
        cache.get(k)?.let { return it }
        return try {
            val sample = if (bucket <= 48) 2 else 1
            val b = ctx.assets.open("emoji/$file.webp").use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) } ?: return null
            val s = if (b.width > bucket) Bitmap.createScaledBitmap(b, bucket, bucket, true).also { if (it !== b) b.recycle() } else b
            cache.put(k, s); s
        } catch (_: Exception) { null }
    }

    /** Replaces emoji in [sb] with turnip's emoji pictures, skipping ranges that already have a picture. */
    fun decorate(ctx: Context, sb: Spannable, size: Int) {
        if (!loaded) { load(ctx) }
        if (byKey.isEmpty()) return
        val s = sb.toString()
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            val cand = cp == 0x23 || cp == 0x2A || cp in 0x30..0x39 || cp == 0xA9 || cp == 0xAE || cp in 0x2000..0x3300 || cp >= 0x1F000
            if (!cand) { i += Character.charCount(cp); continue }
            // longest match first: gather up to [longest] codepoints (FE0F doesn't count)
            val cps = ArrayList<Int>(); val ends = ArrayList<Int>()
            var j = i
            while (j < s.length && cps.count { it != 0xFE0F } < longest) { val c = s.codePointAt(j); cps.add(c); j += Character.charCount(c); ends.add(j) }
            var matched = -1; var file: String? = null
            for (n in cps.size downTo 1) {
                if (cps[n - 1] == 0xFE0F && n > 1) continue
                val f = byKey[key(cps.subList(0, n))]
                if (f != null) { file = f; matched = ends[n - 1]; if (matched < s.length && s.codePointAt(matched) == 0xFE0F) matched++; break }
            }
            if (file != null && sb.getSpans(i, matched, ReplacementSpan::class.java).isEmpty()) {
                sb.setSpan(AssetEmojiSpan(ctx.applicationContext, file, size), i, matched, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                i = matched
            } else i += Character.charCount(cp)
        }
    }

    /** True when [t] might hold an emoji, so plain text skips the slower look. */
    fun hasCandidate(t: CharSequence): Boolean { for (i in t.indices) { val c = t[i]; if (c.code >= 0x2000 || c == '\u00A9' || c == '\u00AE') return true }; return false }

    fun apply(tv: TextView, size: Int = (tv.textSize * 1.3f).toInt()) {
        if (!Prefs.get(tv.context).turnipEmoji) return
        val sb = android.text.SpannableStringBuilder(tv.text)
        decorate(tv.context, sb, size); tv.text = sb
    }
}

/** A TextView that draws every emoji in it with Twemoji. Every label in turnip is one of these. */
open class EmojiTextView(ctx: Context) : TextView(ctx) {
    override fun setText(text: CharSequence?, type: BufferType?) {
        if (text != null && text.isNotEmpty() && EmojiSet.hasCandidate(text) && Prefs.get(context).turnipEmoji) {
            val sb: Spannable = if (text is Spannable) text else android.text.SpannableString(text)
            EmojiSet.decorate(context, sb, (textSize * 1.25f).toInt())
            super.setText(sb, BufferType.SPANNABLE)
        } else super.setText(text, type)
    }
}

/** Keeps Twemoji in a text box as you type. */
fun android.widget.EditText.twemoji() {
    if (!Prefs.get(context).turnipEmoji) return
    addTextChangedListener(object : android.text.TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        override fun afterTextChanged(e: android.text.Editable) { if (EmojiSet.hasCandidate(e)) EmojiSet.decorate(context, e, (textSize * 1.25f).toInt()) }
    })
}

/** One emoji drawn from turnip's emoji set. */
class AssetEmojiSpan(private val ctx: Context, private val file: String, private val size: Int) : ReplacementSpan() {
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    override fun getSize(paint: Paint, text: CharSequence, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int {
        if (fm != null) { val p = paint.fontMetricsInt; val extra = size - (p.descent - p.ascent); fm.ascent = p.ascent - maxOf(0, extra); fm.descent = p.descent; fm.top = fm.ascent; fm.bottom = fm.descent }
        return size + size / 10
    }
    override fun draw(canvas: Canvas, text: CharSequence, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: Paint) {
        val b = EmojiSet.bitmap(ctx, file, size) ?: return
        val t = (bottom - size).toFloat()
        canvas.drawBitmap(b, null, RectF(x, t, x + size, t + size), this.paint)
    }
}

/**
 * turnip's built-in sticker packs: animated Fluent Emoji (assets/stickers/<pack>/<name>.webp).
 * In messages their ids start with "t:", so the server knows they come with the app.
 */
object Stickers {
    class Pack(val id: String, val title: String, val items: List<Sticker>)
    private var packs: List<Pack>? = null
    private val main = Handler(Looper.getMainLooper())

    fun packs(ctx: Context): List<Pack> = packs ?: try {
        val a = JSONArray(ctx.assets.open("stickers.json").bufferedReader().readText())
        a.objects().map { p -> Pack(p.getString("pack"), p.getString("title"), p.getJSONArray("items").objects().map { Sticker("t:" + it.getString("id"), it.getString("name").replace('_', ' ')) }) }
    } catch (_: Exception) { emptyList() }.also { packs = it }

    fun isBuiltin(id: String) = id.startsWith("t:")
    private fun path(id: String) = "stickers/" + id.removePrefix("t:") + ".webp"

    /**
     * Shows a built-in sticker in [iv]. Moving stickers play on Android 9 and up when [animate] is on;
     * otherwise (and on older phones) the first frame shows.
     */
    fun show(iv: ImageView, id: String, animate: Boolean) {
        val ctx = iv.context.applicationContext
        iv.tag = id
        Thread {
            var d: Drawable? = null; var b: Bitmap? = null
            try {
                if (animate && Build.VERSION.SDK_INT >= 28) {
                    d = android.graphics.ImageDecoder.decodeDrawable(android.graphics.ImageDecoder.createSource(ctx.assets, path(id)))
                } else b = ctx.assets.open(path(id)).use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = if (animate) 1 else 2 }) }
            } catch (_: Exception) {}
            main.post {
                if (iv.tag != id) return@post
                if (d != null) {
                    iv.setImageDrawable(d)
                    if (Build.VERSION.SDK_INT >= 28 && d is android.graphics.drawable.AnimatedImageDrawable) d.start()
                } else if (b != null) iv.setImageBitmap(b)
            }
        }.start()
    }
}
