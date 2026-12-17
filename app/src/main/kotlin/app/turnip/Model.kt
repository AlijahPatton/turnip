package app.turnip

import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

fun JSONObject.str(k: String): String? = if (has(k) && !isNull(k)) optString(k) else null
fun JSONArray.objects(): List<JSONObject> = (0 until length()).map { getJSONObject(it) }
fun JSONArray.strings(): List<String> = (0 until length()).map { getString(it) }

data class User(
    val u: String,
    val name: String,
    val bio: String = "",
    val color: String = "#F2C400",
    val avatar: String? = null,
    val status: String = "offline",
    val bot: Boolean = false,
    val since: Long = 0,
) {
    val online get() = status != "offline"
    companion object {
        fun from(o: JSONObject) = User(
            o.getString("u"), o.str("name") ?: o.getString("u"), o.optString("bio", ""), o.optString("color", "#F2C400"),
            o.str("avatar"), o.optString("status", "offline"), o.optBoolean("bot", false), o.optLong("since", 0),
        )
    }
}

data class Msg(
    val id: String,
    val from: String,
    val text: String,
    val ts: Long,
    val img: String? = null,
    val hasImg: Boolean = false,
    val edited: Long = 0,
    val replyTo: String? = null,
    val nonce: String? = null,
    val sys: Boolean = false,
    val pending: Boolean = false,
) {
    companion object {
        fun from(o: JSONObject): Msg {
            val img = o.opt("img")
            return Msg(
                o.getString("id"), o.getString("from"), o.optString("text", ""), o.optLong("ts"),
                img as? String, img != null && img != JSONObject.NULL, o.optLong("edited", 0), o.str("replyTo"), o.str("nonce"),
                o.optBoolean("sys", false),
            )
        }
    }
}

data class Channel(val id: String, val name: String, val kind: String, val topic: String = "") {
    val isVoice get() = kind == "voice"
}

data class Member(val u: String, val status: String)

data class Server(
    val id: String,
    val name: String,
    val desc: String,
    val color: String,
    val icon: String?,
    val owner: String,
    val isPublic: Boolean,
    val invite: String?,
    val channels: List<Channel>,
    val members: List<Member>,
    val voice: Map<String, List<String>>,
) {
    fun onlineCount() = members.count { it.status != "offline" }
    companion object {
        fun from(o: JSONObject): Server {
            val v = HashMap<String, List<String>>()
            o.optJSONObject("voice")?.let { vo -> vo.keys().forEach { k -> v[k] = vo.getJSONArray(k).strings() } }
            return Server(
                o.getString("id"), o.getString("name"), o.optString("desc", ""), o.optString("color", "#F2C400"), o.str("icon"),
                o.getString("owner"), o.optBoolean("isPublic", false), o.str("invite"),
                o.getJSONArray("channels").objects().map { Channel(it.getString("id"), it.getString("name"), it.optString("kind", "text"), it.optString("topic", "")) },
                o.getJSONArray("members").objects().map { Member(it.getString("u"), it.optString("status", "offline")) },
                v,
            )
        }
    }
}

object Keys {
    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"
    private val random = SecureRandom()
    val USERNAME = Regex("^[a-z0-9._]{3,20}$")

    val QUESTIONS = listOf(
        "what was the name of your first pet?",
        "what city were you born in?",
        "what was your first gamertag?",
        "what's your favorite game of all time?",
        "what's your best friend's first name?",
        "what was the first game you ever played?",
        "what's the name of the street you grew up on?",
    )

    fun newKey(): String {
        val sb = StringBuilder()
        repeat(33) { sb.append(ALPHABET[random.nextInt(ALPHABET.length)]) }
        return sb.toString()
    }

    fun nonce(): String = newKey().substring(0, 12)
    fun dmConv(a: String, b: String) = "dm:" + listOf(a, b).sorted().joinToString("|")
}

object Time {
    fun ago(at: Long): String {
        val s = (System.currentTimeMillis() - at) / 1000
        return when {
            s < 60 -> "now"
            s < 3600 -> "${s / 60}m ago"
            s < 86400 -> "${s / 3600}h ago"
            s < 86400 * 7 -> "${s / 86400}d ago"
            else -> "${s / (86400 * 7)}w ago"
        }
    }

    fun clock(at: Long, h24: Boolean): String {
        val today = Calendar.getInstance()
        val then = Calendar.getInstance().apply { timeInMillis = at }
        val t = SimpleDateFormat(if (h24) "HH:mm" else "h:mm a", Locale.getDefault()).format(Date(at))
        return when {
            today.get(Calendar.YEAR) == then.get(Calendar.YEAR) && today.get(Calendar.DAY_OF_YEAR) == then.get(Calendar.DAY_OF_YEAR) -> t
            today.get(Calendar.YEAR) == then.get(Calendar.YEAR) && today.get(Calendar.DAY_OF_YEAR) - then.get(Calendar.DAY_OF_YEAR) == 1 -> "yesterday $t"
            else -> SimpleDateFormat("MMM d", Locale.getDefault()).format(Date(at)) + " " + t
        }
    }
}
