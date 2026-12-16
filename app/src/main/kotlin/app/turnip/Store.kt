package app.turnip

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Everything turnip keeps lives on the phone, in private app storage.
 * No email, phone number or real name is ever asked for. The security key itself
 * is never stored: only a salted SHA-256 hash of it, so it can't be read back.
 */
class Store private constructor(ctx: Context) {
    private val prefs: SharedPreferences = ctx.getSharedPreferences("turnip", Context.MODE_PRIVATE)

    data class Account(val username: String, val displayName: String, val createdAt: Long, val question: String?)

    enum class FriendState { FRIEND, SENT, RECEIVED }

    data class Friend(val username: String, val state: FriendState, val isBot: Boolean, val online: Boolean)

    data class Message(val from: String, val text: String, val at: Long)

    // ---------- accounts ----------

    private fun accounts(): JSONObject = JSONObject(prefs.getString("accounts", "{}") ?: "{}")
    private fun saveAccounts(o: JSONObject) { prefs.edit().putString("accounts", o.toString()).apply() }

    fun exists(username: String): Boolean = username == BOT || accounts().has(username)

    fun account(username: String): Account? {
        val o = accounts().optJSONObject(username) ?: return null
        return Account(
            username,
            o.optString("displayName", username),
            o.optLong("createdAt"),
            if (o.has("question")) o.getString("question") else null,
        )
    }

    /** Creates the account and returns its new security key (shown once, never stored). */
    fun createAccount(typedName: String): String {
        val username = normalize(typedName)
        val key = newKey()
        val salt = newSalt()
        val all = accounts()
        all.put(username, JSONObject().apply {
            put("displayName", typedName.trim())
            put("createdAt", now())
            put("salt", salt)
            put("keyHash", hash(salt, key))
        })
        saveAccounts(all)
        // every new account starts friends with the turnip helper, who says hi
        setFriend(username, BOT, FriendState.FRIEND)
        addMessage(username, BOT, BOT, "hey ${typedName.trim()}! welcome to turnip. nobody here knows your email, phone or real name. add friends with the + button on the left.")
        return key
    }

    fun checkKey(username: String, key: String): Boolean {
        val o = accounts().optJSONObject(username) ?: return false
        return safeEquals(o.optString("keyHash"), hash(o.optString("salt"), key.trim()))
    }

    /** Replaces the security key (used after answering the security question) and returns the new one. */
    fun resetKey(username: String): String {
        val all = accounts()
        val o = all.getJSONObject(username)
        val key = newKey()
        val salt = newSalt()
        o.put("salt", salt)
        o.put("keyHash", hash(salt, key))
        saveAccounts(all)
        return key
    }

    fun setSecurityQuestion(username: String, question: String, answer: String) {
        val all = accounts()
        val o = all.getJSONObject(username)
        val salt = newSalt()
        o.put("question", question)
        o.put("answerSalt", salt)
        o.put("answerHash", hash(salt, normalizeAnswer(answer)))
        saveAccounts(all)
    }

    fun checkAnswer(username: String, answer: String): Boolean {
        val o = accounts().optJSONObject(username) ?: return false
        if (!o.has("answerHash")) return false
        return safeEquals(o.getString("answerHash"), hash(o.getString("answerSalt"), normalizeAnswer(answer)))
    }

    fun setDisplayName(username: String, name: String) {
        val all = accounts()
        all.getJSONObject(username).put("displayName", name.trim())
        saveAccounts(all)
    }

    fun deleteAccount(username: String) {
        val all = accounts()
        all.remove(username)
        saveAccounts(all)
        val ed = prefs.edit()
        for (k in prefs.all.keys) {
            if (k == "u_$username" || k.startsWith("c_") && k.split("|").contains(username)) ed.remove(k)
        }
        // remove this account from other local accounts' friend lists
        for (k in prefs.all.keys) if (k.startsWith("u_")) {
            val o = JSONObject(prefs.getString(k, "{}") ?: "{}")
            val f = o.optJSONObject("friends")
            if (f != null && f.has(username)) { f.remove(username); ed.putString(k, o.toString()) }
        }
        ed.apply()
        if (session == username) session = null
    }

    var session: String?
        get() = prefs.getString("session", null)
        set(v) { prefs.edit().apply { if (v == null) remove("session") else putString("session", v) }.apply() }

    // ---------- per-account data ----------

    private fun user(u: String): JSONObject = JSONObject(prefs.getString("u_$u", "{}") ?: "{}")
    private fun saveUser(u: String, o: JSONObject) { prefs.edit().putString("u_$u", o.toString()).apply() }

    fun isMuted(u: String) = user(u).optBoolean("muted", false)
    fun setMuted(u: String, muted: Boolean) { val o = user(u); o.put("muted", muted); saveUser(u, o) }

    private fun setFriend(owner: String, other: String, state: FriendState?) {
        val o = user(owner)
        val f = o.optJSONObject("friends") ?: JSONObject()
        if (state == null) f.remove(other) else f.put(other, state.name)
        o.put("friends", f)
        saveUser(owner, o)
    }

    fun friends(owner: String): List<Friend> {
        val f = user(owner).optJSONObject("friends") ?: return emptyList()
        val out = ArrayList<Friend>()
        val it = f.keys()
        while (it.hasNext()) {
            val name = it.next()
            val state = try { FriendState.valueOf(f.getString(name)) } catch (e: Exception) { FriendState.FRIEND }
            // only the helper is ever "online": there is no server to report anyone else yet
            out.add(Friend(name, state, name == BOT, name == BOT))
        }
        return out.sortedWith(compareByDescending<Friend> { lastMessage(owner, it.username)?.at ?: 0L }.thenBy { it.username })
    }

    sealed class AddResult {
        object Sent : AddResult()
        object Accepted : AddResult()
        object AlreadyFriends : AddResult()
        object AlreadySent : AddResult()
        object Self : AddResult()
        object Invalid : AddResult()
    }

    /** Sends a friend request. Accounts made on this same phone get it in their Received tab. */
    fun sendRequest(owner: String, typed: String): AddResult {
        val other = normalize(typed)
        if (!validUsername(other)) return AddResult.Invalid
        if (other == owner) return AddResult.Self
        val current = friends(owner).firstOrNull { it.username == other }?.state
        return when (current) {
            FriendState.FRIEND -> AddResult.AlreadyFriends
            FriendState.SENT -> AddResult.AlreadySent
            FriendState.RECEIVED -> { accept(owner, other); AddResult.Accepted }
            null -> {
                setFriend(owner, other, FriendState.SENT)
                if (accounts().has(other)) setFriend(other, owner, FriendState.RECEIVED)
                AddResult.Sent
            }
        }
    }

    fun accept(owner: String, other: String) {
        setFriend(owner, other, FriendState.FRIEND)
        if (accounts().has(other)) setFriend(other, owner, FriendState.FRIEND)
    }

    fun removeFriend(owner: String, other: String) {
        setFriend(owner, other, null)
        if (accounts().has(other)) setFriend(other, owner, null)
    }

    // ---------- messages ----------

    private fun chatKey(a: String, b: String) = "c_" + listOf(a, b).sorted().joinToString("|")

    fun messages(a: String, b: String): List<Message> {
        val arr = JSONArray(prefs.getString(chatKey(a, b), "[]") ?: "[]")
        return (0 until arr.length()).map {
            val m = arr.getJSONObject(it)
            Message(m.getString("from"), m.getString("text"), m.getLong("at"))
        }
    }

    fun addMessage(a: String, b: String, from: String, text: String) {
        val key = chatKey(a, b)
        val arr = JSONArray(prefs.getString(key, "[]") ?: "[]")
        arr.put(JSONObject().apply { put("from", from); put("text", text); put("at", now()) })
        // keep the newest 500 messages per chat
        val trimmed = if (arr.length() > 500) JSONArray().also { t -> for (i in arr.length() - 500 until arr.length()) t.put(arr.get(i)) } else arr
        prefs.edit().putString(key, trimmed.toString()).apply()
    }

    fun lastMessage(a: String, b: String): Message? = messages(a, b).lastOrNull()

    companion object {
        const val BOT = "turnip"

        @Volatile private var instance: Store? = null
        fun get(ctx: Context): Store = instance ?: synchronized(this) {
            instance ?: Store(ctx.applicationContext).also { instance = it }
        }

        val QUESTIONS = listOf(
            "what was the name of your first pet?",
            "what city were you born in?",
            "what was your first gamertag?",
            "what's your favorite game of all time?",
            "what's your best friend's first name?",
        )

        private val USERNAME = Regex("^[a-z0-9._]{3,20}$")
        fun normalize(s: String) = s.trim().lowercase()
        fun validUsername(s: String) = USERNAME.matches(normalize(s))
        private fun normalizeAnswer(s: String) = s.trim().lowercase().replace(Regex("\\s+"), " ")

        private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"
        private val random = SecureRandom()

        fun newKey(): String {
            val sb = StringBuilder()
            repeat(33) { sb.append(ALPHABET[random.nextInt(ALPHABET.length)]) }
            return sb.toString()
        }

        private fun newSalt(): String {
            val b = ByteArray(16)
            random.nextBytes(b)
            return b.joinToString("") { String.format("%02x", it) }
        }

        private fun hash(salt: String, value: String): String {
            val md = MessageDigest.getInstance("SHA-256")
            val d = md.digest((salt + ":" + value).toByteArray(Charsets.UTF_8))
            return d.joinToString("") { String.format("%02x", it) }
        }

        private fun safeEquals(a: String, b: String): Boolean =
            MessageDigest.isEqual(a.toByteArray(Charsets.UTF_8), b.toByteArray(Charsets.UTF_8))

        fun now() = System.currentTimeMillis()

        fun ago(at: Long): String {
            val s = (now() - at) / 1000
            return when {
                s < 60 -> "now"
                s < 3600 -> "${s / 60}m ago"
                s < 86400 -> "${s / 3600}h ago"
                s < 86400 * 7 -> "${s / 86400}d ago"
                else -> "${s / (86400 * 7)}w ago"
            }
        }
    }
}
