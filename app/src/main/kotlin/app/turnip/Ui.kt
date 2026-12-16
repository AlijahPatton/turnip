package app.turnip

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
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
import android.widget.LinearLayout
import android.widget.TextView

/** turnip's colours, taken from the Canva mockup. */
object Palette {
    const val BLACK = 0xFF000000.toInt()
    const val BG_END = 0xFF2B2B2B.toInt()
    const val CARD = 0xFF1A1A1A.toInt()
    const val CARD_BORDER = 0xFF5A5A5A.toInt()
    const val RAIL = 0xFF1E1E1E.toInt()
    const val PANEL = 0xFF2E2E2E.toInt()
    const val CHIP = 0xFF1C1C1C.toInt()
    const val CHIP_ON = 0xFF5C5C5C.toInt()
    const val FIELD = 0xFF0E0E0E.toInt()
    const val WHITE = 0xFFFFFFFF.toInt()
    const val TEXT_DIM = 0xFFB5B5B5.toInt()
    const val TEXT_MUTED = 0xFF7C7C7C.toInt()
    const val PURPLE = 0xFF8B5CF6.toInt()
    const val PURPLE_DARK = 0xFF6D3FE0.toInt()
    const val GREEN = 0xFF22C55E.toInt()
    const val RED = 0xFFEF4444.toInt()
    const val YELLOW = 0xFFF2C400.toInt()
    const val WAVE = 0xFF4A4A4A.toInt()
}

/** Fonts bundled in assets/fonts (Poppins and Space Mono, both SIL Open Font License). */
object Fonts {
    private val cache = HashMap<String, Typeface>()
    private fun load(ctx: Context, file: String): Typeface =
        cache.getOrPut(file) {
            try { Typeface.createFromAsset(ctx.assets, "fonts/$file") } catch (e: Exception) { Typeface.DEFAULT }
        }
    fun regular(ctx: Context) = load(ctx, "Poppins-Regular.ttf")
    fun medium(ctx: Context) = load(ctx, "Poppins-Medium.ttf")
    fun semibold(ctx: Context) = load(ctx, "Poppins-SemiBold.ttf")
    fun bold(ctx: Context) = load(ctx, "Poppins-Bold.ttf")
    fun mono(ctx: Context) = load(ctx, "SpaceMono-Regular.ttf")
    fun monoBold(ctx: Context) = load(ctx, "SpaceMono-Bold.ttf")
}

const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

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

fun oval(color: Int): GradientDrawable = GradientDrawable().apply {
    setShape(GradientDrawable.OVAL)
    setColor(color)
}

/** Wraps a background in a touch ripple. */
fun Context.pressable(bg: Drawable, rippleColor: Int = 0x33FFFFFF): Drawable =
    RippleDrawable(ColorStateList.valueOf(rippleColor), bg, bg)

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
): TextView = TextView(this).apply {
    this.text = text
    setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
    typeface = font
    setTextColor(color)
    includeFontPadding = false
}

/** The white "sign up" / "continue" button from the mockup. */
fun Context.primaryButton(text: String): TextView = label(text, 15f, Fonts.semibold(this), Palette.BLACK).apply {
    gravity = Gravity.CENTER
    setPadding(dp(16), dp(13), dp(16), dp(13))
    background = pressable(rounded(Palette.WHITE, dp(8).toFloat()), 0x22000000)
    isClickable = true
    isFocusable = true
}

/** The dark outlined "log in" button from the mockup. */
fun Context.secondaryButton(text: String): TextView = label(text, 15f, Fonts.medium(this), Palette.WHITE).apply {
    gravity = Gravity.CENTER
    setPadding(dp(16), dp(13), dp(16), dp(13))
    background = pressable(rounded(0xFF1B1B1B.toInt(), dp(8).toFloat(), Palette.CARD_BORDER, dp(1)))
    isClickable = true
    isFocusable = true
}

fun TextView.setEnabledLook(enabled: Boolean) {
    isEnabled = enabled
    alpha = if (enabled) 1f else 0.45f
}

fun Context.field(hint: String, mono: Boolean = false): EditText = EditText(this).apply {
    this.hint = hint
    setHintTextColor(Palette.TEXT_MUTED)
    setTextColor(Palette.WHITE)
    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
    typeface = if (mono) Fonts.mono(this@field) else Fonts.regular(this@field)
    background = rounded(Palette.FIELD, dp(8).toFloat())
    setPadding(dp(14), dp(13), dp(14), dp(13))
    setSingleLine(true)
    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
}

/** The rounded dark card with a grey border used on the sign up, key and log in screens. */
fun Context.card(): LinearLayout = vertical().apply {
    background = rounded(Palette.CARD, dp(16).toFloat(), Palette.CARD_BORDER, dp(2))
    setPadding(dp(20), dp(20), dp(20), dp(22))
}

/** Small turnip icon plus the "turnip" wordmark, as on top of each card. */
fun Context.cardBrand(): LinearLayout = horizontal().apply {
    addView(TurnipIconView(this@cardBrand), lp(dp(20), dp(22)))
    addView(LogoView(this@cardBrand, sizeSp = 17f), lp(WRAP, WRAP).margins(l = dp(6)))
}

fun Context.screenBackground(): GradientDrawable =
    GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(Palette.BLACK, Palette.BLACK, Palette.BG_END))

fun colorWithAlpha(color: Int, alpha: Int): Int = Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color))
