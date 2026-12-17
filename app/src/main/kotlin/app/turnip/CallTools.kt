package app.turnip

import android.app.PictureInPictureParams
import android.os.Build
import android.util.Rational
import android.widget.SeekBar

/** Bits shared by the call screen and the voice chat screen. */
object CallTools {
    /** Shrinks the screen to a small floating window, when the phone and the settings allow it. */
    fun enterPip(a: BaseActivity, tall: Boolean = true): Boolean {
        if (Build.VERSION.SDK_INT < 26 || !a.prefs.pip) return false
        if (!a.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_PICTURE_IN_PICTURE)) return false
        return try { a.enterPictureInPictureMode(PictureInPictureParams.Builder().setAspectRatio(if (tall) Rational(3, 4) else Rational(16, 9)).build()) } catch (_: Exception) { false }
    }

    /** A slider for how loud one person is, from silent to twice as loud. */
    fun volume(a: BaseActivity, u: String) {
        val box = a.vertical().apply { setPadding(a.dp(20), a.dp(14), a.dp(20), a.dp(6)) }
        val now = a.prefs.volumeOf(u)
        val pct = a.label("${(now * 100).toInt()}%", 14f, Fonts.monoBold(a), Palette.TEXT_DIM)
        box.addView(pct, lp())
        val bar = SeekBar(a).apply {
            max = 200; progress = (now * 100).toInt()
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, v: Int, fromUser: Boolean) { pct.text = "$v%"; Voice.setVolume(a, u, v / 100f) }
                override fun onStartTrackingTouch(s: SeekBar) {}
                override fun onStopTrackingTouch(s: SeekBar) {}
            })
        }
        box.addView(bar, lp().margins(t = a.dp(8)))
        a.dialog().setTitle("how loud ${State.user(u).name} is for you").setView(box)
            .setNegativeButton("back to 100%") { _, _ -> Voice.setVolume(a, u, 1f) }
            .setPositiveButton("done", null).show()
    }
}
