package app.turnip

import android.app.Activity
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.util.Base64
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.util.concurrent.Executors

/**
 * Videos, voice messages and files in chat. Everything is locked on this phone (see [Vault]) and sent
 * to the server in pieces; downloads are unlocked into turnip's own cache and never leave the phone
 * unless you save them.
 */
object Att {
    const val CHUNK = 384 * 1024
    const val MAX_PLAIN = 15L * 1024 * 1024
    const val REQ_SAVE = 9301

    class Info(val id: String, val kind: String, val size: Long, val n: Int, val fk: ByteArray, val meta: JSONObject) {
        val name get() = meta.optString("name", "file")
        val mime get() = meta.optString("mime", "application/octet-stream")
        val dur get() = meta.optLong("dur", 0)
        val thumb: Bitmap? by lazy { meta.optString("thumb").takeIf { it.isNotEmpty() }?.let { Avatars.bitmap(it) } }
    }

    private val main = Handler(Looper.getMainLooper())
    private val bg = Executors.newSingleThreadExecutor()
    private val infos = HashMap<String, Info>()
    private val infoWait = HashMap<String, MutableList<(Info?, String?) -> Unit>>()
    private val fetchWait = HashMap<String, MutableList<(File?, String?) -> Unit>>()
    /** download progress (0..1) by attachment id, and upload progress by the local message's nonce */
    val down = HashMap<String, Float>()
    val up = HashMap<String, Float>()
    private val cancelled = HashSet<String>()

    fun dir(ctx: Context) = File(ctx.cacheDir, "att").apply { mkdirs() }
    fun cached(ctx: Context, id: String): File? = File(dir(ctx), id).takeIf { it.isFile && it.length() > 0 }
    fun known(id: String): Info? = infos[id]

    /** "a video", "a voice message" or "a file", for previews. */
    fun word(m: Msg): String? = when (m.att?.kind) { null -> null; "video" -> "a video"; "voice" -> "a voice message"; else -> "a file" }

    fun sizeText(b: Long): String = when {
        b >= 1024 * 1024 -> String.format("%.1f MB", b / 1048576.0)
        b >= 1024 -> "${b / 1024} KB"
        else -> "$b bytes"
    }
    fun durText(ms: Long): String { val s = (ms / 1000).coerceAtLeast(0); return "%d:%02d".format(s / 60, s % 60) }

    /** Plain words for what went wrong, for the person to read. */
    fun plain(err: String?): String = when {
        err == null -> "something went wrong"
        err.contains("expired") -> "this has expired. turnip keeps videos and files for a while, then makes room for new ones."
        else -> err
    }

    // ---------- sending ----------

    /**
     * Locks [file] and uploads it into [conv]. [done] gets the attachment id to send in a message.
     * [tag] lets the upload be cancelled with [cancel].
     */
    fun upload(ctx: Context, conv: String, kind: String, file: File, meta: JSONObject, tag: String, onProgress: (Float) -> Unit, done: (String?, String?) -> Unit) {
        val plainLen = file.length()
        if (plainLen <= 0) { done(null, "that file is empty"); return }
        if (plainLen > MAX_PLAIN) { done(null, "that's too big. videos and files can be up to 15 MB."); return }
        val n = ((plainLen + CHUNK - 1) / CHUNK).toInt()
        val size = plainLen + 16L * n
        Net.call("chat_keys", "conv" to conv) { r, err ->
            if (r == null) { done(null, err); return@call }
            val devices = r.getJSONArray("keys").objects().map { it.optString("id") to it.optString("pub") }
            if (devices.isEmpty()) { done(null, "nobody in this chat can open files yet. they need the newest turnip."); return@call }
            bg.execute {
                val fk = Vault.newFileKey()
                val sealed = try { Vault.seal(fk, devices) } catch (e: Exception) { null }
                val metaBox = try { b64(Vault.lock(fk, Vault.META_PIECE, meta.toString().toByteArray())) } catch (e: Exception) { null }
                main.post {
                    if (sealed == null || metaBox == null || sealed.second.length() == 0) { done(null, "couldn't lock that file on this phone"); return@post }
                    val p = JSONObject().put("conv", conv).put("kind", kind).put("size", size).put("n", n).put("eph", sealed.first).put("keys", sealed.second).put("meta", metaBox)
                    Net.call("att_begin", p) { b, berr ->
                        if (b == null) { done(null, berr); return@call }
                        val id = b.getString("id")
                        sendPiece(ctx, id, file, fk, 0, n, 0, tag, onProgress) { ok, perr ->
                            if (!ok) { done(null, perr); return@sendPiece }
                            Net.call("att_end", "id" to id) { _, eerr ->
                                if (eerr != null) { done(null, eerr); return@call }
                                infos[id] = Info(id, kind, size, n, fk, meta)
                                bg.execute { try { file.copyTo(File(dir(ctx), id), overwrite = true) } catch (_: Exception) {}; main.post { done(id, null) } }
                            }
                        }
                    }
                }
            }
        }
    }

    fun cancel(tag: String) { cancelled.add(tag) }

    private fun sendPiece(ctx: Context, id: String, file: File, fk: ByteArray, i: Int, n: Int, tries: Int, tag: String, onProgress: (Float) -> Unit, done: (Boolean, String?) -> Unit) {
        if (tag in cancelled) { cancelled.remove(tag); done(false, "cancelled"); return }
        if (i >= n) { done(true, null); return }
        bg.execute {
            val data = try {
                RandomAccessFile(file, "r").use { f ->
                    val buf = ByteArray(minOf(CHUNK.toLong(), f.length() - i.toLong() * CHUNK).toInt())
                    f.seek(i.toLong() * CHUNK); f.readFully(buf); b64(Vault.lock(fk, i, buf))
                }
            } catch (e: Exception) { null }
            main.post {
                if (data == null) { done(false, "couldn't read that file"); return@post }
                Net.call("att_chunk", "id" to id, "i" to i, "data" to data) { _, err ->
                    if (err != null) {
                        if (tries < 3 && !err.contains("gone")) main.postDelayed({ sendPiece(ctx, id, file, fk, i, n, tries + 1, tag, onProgress, done) }, 1500L * (tries + 1))
                        else done(false, if (err.contains("connection") || err.contains("reach")) "the upload stopped because the connection dropped. try again." else err)
                        return@call
                    }
                    onProgress((i + 1f) / n)
                    sendPiece(ctx, id, file, fk, i + 1, n, 0, tag, onProgress, done)
                }
            }
        }
    }

    // ---------- opening ----------

    /** The unlocked details of an attachment: its name, length and preview picture. */
    fun info(ctx: Context, id: String, cb: (Info?, String?) -> Unit) {
        infos[id]?.let { cb(it, null); return }
        val waiting = infoWait[id]; if (waiting != null) { waiting.add(cb); return }
        infoWait[id] = mutableListOf(cb)
        fun finish(i: Info?, e: String?) { if (i != null) infos[id] = i; infoWait.remove(id)?.forEach { it(i, e) } }
        Net.call("att_info", "id" to id) { r, err ->
            if (r == null) { finish(null, err); return@call }
            bg.execute {
                val fk = Vault.open(ctx, r.optString("eph"), r.optJSONObject("keys") ?: JSONObject(), r.optJSONObject("ephs"))
                val meta = fk?.let { try { JSONObject(String(Vault.unlock(it, Vault.META_PIECE, unb64(r.optString("meta"))))) } catch (e: Exception) { null } }
                main.post {
                    if (fk == null || meta == null) finish(null, WAITING)
                    else finish(Info(id, r.optString("kind"), r.optLong("size"), r.optInt("n"), fk, meta), null)
                }
            }
        }
    }

    /** Downloads and unlocks the whole file into turnip's cache. */
    fun fetch(ctx: Context, id: String, cb: (File?, String?) -> Unit) {
        cached(ctx, id)?.let { cb(it, null); return }
        val waiting = fetchWait[id]; if (waiting != null) { waiting.add(cb); return }
        fetchWait[id] = mutableListOf(cb)
        fun finish(f: File?, e: String?) { down.remove(id); fetchWait.remove(id)?.forEach { it(f, e) }; State.fire("att:$id") }
        info(ctx, id) { info, err ->
            if (info == null) { finish(null, err); return@info }
            val part = File(dir(ctx), "$id.part"); part.delete()
            fun piece(i: Int, tries: Int) {
                if (i >= info.n) { val out = File(dir(ctx), id); if (part.renameTo(out)) finish(out, null) else finish(null, "couldn't save that on this phone"); return }
                Net.call("att_get", "id" to id, "i" to i) { r, gerr ->
                    if (r == null) {
                        if (tries < 3 && gerr?.contains("expired") != true) main.postDelayed({ piece(i, tries + 1) }, 1500L * (tries + 1)) else { part.delete(); finish(null, gerr) }
                        return@call
                    }
                    val data = r.optString("data")
                    bg.execute {
                        val ok = try { FileOutputStream(part, true).use { it.write(Vault.unlock(info.fk, i, unb64(data))) }; true } catch (e: Exception) { false }
                        main.post {
                            if (!ok) { part.delete(); finish(null, "this file didn't unlock. it may have been changed on the way."); return@post }
                            down[id] = (i + 1f) / info.n; State.fire("att:$id")
                            piece(i + 1, 0)
                        }
                    }
                }
            }
            down[id] = 0f; State.fire("att:$id")
            piece(0, 0)
        }
    }

    /** Opens a downloaded file in another app on this phone (only that app gets to read it). */
    fun openWith(a: BaseActivity, id: String) {
        fetch(a, id) { f, err ->
            val info = infos[id]
            if (f == null || info == null) { Errors.show(a, err, "couldn't open that"); return@fetch }
            val uri = AttProvider.uri(a, id, info.name)
            val i = Intent(Intent.ACTION_VIEW).setDataAndType(uri, info.mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            try { a.startActivity(Intent.createChooser(i, "open ${info.name}")) } catch (e: Exception) { a.toast("no app on this phone can open that") }
        }
    }

    // ---------- handing keys to new members and new phones ----------
    const val WAITING = "sent before you joined. it opens once someone who has it opens turnip"
    private var sharing = false
    private var again = false

    /**
     * Seals the keys of videos and files this phone can open for people in the same chats who can't yet:
     * someone who joined later, or a phone that signed in later. The server only ever sees sealed keys.
     */
    fun shareKeys(ctx: Context) {
        if (State.myName.isEmpty() || Vault.kid(ctx, State.myName) == null) return
        if (sharing) { again = true; return }
        sharing = true; again = false
        Net.call("att_needs") { r, _ ->
            val items = r?.optJSONArray("items")?.objects() ?: emptyList()
            fun next(i: Int) {
                if (i >= items.size) { sharing = false; if (again || items.size >= 20) main.postDelayed({ shareKeys(ctx) }, 3000); return }
                val item = items[i]; val id = item.optString("id")
                val need = item.optJSONArray("need")?.objects()?.map { it.optString("id") to it.optString("pub") } ?: emptyList()
                info(ctx, id) { inf, _ ->
                    if (inf == null || need.isEmpty()) { next(i + 1); return@info }
                    bg.execute {
                        val sealed = try { Vault.seal(inf.fk, need) } catch (e: Exception) { null }
                        main.post {
                            if (sealed == null || sealed.second.length() == 0) next(i + 1)
                            else Net.call("att_share", "id" to id, "eph" to sealed.first, "keys" to sealed.second) { _, _ -> next(i + 1) }
                        }
                    }
                }
            }
            if (items.isEmpty()) { sharing = false; if (again) shareKeys(ctx) } else next(0)
        }
    }

    /** Someone sealed a key for this phone: try opening it again. */
    fun onShared(id: String) { infos.remove(id); State.fire("attshared:$id"); State.fire("att:$id") }

    // ---------- saving to the phone ----------
    private var pendingSave: File? = null

    /** Asks where to save it, then writes the unlocked file there. */
    fun save(a: Activity, id: String) {
        val ba = a as? BaseActivity ?: return
        fetch(a, id) { f, err ->
            val info = infos[id]
            if (f == null || info == null) { Errors.show(ba, err, "couldn't download that"); return@fetch }
            pendingSave = f
            val i = Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(info.mime).putExtra(Intent.EXTRA_TITLE, info.name)
            try { a.startActivityForResult(i, REQ_SAVE) } catch (e: Exception) { ba.toast("this phone has no place to save files") }
        }
    }

    fun onSaveResult(a: BaseActivity, requestCode: Int, resultCode: Int, data: Intent?): Boolean {
        if (requestCode != REQ_SAVE) return false
        val f = pendingSave; pendingSave = null
        val uri = data?.data
        if (resultCode != Activity.RESULT_OK || f == null || uri == null) return true
        bg.execute {
            val ok = try { a.contentResolver.openOutputStream(uri)?.use { out -> f.inputStream().use { it.copyTo(out) } } != null } catch (e: Exception) { false }
            main.post { if (ok) Popup.say("saved to your phone", Popup.Kind.OK) else Errors.show(a, "couldn't save it there", "couldn't save") }
        }
        return true
    }

    // ---------- forwarding ----------

    /** Unlocks it here, then locks a new copy for the other chat. Storage never holds an open copy. */
    fun forward(a: BaseActivity, m: Msg, targetConv: String, target: JSONObject, label: String) {
        val att = m.att ?: return
        Popup.say("forwarding...", Popup.Kind.INFO)
        fetch(a, att.id) { f, err ->
            val info = infos[att.id]
            if (f == null || info == null) { Errors.show(a, err, "couldn't forward that"); return@fetch }
            val copy = File(dir(a), "fwd-" + Keys.nonce()); try { f.copyTo(copy, overwrite = true) } catch (e: Exception) { a.toast("couldn't forward that"); return@fetch }
            upload(a, targetConv, info.kind, copy, info.meta, "fwd", {}) { id, uerr ->
                copy.delete()
                if (id == null) { Errors.show(a, uerr, "couldn't forward that"); return@upload }
                val p = JSONObject(target.toString()).put("nonce", Keys.nonce()).put("att", id)
                if (m.text.isNotEmpty()) p.put("text", m.text)
                Net.call(if (p.has("to")) "dm_send" else "ch_send", p) { _, serr -> if (serr != null) Errors.show(a, serr, "couldn't forward that") else a.toast("forwarded to $label") }
            }
        }
    }

    // ---------- preparing what you pick ----------

    /** Copies a picked file into turnip's cache, if it's small enough. Gives the file, its name and type. */
    fun copyIn(ctx: Context, uri: Uri, cb: (File?, String, String, String?) -> Unit) {
        bg.execute {
            var name = "file"; var size = -1L
            try { ctx.contentResolver.query(uri, null, null, null, null)?.use { c -> if (c.moveToFirst()) {
                c.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 }?.let { name = c.getString(it) ?: name }
                c.getColumnIndex(OpenableColumns.SIZE).takeIf { it >= 0 }?.let { if (!c.isNull(it)) size = c.getLong(it) }
            } } } catch (_: Exception) {}
            val mime = ctx.contentResolver.getType(uri) ?: "application/octet-stream"
            name = name.replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001f]"), "_").take(120).ifBlank { "file" }
            if (size > MAX_PLAIN) { main.post { cb(null, name, mime, "that's too big. files can be up to 15 MB.") }; return@execute }
            val out = File(dir(ctx), "pick-" + Keys.nonce())
            val err = try {
                var total = 0L
                ctx.contentResolver.openInputStream(uri)?.use { inp -> FileOutputStream(out).use { o ->
                    val buf = ByteArray(64 * 1024)
                    while (true) { val r = inp.read(buf); if (r < 0) break; total += r; if (total > MAX_PLAIN) throw IllegalStateException("big"); o.write(buf, 0, r) }
                } } ?: throw IllegalStateException("open")
                null
            } catch (e: IllegalStateException) { out.delete(); if (e.message == "big") "that's too big. files can be up to 15 MB." else "couldn't read that file" }
            catch (e: Exception) { out.delete(); "couldn't read that file" }
            main.post { cb(if (err == null) out else null, name, mime, err) }
        }
    }

    /** Length, size and a small preview picture of a video. */
    fun videoMeta(file: File, name: String): JSONObject {
        val meta = JSONObject().put("name", name).put("mime", "video/mp4")
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(file.absolutePath)
            meta.put("dur", r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0)
            var w = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            var h = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val rot = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            if (rot == 90 || rot == 270) { val t = w; w = h; h = t }
            meta.put("w", w).put("h", h)
            r.getFrameAtTime(500_000)?.let { frame ->
                val sc = 320f / maxOf(frame.width, frame.height)
                val small = if (sc < 1f) Bitmap.createScaledBitmap(frame, (frame.width * sc).toInt().coerceAtLeast(1), (frame.height * sc).toInt().coerceAtLeast(1), true) else frame
                val bo = ByteArrayOutputStream(); small.compress(Bitmap.CompressFormat.JPEG, 70, bo)
                meta.put("thumb", b64(bo.toByteArray()))
            }
        } catch (_: Exception) {} finally { try { r.release() } catch (_: Exception) {} }
        return meta
    }

    // ---------- voice messages ----------
    private var player: MediaPlayer? = null
    var playing: String? = null; private set

    fun toggleVoice(ctx: Context, id: String, onError: (String?) -> Unit) {
        if (playing == id) { stopVoice(); return }
        fetch(ctx, id) { f, err ->
            if (f == null) { onError(err); return@fetch }
            stopVoice()
            try {
                val mp = MediaPlayer(); mp.setDataSource(f.absolutePath); mp.prepare()
                mp.setOnCompletionListener { stopVoice() }
                mp.start(); player = mp; playing = id; State.fire("att:$id")
            } catch (e: Exception) { onError("couldn't play that voice message") }
        }
    }

    fun voicePosition(): Float { val p = player ?: return 0f; return try { p.currentPosition.toFloat() / p.duration.coerceAtLeast(1) } catch (e: Exception) { 0f } }

    fun stopVoice() {
        val id = playing; playing = null
        try { player?.stop() } catch (_: Exception) {}
        try { player?.release() } catch (_: Exception) {}
        player = null; if (id != null) State.fire("att:$id")
    }

    private fun b64(b: ByteArray) = Base64.encodeToString(b, Base64.NO_WRAP)
    private fun unb64(s: String) = Base64.decode(s, Base64.DEFAULT)
}

/** Lets another app on this phone read one unlocked file from turnip's cache, only when turnip grants it. */
class AttProvider : ContentProvider() {
    override fun onCreate() = true
    private fun fileFor(uri: Uri): File? {
        val ctx = context ?: return null
        val id = uri.pathSegments.firstOrNull() ?: return null
        if (id == "manual") {
            // bot manuals made on this phone
            val n = uri.pathSegments.getOrNull(1) ?: return null
            if (!Regex("^[a-z0-9._]{3,28}\\.pdf$").matches(n)) return null
            return File(ManualPdf.dir(ctx), n).takeIf { it.isFile }
        }
        if (!Regex("^[A-Za-z0-9_-]{6,20}$").matches(id)) return null
        return Att.cached(ctx, id)
    }
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
        if (mode != "r") throw SecurityException("read only")
        val f = fileFor(uri) ?: throw java.io.FileNotFoundException()
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
    }
    override fun getType(uri: Uri): String? = uri.pathSegments.firstOrNull()?.let { if (it == "manual") "application/pdf" else Att.known(it)?.mime }
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? {
        val f = fileFor(uri) ?: return null
        val c = android.database.MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE))
        c.addRow(arrayOf<Any>(uri.lastPathSegment ?: "file", f.length())); return c
    }
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0

    companion object {
        fun uri(ctx: Context, id: String, name: String): Uri = Uri.parse("content://${ctx.packageName}.files/$id/" + Uri.encode(name))
        fun manualUri(ctx: Context, file: String): Uri = Uri.parse("content://${ctx.packageName}.files/manual/" + Uri.encode(file))
    }
}
