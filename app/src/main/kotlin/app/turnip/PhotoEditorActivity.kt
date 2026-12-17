package app.turnip

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RectF
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import java.io.File
import java.io.FileOutputStream

/**
 * turnip's photo editor, used before a picture is sent or set as an avatar, icon or banner:
 * crop (free, square or banner shape), rotate, flip, filters, brightness, contrast and colour,
 * drawing, text, and emoji or stickers on top. Everything can be undone. Returns a PNG file.
 */
class PhotoEditorActivity : BaseActivity() {
    companion object {
        const val EXTRA_ASPECT = "aspect" // "free", "square" or "banner"
        const val EXTRA_TITLE = "title"
        private const val MAX_SIDE = 1600

        val FILTERS = listOf("none", "mono", "sepia", "warm", "cool", "vivid", "fade", "turnip")

        /** Opens the editor on [uri]. The result comes back to [code] + 1000 with the edited picture's uri. */
        fun open(a: BaseActivity, uri: Uri, code: Int, aspect: String, title: String = "edit picture") {
            a.startActivityForResult(Intent(a, PhotoEditorActivity::class.java).setData(uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).putExtra(EXTRA_ASPECT, aspect).putExtra(EXTRA_TITLE, title), code + 1000)
        }

        /** Sends a freshly picked picture through the editor when that setting is on. True if the editor took it. */
        fun maybeEdit(a: BaseActivity, requestCode: Int, uri: Uri, aspect: String, title: String = "edit picture"): Boolean {
            if (requestCode >= 1000 || !a.prefs.photoEditor) return false
            open(a, uri, requestCode, aspect, title); return true
        }

        fun filterMatrix(name: String): ColorMatrix = ColorMatrix().apply {
            when (name) {
                "mono" -> setSaturation(0f)
                "sepia" -> { setSaturation(0f); postConcat(ColorMatrix().apply { setScale(1.07f, 0.95f, 0.8f, 1f) }) }
                "warm" -> setScale(1.1f, 1.0f, 0.86f, 1f)
                "cool" -> setScale(0.88f, 1.0f, 1.12f, 1f)
                "vivid" -> setSaturation(1.6f)
                "fade" -> set(floatArrayOf(0.82f, 0f, 0f, 0f, 26f, 0f, 0.82f, 0f, 0f, 26f, 0f, 0f, 0.82f, 0f, 30f, 0f, 0f, 0f, 1f, 0f))
                "turnip" -> { setSaturation(0.55f); postConcat(ColorMatrix(floatArrayOf(1.02f, 0f, 0f, 0f, 18f, 0f, 0.88f, 0f, 0f, 4f, 0f, 0f, 1.08f, 0f, 30f, 0f, 0f, 0f, 1f, 0f))) }
            }
        }
    }

    /** Something placed on the picture: text, an emoji or a sticker. Positions are in picture pixels. */
    class Layer(val bmp: Bitmap, var cx: Float, var cy: Float, var scale: Float) {
        fun copy() = Layer(bmp, cx, cy, scale)
        fun bounds() = RectF(cx - bmp.width * scale / 2, cy - bmp.height * scale / 2, cx + bmp.width * scale / 2, cy + bmp.height * scale / 2)
    }

    class Stroke(val pts: ArrayList<PointF>, val color: Int, val width: Float) {
        fun copy() = Stroke(ArrayList(pts.map { PointF(it.x, it.y) }), color, width)
    }

    /** One step of the edit, kept for undo. */
    class Snap(val base: Bitmap, val filter: String, val bright: Float, val contrast: Float, val sat: Float,
               val layers: List<Layer>, val strokes: List<Stroke>, val crop: RectF)

    private lateinit var base: Bitmap
    private var filter = "none"
    private var bright = 0f      // -1..1
    private var contrast = 1f    // 0.5..1.5
    private var sat = 1f         // 0..2
    private val layers = ArrayList<Layer>()
    private val strokes = ArrayList<Stroke>()
    private lateinit var crop: RectF
    private val undo = ArrayList<Snap>()
    private var aspect = "free"
    private var ratio = 0f       // width / height, 0 when free
    private var mode = "crop"
    private var brushColor = 0xFFFFFFFF.toInt()
    private var brushSize = 1f
    private lateinit var canvasView: EditorView
    private lateinit var tools: FrameLayout
    private lateinit var tabs: LinearLayout
    private lateinit var undoBtn: View

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val src = intent.data ?: run { finish(); return }
        aspect = intent.getStringExtra(EXTRA_ASPECT) ?: "free"
        val b = load(src) ?: run { toast("couldn't open that picture", Popup.Kind.ERROR); setResult(RESULT_CANCELED); finish(); return }
        base = b
        ratio = ratioFor(aspect)
        crop = defaultCrop()

        val root = vertical().apply { setBackgroundColor(Palette.BLACK) }
        undoBtn = iconButton(R.drawable.ic_undo, "undo") { stepBack() }
        val done = iconButton(R.drawable.ic_check, "done", Palette.ACCENT) { finishEdit() }
        root.addView(topBar(intent.getStringExtra(EXTRA_TITLE) ?: "edit picture", undoBtn, done), lp())
        canvasView = EditorView(this)
        root.addView(canvasView, lp(MATCH, 0, 1f))
        tools = FrameLayout(this).apply { setPadding(dp(12), dp(8), dp(12), dp(4)) }
        root.addView(tools, lp(MATCH, dp(112)))
        tabs = horizontal().apply { gravity = Gravity.CENTER; setPadding(dp(6), dp(4), dp(6), dp(14)) }
        root.addView(android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; isFillViewport = true; addView(tabs) }, lp())
        setContentView(root)
        brushSize = base.width / 120f
        showTabs(); showTools()
    }

    private fun ratioFor(a: String) = when (a) { "square" -> 1f; "banner" -> 3f; else -> 0f }

    private fun defaultCrop(): RectF {
        val w = base.width.toFloat(); val h = base.height.toFloat()
        if (ratio <= 0f) return RectF(0f, 0f, w, h)
        return if (w / h > ratio) { val cw = h * ratio; RectF((w - cw) / 2, 0f, (w + cw) / 2, h) } else { val ch = w / ratio; RectF(0f, (h - ch) / 2, w, (h + ch) / 2) }
    }

    private fun load(uri: Uri): Bitmap? = try {
        val b = if (Build.VERSION.SDK_INT >= 28) {
            android.graphics.ImageDecoder.decodeBitmap(android.graphics.ImageDecoder.createSource(contentResolver, uri)) { d, info, _ ->
                val s = info.size; val sc = minOf(1f, MAX_SIDE.toFloat() / maxOf(s.width, s.height))
                if (sc < 1f) d.setTargetSize((s.width * sc).toInt().coerceAtLeast(1), (s.height * sc).toInt().coerceAtLeast(1))
                d.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE; d.isMutableRequired = false
            }
        } else {
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, o) }
            var sample = 1; while (maxOf(o.outWidth, o.outHeight) / sample > MAX_SIDE * 2) sample *= 2
            contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) }?.let { raw ->
                val sc = minOf(1f, MAX_SIDE.toFloat() / maxOf(raw.width, raw.height))
                if (sc < 1f) Bitmap.createScaledBitmap(raw, (raw.width * sc).toInt(), (raw.height * sc).toInt(), true) else raw
            }
        }
        b?.let { if (it.config != Bitmap.Config.ARGB_8888) it.copy(Bitmap.Config.ARGB_8888, false) else it }
    } catch (_: Throwable) { null }

    // ---------- undo ----------
    private fun snapshot() = Snap(base, filter, bright, contrast, sat, layers.map { it.copy() }, strokes.map { it.copy() }, RectF(crop))
    private fun remember() { undo.add(snapshot()); if (undo.size > 20) undo.removeAt(0); undoBtn.alpha = 1f }
    private fun stepBack() {
        val s = undo.removeLastOrNull() ?: run { toast("nothing to undo"); return }
        base = s.base; filter = s.filter; bright = s.bright; contrast = s.contrast; sat = s.sat
        layers.clear(); layers.addAll(s.layers); strokes.clear(); strokes.addAll(s.strokes); crop = s.crop
        undoBtn.alpha = if (undo.isEmpty()) 0.4f else 1f
        showTools(); canvasView.invalidate()
    }

    // ---------- colour ----------
    private fun colorMatrix(): ColorMatrix {
        val m = filterMatrix(filter)
        m.postConcat(ColorMatrix().apply { setSaturation(sat) })
        val t = (1 - contrast) * 128f + bright * 110f
        m.postConcat(ColorMatrix(floatArrayOf(contrast, 0f, 0f, 0f, t, 0f, contrast, 0f, 0f, t, 0f, 0f, contrast, 0f, t, 0f, 0f, 0f, 1f, 0f)))
        return m
    }

    // ---------- rotate and flip ----------
    private fun rotate() {
        remember()
        val h = base.height.toFloat()
        base = Bitmap.createBitmap(base, 0, 0, base.width, base.height, Matrix().apply { postRotate(90f) }, true)
        fun t(p: PointF) { val x = p.x; p.x = h - p.y; p.y = x }
        for (l in layers) { val p = PointF(l.cx, l.cy); t(p); l.cx = p.x; l.cy = p.y }
        for (s in strokes) for (p in s.pts) t(p)
        crop = defaultCrop(); canvasView.invalidate()
    }

    private fun flip() {
        remember()
        val w = base.width.toFloat()
        base = Bitmap.createBitmap(base, 0, 0, base.width, base.height, Matrix().apply { postScale(-1f, 1f) }, true)
        for (l in layers) l.cx = w - l.cx
        for (s in strokes) for (p in s.pts) p.x = w - p.x
        crop = RectF(w - crop.right, crop.top, w - crop.left, crop.bottom); canvasView.invalidate()
    }

    // ---------- the tool rows ----------
    private val TABS = listOf(
        Triple("crop", R.drawable.ic_crop, "crop"), Triple("filter", R.drawable.ic_filter, "filters"),
        Triple("adjust", R.drawable.ic_brightness_6, "adjust"), Triple("draw", R.drawable.ic_brush, "draw"),
        Triple("text", R.drawable.ic_text_fields, "text"), Triple("sticker", R.drawable.ic_add_reaction, "stickers"),
    )

    private fun showTabs() {
        tabs.removeAllViews()
        for ((key, res, name) in TABS) {
            val on = key == mode
            val col = vertical().apply {
                gravity = Gravity.CENTER_HORIZONTAL; isClickable = true; setPadding(dp(10), dp(6), dp(10), dp(6))
                background = pressable(rounded(if (on) Palette.CHIP_ON else 0, dp(14).toFloat()))
                setOnClickListener { mode = key; showTabs(); showTools(); canvasView.invalidate() }
            }
            col.addView(icon(res, if (on) Palette.WHITE else Palette.TEXT_DIM, 22, 26), lp(dp(26), dp(26)))
            col.addView(label(name, 11.5f, Fonts.regular(this), if (on) Palette.WHITE else Palette.TEXT_DIM).apply { gravity = Gravity.CENTER }, lp(WRAP, WRAP))
            tabs.addView(col, lp(WRAP, WRAP).margins(l = dp(2), r = dp(2)))
        }
    }

    private fun chip(text: String, on: Boolean, f: () -> Unit) = label(text, 13f, Fonts.bold(this), if (on) Palette.ON_ACCENT else Palette.TEXT_DIM).apply {
        setPadding(dp(14), dp(8), dp(14), dp(8)); isClickable = true
        background = pressable(rounded(if (on) Palette.ACCENT else Palette.PANEL, dp(18).toFloat()))
        setOnClickListener { f() }
    }

    private fun row() = horizontal().apply { gravity = Gravity.CENTER_VERTICAL }

    private fun slider(name: String, value: Float, min: Float, max: Float, set: (Float) -> Unit): View {
        val r = row()
        r.addView(label(name, 13f, Fonts.regular(this), Palette.TEXT_DIM), lp(dp(76), WRAP))
        r.addView(SeekBar(this).apply {
            this.max = 200; progress = ((value - min) / (max - min) * 200).toInt()
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar, p: Int, user: Boolean) { if (user) { set(min + (max - min) * p / 200f); canvasView.invalidate() } }
                override fun onStartTrackingTouch(sb: SeekBar) { remember() }
                override fun onStopTrackingTouch(sb: SeekBar) {}
            })
        }, lp(0, WRAP, 1f))
        return r
    }

    private fun showTools() {
        tools.removeAllViews()
        val box = vertical().apply { gravity = Gravity.CENTER_VERTICAL }
        when (mode) {
            "crop" -> {
                val r = row()
                if (aspect == "free") {
                    for ((k, n) in listOf("free" to "free", "square" to "square", "banner" to "3:1")) r.addView(chip(n, ratioFor(k) == ratio) {
                        remember(); ratio = ratioFor(k); crop = defaultCrop(); showTools(); canvasView.invalidate()
                    }, lp(WRAP, WRAP).margins(r = dp(6)))
                } else r.addView(label(if (aspect == "square") "square crop" else "banner crop (3:1)", 13f, Fonts.regular(this), Palette.TEXT_DIM), lp(0, WRAP, 1f))
                box.addView(r, lp())
                val r2 = row().apply { setPadding(0, dp(8), 0, 0) }
                r2.addIcon(iconButton(R.drawable.ic_rotate_right, "rotate") { rotate() }.apply { background = pressable(oval(Palette.PANEL)) }, 44, 0, 8)
                r2.addIcon(iconButton(R.drawable.ic_flip, "flip") { flip() }.apply { background = pressable(oval(Palette.PANEL)) }, 44, 0, 8)
                r2.addView(label("drag the corners to crop", 12.5f, Fonts.regular(this), Palette.TEXT_MUTED), lp(0, WRAP, 1f).margins(l = dp(6)))
                box.addView(r2, lp())
            }
            "filter" -> {
                val r = row()
                for (f in FILTERS) r.addView(filterChip(f), lp(dp(68), dp(88)).margins(r = dp(6)))
                box.addView(android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(r) }, lp())
            }
            "adjust" -> {
                box.addView(slider("brightness", bright, -1f, 1f) { bright = it }, lp())
                box.addView(slider("contrast", contrast, 0.5f, 1.5f) { contrast = it }, lp())
                box.addView(slider("colour", sat, 0f, 2f) { sat = it }, lp())
            }
            "draw" -> {
                box.addView(swatches(), lp())
                box.addView(slider("brush", brushSize / (base.width / 120f), 0.3f, 4f) { brushSize = it * base.width / 120f }, lp().margins(t = dp(6)))
            }
            "text" -> {
                box.addView(swatches(), lp())
                box.addView(primaryButton("add text").apply { setOnClickListener { addText() } }, lp().margins(t = dp(8)))
            }
            "sticker" -> {
                box.addView(label("put emoji and stickers on the picture. drag to move, pinch to resize, hold to remove.", 12.5f, Fonts.regular(this), Palette.TEXT_MUTED), lp())
                box.addView(primaryButton("choose one").apply { setOnClickListener { pickSticker() } }, lp().margins(t = dp(8)))
            }
        }
        tools.addView(box, flp(MATCH, MATCH))
    }

    private fun filterChip(f: String): View {
        val col = vertical().apply { gravity = Gravity.CENTER_HORIZONTAL; isClickable = true; setOnClickListener { if (filter != f) { remember(); filter = f; showTools(); canvasView.invalidate() } } }
        val th = thumb()
        val iv = ImageView(this).apply {
            setImageBitmap(th); scaleType = ImageView.ScaleType.CENTER_CROP; colorFilter = ColorMatrixColorFilter(filterMatrix(f))
            background = rounded(0, dp(12).toFloat(), if (f == filter) Palette.ACCENT else 0, dp(2)); setPadding(dp(3), dp(3), dp(3), dp(3)); clipToOutline = true
        }
        col.addView(iv, lp(dp(62), dp(62)))
        col.addView(label(f, 11.5f, Fonts.regular(this), if (f == filter) Palette.WHITE else Palette.TEXT_DIM).apply { gravity = Gravity.CENTER }, lp(WRAP, WRAP).margins(t = dp(4)))
        return col
    }

    private var thumbOf: Bitmap? = null; private var thumbBmp: Bitmap? = null
    private fun thumb(): Bitmap {
        if (thumbOf === base) thumbBmp?.let { return it }
        val s = 120f / maxOf(base.width, base.height)
        return Bitmap.createScaledBitmap(base, (base.width * s).toInt().coerceAtLeast(1), (base.height * s).toInt().coerceAtLeast(1), true).also { thumbOf = base; thumbBmp = it }
    }

    private val COLORS = listOf(0xFFFFFFFF, 0xFF111111, 0xFFEF4444, 0xFFF59E0B, 0xFFFACC15, 0xFF22C55E, 0xFF3B82F6, 0xFF9D74E0, 0xFFEC4899).map { it.toInt() }

    private fun swatches(): View {
        val r = row()
        for (c in COLORS) r.addView(View(this).apply {
            background = rounded(c, dp(15).toFloat(), if (c == brushColor) Palette.ACCENT else Palette.DIVIDER, dp(if (c == brushColor) 3 else 1)); isClickable = true
            contentDescription = "colour"
            setOnClickListener { brushColor = c; showTools() }
        }, lp(dp(30), dp(30)).margins(r = dp(7)))
        return android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(r) }
    }

    private fun addText() {
        prompt("add text", "what should it say?", ok = "add") { t ->
            val text = t.trim(); if (text.isEmpty()) return@prompt
            val size = maxOf(base.width, base.height) / 11f
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Fonts.bold(this@PhotoEditorActivity); textSize = size; color = brushColor }
            val lines = text.split('\n')
            val w = lines.maxOf { p.measureText(it) }.toInt() + (size * 0.4f).toInt()
            val lh = (p.fontMetrics.descent - p.fontMetrics.ascent)
            val h = (lh * lines.size + size * 0.3f).toInt()
            val b = Bitmap.createBitmap(w.coerceAtLeast(1), h.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
            val c = Canvas(b)
            val outline = Paint(p).apply { style = Paint.Style.STROKE; strokeWidth = size / 9f; color = if (isLight(brushColor)) 0xCC000000.toInt() else 0xCCFFFFFF.toInt(); strokeJoin = Paint.Join.ROUND }
            for ((i, line) in lines.withIndex()) {
                val x = (w - p.measureText(line)) / 2; val y = size * 0.15f - p.fontMetrics.ascent + i * lh
                c.drawText(line, x, y, outline); c.drawText(line, x, y, p)
            }
            remember()
            layers.add(Layer(b, crop.centerX(), crop.centerY(), 1f)); canvasView.invalidate()
        }
    }

    private fun isLight(c: Int) = (android.graphics.Color.red(c) * 299 + android.graphics.Color.green(c) * 587 + android.graphics.Color.blue(c) * 114) / 1000 > 150

    /** Stickers first, then every emoji. */
    private fun pickSticker() {
        if (!EmojiSet.loaded) EmojiSet.load(this)
        val items = ArrayList<Pair<String, String>>() // kind:id, label
        for (p in Stickers.packs(this)) for (s in p.items) items.add("s:${s.id}" to s.name)
        for ((cat, _) in EmojiSet.CATEGORIES) for (e in EmojiSet.pick(cat)) items.add("e:${e.file}" to e.name)
        val box = vertical().apply { setPadding(dp(10), dp(4), dp(10), dp(10)) }
        box.addView(label("stickers and emoji", 15f, Fonts.bold(this)), lp().margins(l = dp(4), b = dp(8)))
        val gv = GridView(this).apply {
            numColumns = GridView.AUTO_FIT; columnWidth = dp(56); stretchMode = GridView.STRETCH_COLUMN_WIDTH
            selector = android.graphics.drawable.ColorDrawable(0)
        }
        val px = dp(44)
        gv.adapter = object : android.widget.BaseAdapter() {
            override fun getCount() = items.size
            override fun getItem(i: Int) = items[i]
            override fun getItemId(i: Int) = i.toLong()
            override fun getView(i: Int, cv: View?, parent: android.view.ViewGroup): View {
                val iv = (cv as? ImageView) ?: ImageView(this@PhotoEditorActivity).apply {
                    layoutParams = android.widget.AbsListView.LayoutParams(MATCH, dp(56)); setPadding(dp(5), dp(5), dp(5), dp(5)); background = pressable(rounded(0, dp(10).toFloat()))
                }
                val (k, n) = items[i]; iv.contentDescription = n
                if (k.startsWith("s:")) { iv.setImageDrawable(null); Stickers.show(iv, k.substring(2), false) }
                else { iv.tag = k; iv.setImageBitmap(EmojiSet.bitmap(this@PhotoEditorActivity, k.substring(2), px)) }
                return iv
            }
        }
        box.addView(gv, lp(MATCH, dp(360)))
        val d = Sheets.sheet(this, box)
        gv.setOnItemClickListener { _, _, i, _ ->
            d.dismiss()
            val k = items[i].first
            val b = if (k.startsWith("s:")) stickerBitmap(k.substring(2)) else EmojiSet.bitmap(this, k.substring(2), 256)
            if (b == null) { toast("couldn't add that"); return@setOnItemClickListener }
            remember()
            val want = minOf(crop.width(), crop.height()) * 0.35f
            layers.add(Layer(b, crop.centerX(), crop.centerY(), want / maxOf(b.width, b.height))); canvasView.invalidate()
        }
    }

    private fun stickerBitmap(id: String): Bitmap? = try { assets.open("stickers/" + id.removePrefix("t:") + ".webp").use { BitmapFactory.decodeStream(it) } } catch (_: Exception) { null }

    // ---------- saving ----------
    private fun render(withCrop: Boolean): Bitmap {
        val r = if (withCrop) crop else RectF(0f, 0f, base.width.toFloat(), base.height.toFloat())
        val out = Bitmap.createBitmap(r.width().toInt().coerceAtLeast(1), r.height().toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        val c = Canvas(out); c.translate(-r.left, -r.top)
        c.drawBitmap(base, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG).apply { colorFilter = ColorMatrixColorFilter(colorMatrix()) })
        drawMarks(c)
        return out
    }

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val layerPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)

    /** Strokes and layers, in picture pixels. */
    private fun drawMarks(c: Canvas) {
        for (s in strokes) {
            if (s.pts.isEmpty()) continue
            strokePaint.color = s.color; strokePaint.strokeWidth = s.width
            if (s.pts.size == 1) { strokePaint.style = Paint.Style.FILL; c.drawCircle(s.pts[0].x, s.pts[0].y, s.width / 2, strokePaint); strokePaint.style = Paint.Style.STROKE; continue }
            val p = Path(); p.moveTo(s.pts[0].x, s.pts[0].y)
            for (i in 1 until s.pts.size) { val a = s.pts[i - 1]; val b = s.pts[i]; p.quadTo(a.x, a.y, (a.x + b.x) / 2, (a.y + b.y) / 2) }
            p.lineTo(s.pts.last().x, s.pts.last().y)
            c.drawPath(p, strokePaint)
        }
        for (l in layers) c.drawBitmap(l.bmp, null, l.bounds(), layerPaint)
    }

    private fun finishEdit() {
        val out = try { render(true) } catch (_: Throwable) { toast("that picture is too big to edit", Popup.Kind.ERROR); return }
        try {
            val dir = File(cacheDir, "edits").apply { mkdirs(); listFiles()?.forEach { if (System.currentTimeMillis() - it.lastModified() > 3_600_000) it.delete() } }
            val f = File(dir, "edit-${System.currentTimeMillis()}.png")
            FileOutputStream(f).use { out.compress(Bitmap.CompressFormat.PNG, 100, it) }
            setResult(RESULT_OK, Intent().setData(Uri.fromFile(f))); finish()
        } catch (_: Exception) { toast("couldn't save the picture", Popup.Kind.ERROR) }
    }

    // ---------- the picture on screen ----------
    inner class EditorView(ctx: Context) : View(ctx) {
        private val m = Matrix(); private val inv = Matrix()
        private val imgPaint = Paint(Paint.FILTER_BITMAP_FLAG)
        private val dim = Paint().apply { color = 0x99000000.toInt() }
        private val frame = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0xFFFFFFFF.toInt() }
        private val handle = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
        private var drag = -1 // crop: 0..3 corners, 4 move; layers: 10 + index
        private var last = PointF()
        private var drawing: Stroke? = null
        private val scaler = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(d: ScaleGestureDetector): Boolean {
                val l = if (drag >= 10) layers.getOrNull(drag - 10) else null
                if (l != null) { l.scale = (l.scale * d.scaleFactor).coerceIn(0.05f, 20f); invalidate() }
                return true
            }
        })
        private val holdRemove = Runnable {
            val i = drag - 10
            if (i >= 0 && i < layers.size) { remember(); layers.removeAt(i); drag = -1; performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS); invalidate() }
        }
        private var downAt = PointF()

        private fun layout() {
            val pad = dp(16).toFloat()
            val bw = base.width.toFloat(); val bh = base.height.toFloat()
            val s = minOf((width - pad * 2) / bw, (height - pad * 2) / bh)
            m.reset(); m.postScale(s, s); m.postTranslate((width - bw * s) / 2, (height - bh * s) / 2); m.invert(inv)
        }

        private fun toImage(x: Float, y: Float): PointF { val a = floatArrayOf(x, y); inv.mapPoints(a); return PointF(a[0], a[1]) }
        private fun toScreen(x: Float, y: Float): PointF { val a = floatArrayOf(x, y); m.mapPoints(a); return PointF(a[0], a[1]) }

        override fun onDraw(c: Canvas) {
            if (width == 0) return
            layout()
            c.save(); c.concat(m)
            imgPaint.colorFilter = ColorMatrixColorFilter(colorMatrix())
            c.drawBitmap(base, 0f, 0f, imgPaint)
            drawMarks(c)
            c.restore()
            val r = RectF(crop); m.mapRect(r)
            val img = RectF(0f, 0f, base.width.toFloat(), base.height.toFloat()); m.mapRect(img)
            if (mode == "crop") {
                c.drawRect(img.left, img.top, img.right, r.top, dim); c.drawRect(img.left, r.bottom, img.right, img.bottom, dim)
                c.drawRect(img.left, r.top, r.left, r.bottom, dim); c.drawRect(r.right, r.top, img.right, r.bottom, dim)
                frame.strokeWidth = dp(2).toFloat(); c.drawRect(r, frame)
                frame.strokeWidth = 1f; frame.alpha = 110
                for (i in 1..2) { val x = r.left + r.width() * i / 3; c.drawLine(x, r.top, x, r.bottom, frame); val y = r.top + r.height() * i / 3; c.drawLine(r.left, y, r.right, y, frame) }
                frame.alpha = 255
                for (p in listOf(PointF(r.left, r.top), PointF(r.right, r.top), PointF(r.left, r.bottom), PointF(r.right, r.bottom))) c.drawCircle(p.x, p.y, dp(7).toFloat(), handle)
            } else {
                // show the part that will be cut off, lightly
                dim.alpha = 70
                c.drawRect(img.left, img.top, img.right, r.top, dim); c.drawRect(img.left, r.bottom, img.right, img.bottom, dim)
                c.drawRect(img.left, r.top, r.left, r.bottom, dim); c.drawRect(r.right, r.top, img.right, r.bottom, dim)
                dim.alpha = 153
            }
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            if (width == 0) return false
            layout()
            scaler.onTouchEvent(e)
            val p = toImage(e.x, e.y)
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    parent.requestDisallowInterceptTouchEvent(true)
                    last = p; downAt = PointF(e.x, e.y); drag = -1
                    when (mode) {
                        "crop" -> {
                            val corners = listOf(PointF(crop.left, crop.top), PointF(crop.right, crop.top), PointF(crop.left, crop.bottom), PointF(crop.right, crop.bottom))
                            val near = corners.indices.minByOrNull { val s = toScreen(corners[it].x, corners[it].y); Math.hypot((s.x - e.x).toDouble(), (s.y - e.y).toDouble()) }!!
                            val s = toScreen(corners[near].x, corners[near].y)
                            drag = if (Math.hypot((s.x - e.x).toDouble(), (s.y - e.y).toDouble()) < dp(36)) near else if (crop.contains(p.x, p.y)) 4 else -1
                            if (drag >= 0) remember()
                        }
                        "draw" -> { remember(); drawing = Stroke(arrayListOf(p), brushColor, brushSize).also { strokes.add(it) }; invalidate() }
                        else -> {
                            val i = layers.indices.lastOrNull { layers[it].bounds().apply { inset(-dp(12) / scale(), -dp(12) / scale()) }.contains(p.x, p.y) }
                            if (i != null) { remember(); drag = 10 + i; postDelayed(holdRemove, 650) }
                        }
                    }
                }
                MotionEvent.ACTION_POINTER_DOWN -> removeCallbacks(holdRemove)
                MotionEvent.ACTION_MOVE -> {
                    if (Math.hypot((e.x - downAt.x).toDouble(), (e.y - downAt.y).toDouble()) > dp(8)) removeCallbacks(holdRemove)
                    val dx = p.x - last.x; val dy = p.y - last.y
                    when {
                        mode == "draw" -> { drawing?.pts?.add(p); invalidate() }
                        drag in 0..3 -> { moveCorner(drag, p); invalidate() }
                        drag == 4 -> { moveCrop(dx, dy); invalidate() }
                        drag >= 10 && !scaler.isInProgress && e.pointerCount == 1 -> { layers.getOrNull(drag - 10)?.let { it.cx += dx; it.cy += dy }; invalidate() }
                    }
                    last = p
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { removeCallbacks(holdRemove); drawing = null; drag = -1 }
            }
            return true
        }

        private fun scale(): Float { val v = FloatArray(9); m.getValues(v); return v[Matrix.MSCALE_X] }

        private fun moveCrop(dx: Float, dy: Float) {
            val w = base.width.toFloat(); val h = base.height.toFloat()
            val ox = dx.coerceIn(-crop.left, w - crop.right); val oy = dy.coerceIn(-crop.top, h - crop.bottom)
            crop.offset(ox, oy)
        }

        private fun moveCorner(i: Int, p: PointF) {
            val w = base.width.toFloat(); val h = base.height.toFloat()
            val min = maxOf(w, h) * 0.06f
            // the opposite corner stays put
            val ax = if (i == 0 || i == 2) crop.right else crop.left
            val ay = if (i == 0 || i == 1) crop.bottom else crop.top
            var x = p.x.coerceIn(0f, w); var y = p.y.coerceIn(0f, h)
            var cw = Math.abs(x - ax).coerceAtLeast(min); var ch = Math.abs(y - ay).coerceAtLeast(min)
            if (ratio > 0f) {
                if (cw / ch > ratio) cw = ch * ratio else ch = cw / ratio
                val maxW = if (i == 0 || i == 2) ax else w - ax
                val maxH = if (i == 0 || i == 1) ay else h - ay
                if (cw > maxW) { cw = maxW; ch = cw / ratio }
                if (ch > maxH) { ch = maxH; cw = ch * ratio }
            }
            x = if (i == 0 || i == 2) ax - cw else ax + cw
            y = if (i == 0 || i == 1) ay - ch else ay + ch
            crop = RectF(minOf(x, ax), minOf(y, ay), maxOf(x, ax), maxOf(y, ay))
            crop.intersect(0f, 0f, w, h)
        }
    }
}
