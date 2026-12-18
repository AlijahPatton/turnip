package app.turnip

import android.content.Context
import android.util.Base64
import org.json.JSONObject
import java.nio.ByteBuffer
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Locks videos, voice messages and files on this phone before they're uploaded.
 *
 * Every phone makes its own key pair (P-256). Only the public half goes to the server.
 * Each attachment gets a fresh random key; the file is locked with AES-GCM in pieces, and that key
 * is sealed separately for every phone in the chat (ECDH with a one-time key, then AES-GCM).
 * The server stores locked pieces and sealed keys only, so nobody with access to the storage can
 * watch a video. When someone joins a chat later, or signs in on a new phone, a phone that can already
 * open the older ones seals their keys for the new phone too (see [Att.shareKeys]).
 */
object Vault {
    private val random = SecureRandom()
    private const val INFO = "turnip-att-v1"
    /** piece number used for the locked details (name, length, preview picture) */
    const val META_PIECE = -1
    private var registeredFor: String? = null

    private fun store(ctx: Context) = ctx.applicationContext.getSharedPreferences("vault", Context.MODE_PRIVATE)
    private fun b64(b: ByteArray) = Base64.encodeToString(b, Base64.NO_WRAP)
    private fun unb64(s: String) = Base64.decode(s, Base64.DEFAULT)

    /** This phone's key pair for the signed-in account. Made the first time it's needed. */
    @Synchronized fun keyPair(ctx: Context, user: String): KeyPair {
        val sp = store(ctx)
        val pr = sp.getString("priv_$user", null); val pu = sp.getString("pub_$user", null)
        if (pr != null && pu != null) try {
            val kf = KeyFactory.getInstance("EC")
            return KeyPair(kf.generatePublic(X509EncodedKeySpec(unb64(pu))), kf.generatePrivate(PKCS8EncodedKeySpec(unb64(pr))))
        } catch (_: Exception) {}
        val kp = newPair()
        sp.edit().putString("priv_$user", b64(kp.private.encoded)).putString("pub_$user", b64(kp.public.encoded)).remove("kid_$user").apply()
        return kp
    }

    private fun newPair(): KeyPair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1"), random) }.generateKeyPair()

    fun kid(ctx: Context, user: String): String? = store(ctx).getString("kid_$user", null)

    /** Tells the server this phone's public key, once per session. */
    fun register(ctx: Context) {
        val me = State.myName; if (me.isEmpty() || registeredFor == me) return
        val kp = try { keyPair(ctx, me) } catch (e: Exception) { return }
        Net.call("device_key", "pub" to b64(kp.public.encoded)) { r, _ ->
            val id = r?.optString("id").orEmpty()
            if (id.isNotEmpty()) { store(ctx).edit().putString("kid_$me", id).apply(); registeredFor = me }
        }
    }

    fun forget() { registeredFor = null }

    /** A fresh key for one attachment: 32 bytes of key and 8 bytes that start each piece's nonce. */
    fun newFileKey(): ByteArray = ByteArray(40).also { random.nextBytes(it) }

    private fun pieceIv(fk: ByteArray, i: Int) = ByteBuffer.allocate(12).put(fk, 32, 8).putInt(i).array()

    fun lock(fk: ByteArray, i: Int, plain: ByteArray, len: Int = plain.size): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(fk, 0, 32, "AES"), GCMParameterSpec(128, pieceIv(fk, i)))
        return c.doFinal(plain, 0, len)
    }

    fun unlock(fk: ByteArray, i: Int, locked: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, SecretKeySpec(fk, 0, 32, "AES"), GCMParameterSpec(128, pieceIv(fk, i)))
        return c.doFinal(locked)
    }

    private fun wrapKey(priv: PrivateKey, pub: PublicKey): SecretKeySpec {
        val ka = KeyAgreement.getInstance("ECDH"); ka.init(priv); ka.doPhase(pub, true)
        val md = MessageDigest.getInstance("SHA-256"); md.update(ka.generateSecret()); md.update(INFO.toByteArray())
        return SecretKeySpec(md.digest(), "AES")
    }

    /** Seals [fk] for each device (id to public key). Gives the one-time public key and the sealed copies. */
    fun seal(fk: ByteArray, devices: List<Pair<String, String>>): Pair<String, JSONObject> {
        val eph = newPair(); val kf = KeyFactory.getInstance("EC")
        val out = JSONObject()
        for ((id, pubB64) in devices) try {
            val pub = kf.generatePublic(X509EncodedKeySpec(unb64(pubB64)))
            val iv = ByteArray(12).also { random.nextBytes(it) }
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.ENCRYPT_MODE, wrapKey(eph.private, pub), GCMParameterSpec(128, iv))
            out.put(id, b64(iv + c.doFinal(fk)))
        } catch (_: Exception) {}
        return b64(eph.public.encoded) to out
    }

    /** Opens the copy sealed for this phone, or null if there isn't one. */
    fun open(ctx: Context, ephB64: String, keys: JSONObject, ephs: JSONObject? = null): ByteArray? {
        val me = State.myName; val kid = kid(ctx, me) ?: return null
        val w = keys.optString(kid).ifEmpty { return null }
        // keys handed over later were sealed with their own one-time key
        val e = ephs?.optString(kid)?.takeIf { it.isNotEmpty() } ?: ephB64
        return try {
            val kp = keyPair(ctx, me)
            val eph = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(unb64(e)))
            val raw = unb64(w)
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, wrapKey(kp.private, eph), GCMParameterSpec(128, raw, 0, 12))
            c.doFinal(raw, 12, raw.size - 12).takeIf { it.size == 40 }
        } catch (e: Exception) { null }
    }
}
