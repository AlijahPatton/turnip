package app.turnip

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities

/**
 * Turns what went wrong into a short turnip-style message: no internet, too many requests,
 * the server being down, a file that's too big, being signed out. Offers a retry where one helps.
 */
object Errors {
    enum class Kind { OFFLINE, RATE, UNREACHABLE, SERVER, SIGNED_OUT, TOO_BIG, EXPIRED, OTHER }

    fun online(ctx: Context): Boolean = try {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val caps = cm.getNetworkCapabilities(cm.activeNetwork)
        caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    } catch (e: Exception) { true }

    fun kind(ctx: Context?, err: String?): Kind {
        val e = (err ?: "").lowercase()
        return when {
            ctx != null && !online(ctx) -> Kind.OFFLINE
            "no internet" in e -> Kind.OFFLINE
            "too fast" in e || "too many" in e || "slow down" in e || "wait a bit" in e || "a lot of" in e -> Kind.RATE
            "session expired" in e || "not signed in" in e || "sign in first" in e -> Kind.SIGNED_OUT
            "server is down" in e || "server error" in e || "having trouble" in e -> Kind.SERVER
            "lost connection" in e || "can't reach" in e || "taking too long" in e || "disconnected" in e || "connection dropped" in e || "secure connection" in e -> Kind.UNREACHABLE
            "too big" in e || "limit is" in e -> Kind.TOO_BIG
            "expired" in e -> Kind.EXPIRED
            else -> Kind.OTHER
        }
    }

    fun title(k: Kind, fallback: String) = when (k) {
        Kind.OFFLINE -> "no internet"
        Kind.RATE -> "too many requests"
        Kind.UNREACHABLE -> "can't reach turnip"
        Kind.SERVER -> "turnip's server is having trouble"
        Kind.SIGNED_OUT -> "you've been signed out"
        Kind.TOO_BIG -> "too big"
        Kind.EXPIRED -> "expired"
        Kind.OTHER -> fallback
    }

    fun text(k: Kind, err: String?) = when (k) {
        Kind.OFFLINE -> "your phone isn't online. turnip will reconnect by itself when it is."
        Kind.RATE -> "you're going a little fast. wait a few seconds and try again."
        Kind.UNREACHABLE -> "the connection dropped or turnip didn't answer. check your connection and try again."
        Kind.SERVER -> "this isn't your fault. try again in a minute."
        Kind.SIGNED_OUT -> "sign in again with your key to keep going."
        Kind.EXPIRED -> Att.plain(err)
        Kind.TOO_BIG, Kind.OTHER -> err ?: "something went wrong"
    }

    /** What went wrong, in plain words, for a line on a page. */
    fun plain(err: String?): String? = err?.let { text(kind(null, it), it) }

    /** Shows what went wrong. With [retry], a card offers "try again"; otherwise a banner. */
    fun show(a: BaseActivity, err: String?, fallbackTitle: String, retry: (() -> Unit)? = null) {
        if (err == "cancelled") return
        val k = kind(a, err)
        val title = title(k, fallbackTitle); val text = text(k, err)
        if (retry != null && k != Kind.SIGNED_OUT && k != Kind.TOO_BIG && k != Kind.EXPIRED) {
            Popup.card(a, title, text, badge = icon(k), button = "try again", onButton = retry, second = "not now")
        } else Popup.titled(title, text, if (k == Kind.RATE || k == Kind.OFFLINE) Popup.Kind.WARN else Popup.Kind.ERROR)
    }

    fun icon(k: Kind) = when (k) {
        Kind.OFFLINE -> R.drawable.ic_wifi_off
        Kind.RATE -> R.drawable.ic_hourglass_top
        Kind.UNREACHABLE, Kind.SERVER -> R.drawable.ic_cloud_off
        else -> R.drawable.ic_error
    }

    /** One line for a connection bar: null when everything's fine. */
    fun connectionLine(ctx: Context): String? = when (Net.state) {
        Net.St.READY -> null
        Net.St.OFFLINE -> if (!online(ctx)) "no internet · messages send when you're back" else (Net.lastError ?: "can't reach turnip") + " · tap to retry"
        else -> if (!online(ctx)) "no internet · waiting to reconnect" else "connecting..."
    }
}
