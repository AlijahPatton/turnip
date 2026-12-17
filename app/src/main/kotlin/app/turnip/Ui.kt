package app.turnip

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.PorterDuff
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * turnip's colours. Most come from the Canva mockup. They depend on two settings:
 * color mode (purple and green accents, or plain white) and theme (dark grey, or pure black).
 */
object Palette {
    /** One app theme: the surfaces behind everything. Accents still follow color mode. */
    class Theme(val id: String, val name: String, val bgEnd: Int, val card: Int, val cardBorder: Int, val rail: Int, val panel: Int,
                val panelHi: Int, val chip: Int, val chipOn: Int, val field: Int, val divider: Int, val black: Int = 0xFF000000.toInt())
    private fun c(v: Long) = v.toInt()
    /** dark and black are turnip's own; the rest tint the greys with a colour. */
    val THEMES = listOf(
        Theme("dark", "dark grey", c(0xFF2B2B2B), c(0xFF1A1A1A), c(0xFF5A5A5A), c(0xFF1E1E1E), c(0xFF2E2E2E), c(0xFF3A3A3A), c(0xFF1C1C1C), c(0xFF5C5C5C), c(0xFF0E0E0E), c(0xFF444444)),
        Theme("black", "pure black (saves battery)", c(0xFF000000), c(0xFF0A0A0A), c(0xFF333333), c(0xFF0A0A0A), c(0xFF101010), c(0xFF1C1C1C), c(0xFF151515), c(0xFF3A3A3A), c(0xFF161616), c(0xFF222222)),
        Theme("midnight", "midnight blue", c(0xFF1B2440), c(0xFF111829), c(0xFF3D4D78), c(0xFF0F1526), c(0xFF1E2842), c(0xFF2A3658), c(0xFF151C31), c(0xFF3B4A75), c(0xFF0B1020), c(0xFF2E3A5C), c(0xFF070B16)),
        Theme("forest", "forest", c(0xFF1F2E1E), c(0xFF131D13), c(0xFF44603F), c(0xFF111A10), c(0xFF213120), c(0xFF2D432B), c(0xFF172416), c(0xFF46663F), c(0xFF0C140B), c(0xFF314A2E), c(0xFF060B06)),
        Theme("plum", "plum (turnip purple)", c(0xFF2B1D3A), c(0xFF1C1326), c(0xFF5A4277), c(0xFF181021), c(0xFF2C1F3B), c(0xFF3B2A50), c(0xFF21172D), c(0xFF5B437A), c(0xFF120C1A), c(0xFF433058), c(0xFF0B0711)),
        Theme("ocean", "ocean", c(0xFF143036), c(0xFF0D2024), c(0xFF2F6670), c(0xFF0B1B1F), c(0xFF163339), c(0xFF1F4750), c(0xFF10262B), c(0xFF2C6670), c(0xFF07161A), c(0xFF24525B), c(0xFF040D10)),
        Theme("rose", "rose", c(0xFF3A1D29), c(0xFF26131B), c(0xFF77425A), c(0xFF211018), c(0xFF3A1F2B), c(0xFF502B3C), c(0xFF2C1721), c(0xFF7A435C), c(0xFF190B12), c(0xFF58304A), c(0xFF10070B)),
        Theme("sand", "sand", c(0xFF3A3224), c(0xFF262016), c(0xFF6E6046), c(0xFF211C13), c(0xFF3A3224), c(0xFF4D4330), c(0xFF2C261A), c(0xFF6E6046), c(0xFF19150D), c(0xFF574B35), c(0xFF0F0C07)),
    )
    private var t = THEMES[0]
    var colorMode = false
        private set
    val themeId get() = t.id

    fun apply(ctx: Context) {
        val p = Prefs.get(ctx)
        colorMode = p.colorMode
        t = THEMES.firstOrNull { it.id == p.theme } ?: THEMES[0]
    }

    /** the darkest colour of the theme: pure black for dark and black, a deep tint for the others */
    val BLACK get() = t.black
    const val WHITE = 0xFFFFFFFF.toInt()
    val BG_END get() = t.bgEnd
    val CARD get() = t.card
    val CARD_BORDER get() = t.cardBorder
    val RAIL get() = t.rail
    val PANEL get() = t.panel
    val PANEL_HI get() = t.panelHi
    val CHIP get() = t.chip
    val CHIP_ON get() = t.chipOn
    val FIELD get() = t.field
    val DIVIDER get() = t.divider
    const val TEXT_DIM = 0xFFB5B5B5.toInt()
    const val TEXT_MUTED = 0xFF8A8A8A.toInt()
    // the purple and green from the turnip icon
    const val TURNIP_PURPLE = 0xFFA080C2.toInt()
    const val TURNIP_GREEN = 0xFF8BB678.toInt()
    val ACCENT get() = if (colorMode) 0xFF9D74E0.toInt() else WHITE
    val ON_ACCENT get() = if (colorMode) WHITE else BLACK
    val MENTION_ALL get() = if (colorMode) 0xFF6D4AA8.toInt() else 0xFF4A4A4A.toInt()
    val MENTION_USER get() = if (colorMode) 0xFF9A5A2E.toInt() else 0xFF4A4A4A.toInt()
    const val GREEN = 0xFF22C55E.toInt()
    const val RED = 0xFFEF4444.toInt()
    const val YELLOW = 0xFFF2C400.toInt()
    const val IDLE = 0xFFF5A524.toInt()
    const val WAVE = 0xFF4A4A4A.toInt()

    fun status(s: String?): Int = when (s) {
        "online" -> GREEN
        "idle" -> IDLE
        "dnd" -> RED
        else -> TEXT_MUTED
    }
}

/** Fonts in assets/fonts: Atkinson Hyperlegible for text, JetBrains Mono for keys and usernames, Fira Code for the logo. */
object Fonts {
    private val cache = HashMap<String, Typeface>()
    private fun load(ctx: Context, file: String): Typeface =
        cache.getOrPut(file) {
            try { Typeface.createFromAsset(ctx.assets, "fonts/$file") } catch (e: Exception) { Typeface.DEFAULT }
        }
    fun regular(ctx: Context) = load(ctx, "Atkinson-Regular.ttf")
    fun bold(ctx: Context) = load(ctx, "Atkinson-Bold.ttf")
    fun mono(ctx: Context) = load(ctx, "JetBrainsMono-Regular.ttf")
    fun monoBold(ctx: Context) = load(ctx, "JetBrainsMono-Bold.ttf")
    fun logo(ctx: Context) = load(ctx, "FiraCode-Bold.ttf")
}

const val MATCH = -1 // MATCH_PARENT
const val WRAP = -2 // WRAP_CONTENT

fun Context.dp(v: Float): Int = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics).toInt()
fun Context.dp(v: Int): Int = dp(v.toFloat())
fun View.dp(v: Int): Int = context.dp(v)
fun View.dp(v: Float): Int = context.dp(v)

fun rounded(color: Int, radius: Float, strokeColor: Int = 0, strokeWidth: Int = 0): GradientDrawable =
    GradientDrawable().apply {
        setShape(GradientDrawable.RECTANGLE)
        setCornerRadius(radius)
        setColor(color)
        if (strokeWidth > 0) setStroke(strokeWidth, strokeColor)
    }

fun oval(color: Int, strokeColor: Int = 0, strokeWidth: Int = 0): GradientDrawable = GradientDrawable().apply {
    setShape(GradientDrawable.OVAL)
    setColor(color)
    if (strokeWidth > 0) setStroke(strokeWidth, strokeColor)
}

/** Wraps a background in a touch ripple. */
fun Context.pressable(bg: Drawable, rippleColor: Int = 0x33FFFFFF): Drawable =
    RippleDrawable(ColorStateList.valueOf(rippleColor), bg, rounded(Color.WHITE, dp(8).toFloat()))

fun lp(w: Int = MATCH, h: Int = WRAP, weight: Float = 0f): LinearLayout.LayoutParams =
    LinearLayout.LayoutParams(w, h, weight)

fun LinearLayout.LayoutParams.margins(l: Int = 0, t: Int = 0, r: Int = 0, b: Int = 0): LinearLayout.LayoutParams {
    setMargins(l, t, r, b); return this
}

fun flp(w: Int = MATCH, h: Int = MATCH, gravity: Int = Gravity.NO_GRAVITY): FrameLayout.LayoutParams =
    FrameLayout.LayoutParams(w, h, gravity)

fun Context.vertical(): LinearLayout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
fun Context.horizontal(): LinearLayout = LinearLayout(this).apply {
    orientation = LinearLayout.HORIZONTAL
    setGravity(Gravity.CENTER_VERTICAL)
}

fun Context.label(
    text: CharSequence,
    sizeSp: Float = 14f,
    font: Typeface = Fonts.regular(this),
    color: Int = Palette.WHITE,
): TextView = EmojiTextView(this).apply {
    setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp * Prefs.get(this@label).textScale)
    this.text = text
    typeface = font
    setTextColor(color)
    includeFontPadding = false
}

/**
 * A Material Symbols (Rounded) icon. Every icon is drawn from the same 24dp artwork and tinted,
 * so they all line up at the same size: [sizeDp] is the glyph, [boxDp] the square around it.
 */
fun Context.icon(res: Int, color: Int = Palette.WHITE, sizeDp: Int = 22, boxDp: Int = 40, desc: String? = null): ImageView =
    ImageView(this).apply {
        setImageResource(res)
        setColorFilter(color, PorterDuff.Mode.SRC_IN)
        scaleType = ImageView.ScaleType.FIT_CENTER
        val pad = dp((boxDp - sizeDp) / 2f)
        setPadding(pad, pad, pad, pad)
        contentDescription = desc
    }

/** The same icon as a clickable round button. */
fun Context.iconButton(res: Int, desc: String, color: Int = Palette.WHITE, sizeDp: Int = 22, boxDp: Int = 40, onClick: (View) -> Unit): ImageView =
    icon(res, color, sizeDp, boxDp, desc).apply {
        background = pressable(oval(0x00000000))
        isClickable = true
        isFocusable = true
        setOnClickListener(onClick)
    }

/** Adds an icon (or icon button) at its own square size. */
fun LinearLayout.addIcon(v: ImageView, boxDp: Int = 40, l: Int = 0, r: Int = 0) {
    addView(v, lp(dp(boxDp), dp(boxDp)).margins(l = l, r = r))
}

fun ImageView.tint(color: Int) = setColorFilter(color, PorterDuff.Mode.SRC_IN)

/** The white "sign up" / "continue" button from the mockup. */
fun Context.primaryButton(text: String): TextView = label(text, 15f, Fonts.bold(this), Palette.ON_ACCENT).apply {
    gravity = Gravity.CENTER
    setPadding(dp(16), dp(13), dp(16), dp(13))
    background = pressable(rounded(Palette.ACCENT, dp(8).toFloat()), 0x22000000)
    isClickable = true
    isFocusable = true
}

/** The dark outlined "log in" button from the mockup. */
fun Context.secondaryButton(text: String): TextView = label(text, 15f, Fonts.regular(this), Palette.WHITE).apply {
    gravity = Gravity.CENTER
    setPadding(dp(16), dp(13), dp(16), dp(13))
    background = pressable(rounded(0xFF1B1B1B.toInt(), dp(8).toFloat(), Palette.CARD_BORDER, dp(1)))
    isClickable = true
    isFocusable = true
}

fun Context.dangerButton(text: String): TextView = label(text, 15f, Fonts.bold(this), Palette.WHITE).apply {
    gravity = Gravity.CENTER
    setPadding(dp(16), dp(13), dp(16), dp(13))
    background = pressable(rounded(0xFF7F1D1D.toInt(), dp(8).toFloat(), Palette.RED, dp(1)))
    isClickable = true
    isFocusable = true
}

fun TextView.setEnabledLook(enabled: Boolean) {
    isEnabled = enabled
    alpha = if (enabled) 1f else 0.45f
}

fun Context.field(hint: String, mono: Boolean = false, multiline: Boolean = false): EditText = EditText(this).apply {
    this.hint = hint
    setHintTextColor(Palette.TEXT_MUTED)
    setTextColor(Palette.WHITE)
    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f * Prefs.get(this@field).textScale)
    typeface = if (mono) Fonts.mono(this@field) else Fonts.regular(this@field)
    background = rounded(Palette.FIELD, dp(8).toFloat())
    setPadding(dp(14), dp(13), dp(14), dp(13))
    if (multiline) {
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        maxLines = 5
    } else {
        setSingleLine(true)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
    }
    if (!mono) twemoji()
}

/** The rounded dark card with a grey border used on the sign up, key and log in screens. */
fun Context.card(): LinearLayout = vertical().apply {
    background = rounded(Palette.CARD, dp(16).toFloat(), Palette.CARD_BORDER, dp(2))
    setPadding(dp(20), dp(20), dp(20), dp(22))
}

/** Small turnip icon plus the "turnip" wordmark, as on top of each card. */
fun Context.cardBrand(): LinearLayout = horizontal().apply {
    addView(LogoView(this@cardBrand, sizeSp = 17f), lp(WRAP, WRAP))
}

fun Context.screenBackground(): GradientDrawable =
    GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(Palette.BLACK, Palette.BLACK, Palette.BG_END))

fun colorWithAlpha(color: Int, alpha: Int): Int = Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color))

fun parseColor(hex: String?, fallback: Int = Palette.YELLOW): Int =
    try { if (hex.isNullOrBlank()) fallback else Color.parseColor(hex) } catch (e: Exception) { fallback }

fun colorHex(c: Int): String = String.format("#%06X", 0xFFFFFF and c)

/** Darkens a colour, for the bottom of gradients. */
fun shade(c: Int, f: Float): Int = Color.rgb((Color.red(c) * f).toInt(), (Color.green(c) * f).toInt(), (Color.blue(c) * f).toInt())

/** Picks black or white text for a background. */
fun textOn(c: Int): Int {
    val l = 0.299 * Color.red(c) + 0.587 * Color.green(c) + 0.114 * Color.blue(c)
    return if (l > 150) Palette.BLACK else Palette.WHITE
}

fun View.gone(hide: Boolean = true) { visibility = if (hide) View.GONE else View.VISIBLE }
