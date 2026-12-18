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

/** A profile's two theme colours, or null for turnip's default grey. */
fun JSONObject.theme(): List<String>? = optJSONArray("theme")?.let { a -> if (a.length() == 2) a.strings() else null }

data class User(
    val u: String,
    val name: String,
    val bio: String = "",
    val color: String = "#9CA3AF",
    val avatar: String? = null,
    val status: String = "offline",
    val bot: Boolean = false,
    val since: Long = 0,
    val pronouns: String = "",
    val banner: String? = null,
    val theme: List<String>? = null,
    val pattern: String = "plain",
    val badges: List<String> = emptyList(),
    val suspended: Boolean = false,
    val anim: Boolean = false,
    /** one of turnip's own bots */
    val official: Boolean = false,
) {
    val online get() = status != "offline"
    val isOwner get() = "owner" in badges
    companion object {
        fun from(o: JSONObject) = User(
            o.getString("u"), o.str("name") ?: o.getString("u"), o.optString("bio", ""), o.optString("color", "#9CA3AF"),
            o.str("avatar"), o.optString("status", "offline"), o.optBoolean("bot", false), o.optLong("since", 0),
            o.optString("pronouns", ""), o.str("banner"), o.theme(), o.optString("pattern", "plain"),
            o.optJSONArray("badges")?.strings() ?: emptyList(), o.optBoolean("suspended", false), o.optBoolean("anim", false),
            o.optBoolean("official", false),
        )
    }
}

data class Sticker(val id: String, val name: String)

/** Points at a locked attachment on the server: what kind it is and how big the locked file is. */
data class AttRef(val id: String, val kind: String, val size: Long)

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
    val sticker: Sticker? = null,
    /** reaction (an emoji, or "c:<id>" for a server emoji) to who reacted, in order */
    val reacts: Map<String, List<String>> = emptyMap(),
    val pinned: Boolean = false,
    val poll: Poll? = null,
    /** a locked video, voice message or file */
    val att: AttRef? = null,
    /** a bot's answer to a slash command: who used it and which one */
    val cmd: Pair<String, String>? = null,
    /** only the person who used the command sees this, and it isn't kept */
    val eph: Boolean = false,
    /** bots whose manuals this message carries, ready to save as a PDF */
    val manual: List<String> = emptyList(),
) {
    companion object {
        fun from(o: JSONObject): Msg {
            val img = o.opt("img")
            return Msg(
                o.getString("id"), o.getString("from"), o.optString("text", ""), o.optLong("ts"),
                img as? String, img != null && img != JSONObject.NULL, o.optLong("edited", 0), o.str("replyTo"), o.str("nonce"),
                o.optBoolean("sys", false), false, o.optJSONObject("sticker")?.let { Sticker(it.getString("id"), it.optString("name")) },
                reactsFrom(o.optJSONObject("reacts")), o.optJSONObject("pinned") != null, o.optJSONObject("poll")?.let { Poll.from(it) },
                o.optJSONObject("att")?.let { AttRef(it.optString("id"), it.optString("kind"), it.optLong("size")) },
                o.optJSONObject("cmd")?.let { it.optString("u") to it.optString("name") }, o.optBoolean("eph", false),
                o.optJSONArray("manual")?.strings() ?: emptyList(),
            )
        }
        fun reactsFrom(o: JSONObject?): Map<String, List<String>> {
            if (o == null) return emptyMap()
            val out = LinkedHashMap<String, List<String>>()
            for (k in o.keys()) o.optJSONArray(k)?.strings()?.takeIf { it.isNotEmpty() }?.let { out[k] = it }
            return out
        }
    }
}

/** A poll inside a message: answers, who picked what, and when voting ends. */
data class Poll(val q: String, val opts: List<String>, val multi: Boolean, val ends: Long, val votes: Map<String, List<Int>>) {
    val ended get() = System.currentTimeMillis() >= ends
    fun count(i: Int) = votes.values.count { i in it }
    val voters get() = votes.size
    fun mine(me: String) = votes[me] ?: emptyList()
    companion object {
        fun from(o: JSONObject): Poll {
            val v = LinkedHashMap<String, List<Int>>()
            o.optJSONObject("votes")?.let { vs -> for (k in vs.keys()) { val a = vs.optJSONArray(k) ?: continue; v[k] = (0 until a.length()).map { a.optInt(it) } } }
            return Poll(o.optString("q"), o.optJSONArray("opts")?.strings() ?: emptyList(), o.optBoolean("multi"), o.optLong("ends"), v)
        }
    }
}

data class Channel(val id: String, val name: String, val kind: String, val topic: String = "", val slow: Int = 0, val nsfw: Boolean = false, val readonly: Boolean = false) {
    val isVoice get() = kind == "voice"
}

data class Member(val u: String, val status: String, val roles: List<String> = emptyList(), val timeout: Long = 0)
data class Role(val id: String, val name: String, val color: String, val perms: List<String>, val hoist: Boolean)
data class Emoji(val id: String, val name: String)
/** A bot in a server: what it is, what it may do there, who added it, and its settings (only for people who manage the server). */
data class BotSlot(val u: String, val kind: String, val perms: List<String>, val by: String, val cfg: JSONObject?)
data class AuditEntry(val ts: Long, val by: String, val what: String)
data class Welcome(val on: Boolean, val title: String, val text: String)
/** An extra invite link: a code (custom or random), who made it, how many used it, its limit and when it ends (0 = never). */
data class Invite(val code: String, val by: String, val uses: Int, val max: Int, val expires: Long) {
    val link get() = "turnip://invite/$code"
}

/** Everything a server member can be allowed to do, with the words the app shows for each. */
object Perms {
    val ALL = listOf(
        "administrator" to "administrator · can do everything",
        "manage_server" to "manage server · name, looks, rules, listing",
        "manage_channels" to "manage channels",
        "manage_roles" to "manage roles",
        "manage_emojis" to "manage emojis and stickers",
        "kick" to "kick members",
        "ban" to "ban members",
        "timeout" to "time out members",
        "manage_messages" to "delete other people's messages",
        "mention_everyone" to "mention @everyone",
        "send_messages" to "send messages",
        "attach_files" to "send pictures",
        "use_stickers" to "use stickers",
        "speak" to "join voice and talk",
        "create_invite" to "see and share the invite",
        "view_audit" to "see the audit log",
    )
}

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
    val banner: String? = null,
    val theme: List<String>? = null,
    val pattern: String = "stripes",
    val created: Long = 0,
    val nsfw: Boolean = false,
    val verification: String = "none",
    val rules: String = "",
    val welcome: Welcome? = null,
    val filter: List<String> = emptyList(),
    val roles: List<Role> = emptyList(),
    val everyone: List<String> = emptyList(),
    val emojis: List<Emoji> = emptyList(),
    val stickers: List<Emoji> = emptyList(),
    val bans: List<String> = emptyList(),
    val audit: List<AuditEntry> = emptyList(),
    val perms: Set<String> = emptySet(),
    val publicProblems: List<String> = emptyList(),
    val invites: List<Invite> = emptyList(),
    val anim: Boolean = false,
    val bots: List<BotSlot> = emptyList(),
) {
    /** members who are people, not bots */
    val people get() = members.filter { m -> bots.none { it.u == m.u } }
    fun onlineCount() = people.count { it.status != "offline" }
    fun bot(u: String) = bots.firstOrNull { it.u == u }
    fun can(p: String) = p in perms
    val isMod get() = can("manage_server") || can("manage_channels") || can("manage_roles") || can("manage_emojis") || can("kick") || can("ban") || can("timeout") || can("view_audit")
    fun member(u: String) = members.firstOrNull { it.u == u }
    /** The colour of someone's highest role, if it has one. */
    fun roleColor(u: String): String? {
        val mine = member(u)?.roles ?: return null
        return roles.firstOrNull { it.id in mine && it.color.uppercase() != "#9CA3AF" }?.color
    }
    fun topRole(u: String): Role? { val mine = member(u)?.roles ?: return null; return roles.firstOrNull { it.id in mine } }
    companion object {
        fun from(o: JSONObject): Server {
            val v = HashMap<String, List<String>>()
            o.optJSONObject("voice")?.let { vo -> vo.keys().forEach { k -> v[k] = vo.getJSONArray(k).strings() } }
            fun emojis(k: String) = o.optJSONArray(k)?.objects()?.map { Emoji(it.getString("id"), it.getString("name")) } ?: emptyList()
            return Server(
                o.getString("id"), o.getString("name"), o.optString("desc", ""), o.optString("color", "#F2C400"), o.str("icon"),
                o.getString("owner"), o.optBoolean("isPublic", false), o.str("invite"),
                o.getJSONArray("channels").objects().map {
                    Channel(it.getString("id"), it.getString("name"), it.optString("kind", "text"), it.optString("topic", ""),
                        it.optInt("slow", 0), it.optBoolean("nsfw", false), it.optBoolean("readonly", false))
                },
                o.getJSONArray("members").objects().map { Member(it.getString("u"), it.optString("status", "offline"), it.optJSONArray("roles")?.strings() ?: emptyList(), it.optLong("timeout", 0)) },
                v,
                o.str("banner"), o.theme(), o.optString("pattern", "stripes"), o.optLong("created", 0), o.optBoolean("nsfw", false),
                o.optString("verification", "none"), o.optString("rules", ""),
                o.optJSONObject("welcome")?.let { Welcome(it.optBoolean("on"), it.optString("title"), it.optString("text")) },
                o.optJSONArray("filter")?.strings() ?: emptyList(),
                o.optJSONArray("roles")?.objects()?.map { Role(it.getString("id"), it.optString("name"), it.optString("color", "#9CA3AF"), it.optJSONArray("perms")?.strings() ?: emptyList(), it.optBoolean("hoist")) } ?: emptyList(),
                o.optJSONArray("everyone")?.strings() ?: emptyList(),
                emojis("emojis"), emojis("stickers"),
                o.optJSONArray("bans")?.strings() ?: emptyList(),
                o.optJSONArray("audit")?.objects()?.map { AuditEntry(it.optLong("ts"), it.optString("by"), it.optString("what")) } ?: emptyList(),
                (o.optJSONArray("perms")?.strings() ?: emptyList()).toSet(),
                o.optJSONArray("publicProblems")?.strings() ?: emptyList(),
                o.optJSONArray("invites")?.objects()?.map { Invite(it.getString("code"), it.optString("by"), it.optInt("uses"), it.optInt("max"), it.optLong("expires")) } ?: emptyList(),
                o.optBoolean("anim", false),
                o.optJSONArray("bots")?.objects()?.map { BotSlot(it.getString("u"), it.optString("kind", "custom"), it.optJSONArray("perms")?.strings() ?: emptyList(), it.optString("by"), it.optJSONObject("cfg")) } ?: emptyList(),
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
