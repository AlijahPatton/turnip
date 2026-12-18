package app.turnip

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.app.AlertDialog
import android.app.Dialog
import android.content.Context
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.InsetDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import java.lang.ref.WeakReference
import kotlin.math.abs

/**
 * turnip's own pop-ups, drawn inside the app instead of Android's toasts: short notes ("profile saved"),
 * warnings, and message banners for chats you don't have open. Tap a message banner to open it, swipe to clear.
 */
object Popup {
    enum class Kind { INFO, OK, WARN, ERROR, MESSAGE }

    private var screen: WeakReference<BaseActivity>? = null
    private var showing: View? = null
    private val main = Handler(Looper.getMainLooper())
    private var hideTask: Runnable? = null

    /** The screen on top, while turnip is open. */
    val current: BaseActivity? get() = screen?.get()?.takeIf { !it.isFinishing }
    fun attach(a: BaseActivity) { screen = WeakReference(a) }
    fun detach(a: BaseActivity) { if (screen?.get() === a) screen = null }

    /** Guesses whether a message is good news or a problem, for its colour and icon. */
    fun guess(text: String): Kind {
        val t = text.lowercase()
        return when {
            Regex("\\b(couldn't|can't|cannot|doesn't|don't|isn't|wasn't|not |no such|too |failed|wrong|bad |error|refused|lost|offline|only )").containsMatchIn(t) -> Kind.ERROR
            Regex("\\b(saved|sent|copied|joined|done|added|accepted|now friends|created|removed|deleted|unblocked|blocked|kicked|banned|updated)\\b").containsMatchIn(t) -> Kind.OK
            else -> Kind.INFO
        }
    }

    fun say(text: String, kind: Kind = guess(text)) {
        val a = current
        if (a == null) return // nothing on screen, so there's no one to tell
        show(a, kind, text, null, null, null)
    }

    /** A banner with a bold first line, for errors and notices. */
    fun titled(title: String, text: String, kind: Kind) { val a = current ?: return; show(a, kind, text, title, null, null) }

    /** A banner for a new message. [open] runs on tap. */
    fun message(title: String, text: String, from: User?, open: (BaseActivity) -> Unit) {
        val a = current ?: return
        show(a, Kind.MESSAGE, text, title, from, open)
    }

    private fun color(k: Kind) = when (k) {
        Kind.OK -> Palette.GREEN
        Kind.WARN -> Palette.IDLE
        Kind.ERROR -> Palette.RED
        Kind.INFO, Kind.MESSAGE -> Palette.ACCENT
    }

    private fun iconOf(k: Kind) = when (k) {
        Kind.OK -> R.drawable.ic_check
        Kind.WARN -> R.drawable.ic_timer
        Kind.ERROR -> R.drawable.ic_close
        Kind.INFO -> R.drawable.ic_info
        Kind.MESSAGE -> R.drawable.ic_chat
    }

    private fun barHeight(ctx: Context, name: String): Int {
        val id = ctx.resources.getIdentifier(name, "dimen", "android")
        return if (id > 0) ctx.resources.getDimensionPixelSize(id) else 0
    }

    private fun show(a: BaseActivity, kind: Kind, text: String, title: String?, from: User?, open: ((BaseActivity) -> Unit)?) {
        val p = a.prefs
        val root = a.window?.decorView as? ViewGroup ?: return
        showing?.let { old -> (old.parent as? ViewGroup)?.removeView(old) }
        hideTask?.let { main.removeCallbacks(it) }

        val top = p.popupTop
        val accent = color(kind)
        val card = a.horizontal().apply {
            setPadding(a.dp(12), a.dp(10), a.dp(14), a.dp(10))
            background = rounded(Palette.PANEL_HI, a.dp(18).toFloat(), colorWithAlpha(accent, 140), a.dp(1))
            elevation = a.dp(10).toFloat()
        }
        if (from != null) card.addView(AvatarView(a).apply { user = from }, lp(a.dp(36), a.dp(36)))
        else card.addView(FrameLayout(a).apply {
            background = oval(colorWithAlpha(accent, 60))
            addView(a.icon(iconOf(kind), accent, 16, 28), flp(MATCH, MATCH))
        }, lp(a.dp(28), a.dp(28)))
        val words = a.vertical()
        if (title != null) words.addView(a.label(title, 13.5f, Fonts.bold(a)).apply { setSingleLine(); ellipsize = TextUtils.TruncateAt.END }, lp())
        words.addView(a.label(text, if (title != null) 13f else 14f, if (title != null) Fonts.regular(a) else Fonts.bold(a), if (title != null) Palette.TEXT_DIM else Palette.WHITE).apply {
            maxLines = if (title != null) 2 else 3; ellipsize = TextUtils.TruncateAt.END; setLineSpacing(0f, 1.1f)
        }, lp())
        card.addView(words, lp(0, WRAP, 1f).margins(l = a.dp(10)))

        val inset = if (top) barHeight(a, "status_bar_height") else barHeight(a, "navigation_bar_height")
        val box = FrameLayout(a).apply { setPadding(a.dp(12), if (top) inset + a.dp(8) else 0, a.dp(12), if (top) 0 else inset + a.dp(76)) }
        box.addView(card, flp(MATCH, WRAP))
        root.addView(box, FrameLayout.LayoutParams(MATCH, WRAP, if (top) Gravity.TOP else Gravity.BOTTOM))
        showing = box

        fun dismiss(dir: Float = 0f) {
            if (showing !== box) return
            showing = null
            hideTask?.let { main.removeCallbacks(it) }
            if (!Motion.on(a)) { root.removeView(box); return }
            val off = if (dir != 0f) 0f else (if (top) -1f else 1f) * (card.height + a.dp(40))
            card.animate().translationX(dir * card.width).translationY(off).alpha(0f).setDuration(180)
                .setListener(object : AnimatorListenerAdapter() { override fun onAnimationEnd(an: Animator) { root.removeView(box) } }).start()
        }

        // tap opens a message; a sideways swipe clears any pop-up
        var downX = 0f; var moved = false
        card.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { downX = e.rawX; moved = false; hideTask?.let { main.removeCallbacks(it) } }
                MotionEvent.ACTION_MOVE -> { val dx = e.rawX - downX; if (abs(dx) > a.dp(8)) moved = true; v.translationX = dx; v.alpha = 1f - (abs(dx) / v.width).coerceIn(0f, 0.8f) }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val dx = e.rawX - downX
                    if (abs(dx) > v.width / 3f) dismiss(if (dx > 0) 1f else -1f)
                    else {
                        v.animate().translationX(0f).alpha(1f).setDuration(150).start()
                        if (!moved && e.actionMasked == MotionEvent.ACTION_UP) { dismiss(); open?.invoke(a) }
                        else schedule(::dismiss, kind, p)
                    }
                }
            }
            true
        }

        if (Motion.on(a)) {
            card.alpha = 0f
            card.translationY = (if (top) -1f else 1f) * a.dp(60)
            card.scaleX = 0.94f; card.scaleY = 0.94f
            card.animate().alpha(1f).translationY(0f).scaleX(1f).scaleY(1f)
                .setInterpolator(OvershootInterpolator(1.1f)).setDuration(if (p.motion == "quick") 160 else 300).start()
        }
        if (p.popupSound) card.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        schedule(::dismiss, kind, p)
    }

    private fun schedule(dismiss: (Float) -> Unit, kind: Kind, p: Prefs) {
        val base = if (kind == Kind.MESSAGE) 4200L else if (kind == Kind.ERROR) 3200L else 2300L
        val r = Runnable { dismiss(0f) }
        hideTask = r
        main.postDelayed(r, if (p.popupLong) base * 2 else base)
    }

    /** A centred turnip card for bigger news: a server's welcome, an announcement from turnip. */
    fun card(a: BaseActivity, title: String, text: String, banner: Server? = null, badge: Int? = null, button: String = "got it",
             onButton: (() -> Unit)? = null, second: String? = null, onSecond: (() -> Unit)? = null): Dialog {
        val d = Dialog(a)
        d.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        val box = a.vertical().apply { background = rounded(Palette.PANEL, a.dp(22).toFloat(), Palette.CARD_BORDER, a.dp(1)) }
        if (banner != null) {
            box.addView(BannerView(a).apply { set(banner.theme, banner.pattern, banner.banner, banner.id, banner.anim); radiusTop = a.dp(22).toFloat() }, lp(MATCH, a.dp(96)))
        }
        val inner = a.vertical().apply { setPadding(a.dp(20), a.dp(18), a.dp(20), a.dp(18)) }
        if (badge != null) inner.addView(a.icon(badge, Palette.YELLOW, 30, 40), lp(a.dp(40), a.dp(40)).margins(b = a.dp(6)))
        inner.addView(a.label(title, 20f, Fonts.bold(a)), lp())
        inner.addView(ScrollView(a).apply {
            addView(a.label(text, 14f, Fonts.regular(a), Palette.TEXT_DIM).apply { setLineSpacing(0f, 1.25f) })
        }, lp(MATCH, WRAP).margins(t = a.dp(8)))
        val ok = a.primaryButton(button).apply { setOnClickListener { d.dismiss(); onButton?.invoke() } }
        inner.addView(ok, lp().margins(t = a.dp(16)))
        if (second != null) inner.addView(a.label(second, 14f, Fonts.bold(a), Palette.TEXT_DIM).apply {
            gravity = android.view.Gravity.CENTER; setPadding(0, a.dp(12), 0, a.dp(4)); isClickable = true
            setOnClickListener { d.dismiss(); onSecond?.invoke() }
        }, lp())
        box.addView(inner, lp())
        d.setContentView(box)
        d.window?.apply {
            setBackgroundDrawable(InsetDrawable(ColorDrawable(0), a.dp(24)))
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            setWindowAnimations(Motion.popStyle(a))
        }
        d.show()
        return d
    }
}

/** Android's dialogs, dressed as turnip's: rounded dark card and turnip's own pop animation. */
class TurnipDialog(private val a: BaseActivity) : AlertDialog.Builder(a, android.R.style.Theme_Material_Dialog_Alert) {
    override fun create(): AlertDialog {
        val d = super.create()
        d.window?.apply {
            setBackgroundDrawable(InsetDrawable(rounded(Palette.PANEL, a.dp(20).toFloat(), Palette.CARD_BORDER, a.dp(1)), a.dp(20), a.dp(28), a.dp(20), a.dp(28)))
            setWindowAnimations(Motion.popStyle(a))
        }
        d.setOnShowListener {
            for (b in listOf(AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEGATIVE, AlertDialog.BUTTON_NEUTRAL)) d.getButton(b)?.apply {
                typeface = Fonts.bold(a); isAllCaps = false; if (currentTextColor != Palette.RED) setTextColor(if (b == AlertDialog.BUTTON_POSITIVE) Palette.ACCENT else Palette.TEXT_DIM)
            }
        }
        return d
    }
}

/** turnip's own motion: used for screens, pop-ups, sheets and lists. Settings can make it quicker or turn it off. */
object Motion {
    fun on(ctx: Context) = Prefs.get(ctx).motion != "off"
    private fun quick(ctx: Context) = Prefs.get(ctx).motion == "quick"

    fun popStyle(ctx: Context) = if (on(ctx)) R.style.TurnipPop else R.style.TurnipStill
    fun sheetStyle(ctx: Context) = if (on(ctx)) R.style.TurnipSheet else R.style.TurnipStill

    /** Screen change animations: turnip's own, quick fades, or none. */
    fun openAnim(ctx: Context): Pair<Int, Int>? = when (Prefs.get(ctx).motion) {
        "off" -> 0 to 0
        "quick" -> R.anim.turnip_fade_in to R.anim.turnip_fade_out
        else -> null // the theme's turnip_open animations
    }
    fun closeAnim(ctx: Context): Pair<Int, Int>? = openAnim(ctx)

    /** Fades a view in while it rises a little. */
    fun enter(v: View, delay: Long = 0, rise: Int = 14) {
        if (!on(v.context)) return
        v.alpha = 0f; v.translationY = v.dp(rise).toFloat()
        v.animate().alpha(1f).translationY(0f).setStartDelay(delay).setInterpolator(DecelerateInterpolator(1.6f))
            .setDuration(if (quick(v.context)) 120 else 240).start()
    }

    /** Brings a list's rows in one after another. Only the first dozen wait, so long lists stay quick. */
    fun stagger(box: LinearLayout, step: Long = 22) {
        if (!on(box.context)) return
        for (i in 0 until box.childCount) enter(box.getChildAt(i), if (i < 12) i * step else 12 * step, 10)
    }

    /** A small bounce, for taps that change something. */
    fun pop(v: View) {
        if (!on(v.context)) return
        v.animate().scaleX(0.9f).scaleY(0.9f).setDuration(70).withEndAction {
            v.animate().scaleX(1f).scaleY(1f).setInterpolator(OvershootInterpolator(3f)).setDuration(200).start()
        }.start()
    }

    /** Swaps a container's content with a short cross-fade. */
    fun swap(box: ViewGroup, build: () -> Unit) {
        build()
        if (on(box.context)) box.getChildAt(0)?.let { enter(it, 0, 8) }
    }
}
