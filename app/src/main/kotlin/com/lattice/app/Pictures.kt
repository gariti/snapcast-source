package com.lattice.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.util.Log
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.lattice.app.Convo.Pic
import com.lattice.app.SessProtocol.Err
import com.lattice.app.SessProtocol.Key
import com.lattice.app.SessProtocol.Reply
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.coroutines.resume

/**
 * A session's pictures on this phone. The conversation draws PREVIEWS (`image`,
 * a JPEG the desk scales; kept in memory). Full screen, Download, Share and
 * Wallpaper use the ORIGINAL (`picture`, the file as the agent made it, in
 * pieces), kept in the app's private cache, at most [DISK_MAX] bytes.
 *
 * Both belong to the desk they came from: everything is dropped as soon as the
 * phone's pairing is another one ([check]).
 */
object Pictures {
    private const val TAG = "Pictures"
    private const val DIR = "pictures"
    private const val DISK_MAX = 64L * 1024 * 1024
    private const val FILE_MAX = 48L * 1024 * 1024
    /** The longest side a preview is asked at: a message's width on a phone. */
    const val EDGE = 1080

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    /** The link carries the conversation too: two previews at a time, one original. */
    private val previewSlots = Semaphore(2)
    private val originalSlot = Semaphore(1)

    private val previews = object : LruCache<String, ImageBitmap>((Runtime.getRuntime().maxMemory() / 6 / 1024).toInt()) {
        override fun sizeOf(key: String, value: ImageBitmap) = value.width * value.height * 4 / 1024 + 1
    }
    /** width / height of every picture seen, so a row keeps its height while its preview is fetched again. */
    private val shapes = HashMap<String, Float>()

    sealed class Original {
        data object Idle : Original()
        /** [got] of [size] bytes so far; [size] 0 = not said yet. */
        data class Loading(val got: Long, val size: Long) : Original()
        data class Ready(val file: File, val mime: String, val w: Int, val h: Int) : Original()
        data class Failed(val why: Why) : Original()
    }

    /** [Desk]: this desk cannot send originals yet. [Link]: not linked, or no answer. [Gone]: the desk has it no more. [Unreadable]: not a picture this phone opens. */
    enum class Why { Desk, Link, Gone, Unreadable }

    private val originals = HashMap<String, MutableStateFlow<Original>>()

    // ---- whose pictures -----------------------------------------------------

    @Volatile private var owner: String? = null

    /** Drops everything kept from another pairing. Call it on every use, and when the pairing changes. */
    fun check(ctx: Context): File {
        val prefs = Prefs.of(ctx)
        val now = sha(prefs.getString(Prefs.KEY_PSK, "").orEmpty() + "|" + (DevicePairing.get(ctx)?.hk ?: "")).take(24)
        val root = File(ctx.cacheDir, DIR)
        val dir = File(root, now)
        var changed = false
        synchronized(this) {
            if (owner != now) {
                changed = owner != null
                owner = now
                previews.evictAll()
                shapes.clear()
                originals.clear()
                root.listFiles()?.filter { it.name != now }?.forEach { it.deleteRecursively() }
            }
        }
        if (changed) { PictureView.close(); Link.sessions.forgetAll() }
        dir.mkdirs()
        return dir
    }

    private fun name(k: Key, p: Pic) = "${k.b}|${k.s}|${p.key}"
    private fun sha(s: String) = MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    // ---- previews --------------------------------------------------------------

    fun cached(k: Key, p: Pic): ImageBitmap? = synchronized(this) { previews.get(name(k, p)) }
    fun shape(k: Key, p: Pic): Float? = synchronized(this) { shapes[name(k, p)] }

    /** The preview, from memory or the desk; null when it could not be had. */
    suspend fun preview(ctx: Context, k: Key, p: Pic): ImageBitmap? {
        withContext(Dispatchers.IO) { check(ctx) }
        cached(k, p)?.let { return it }
        val mine = owner
        return previewSlots.withPermit {
            cached(k, p)?.let { return@withPermit it }
            val seq = seq(k, p) ?: return@withPermit null
            val data = suspendCancellableCoroutine<ByteArray?> { c ->
                Link.sessions.image(k, seq, p.index, EDGE) { r, i ->
                    if (!r.ok) Log.w(TAG, "preview ${p.key}: ${r.errCode} ${r.msg ?: ""}")
                    if (c.isActive) c.resume(i?.data)
                }
            } ?: return@withPermit null
            val bmp = withContext(Dispatchers.Default) {
                runCatching { BitmapFactory.decodeByteArray(data, 0, data.size) }.getOrNull()?.asImageBitmap()
            } ?: return@withPermit null
            synchronized(this) {
                if (owner == mine) {
                    previews.put(name(k, p), bmp)
                    shapes[name(k, p)] = bmp.width.toFloat() / bmp.height
                }
            }
            bmp
        }
    }

    private fun seq(k: Key, p: Pic): Long? = Convo.seqOf(Link.sessions.transcript(k).value.items, p.id)

    // ---- originals -------------------------------------------------------------

    fun original(k: Key, p: Pic): StateFlow<Original> = flow(name(k, p))
    private fun flow(n: String) = synchronized(this) { originals.getOrPut(n) { MutableStateFlow(Original.Idle) } }

    /** How long to wait before each new try (ms); then it stays failed until something changes. */
    val AGAIN = longArrayOf(2_000, 4_000, 8_000, 16_000, 30_000)

    /** Fetch the original unless it is here or on its way. */
    fun fetch(ctx: Context, k: Key, p: Pic): Job {
        val app = ctx.applicationContext
        return scope.launch {
            val dir = check(app)
            val st = flow(name(k, p))
            synchronized(st) {
                val v = st.value
                if (v is Original.Loading || (v is Original.Ready && v.file.exists())) return@launch
                st.value = Original.Loading(0, 0)
            }
            st.value = runCatching { load(dir, k, p, st) }.getOrElse { e ->
                Log.w(TAG, "original ${p.key}: $e")
                Original.Failed(Why.Link)
            }
        }
    }

    /** Fetch it and wait for how that ended. */
    suspend fun await(ctx: Context, k: Key, p: Pic): Original {
        fetch(ctx, k, p).join()
        // Another caller's fetch may still be running: its end is ours.
        val end = original(k, p).first { it !is Original.Loading }
        return if (end is Original.Idle) Original.Failed(Why.Link) else end
    }

    private suspend fun load(root: File, k: Key, p: Pic, st: MutableStateFlow<Original>): Original {
        val dir = File(root, sha(name(k, p)).take(32))
        dir.listFiles()?.firstOrNull { !it.name.endsWith(".part") }?.let { f ->
            f.setLastModified(System.currentTimeMillis()); dir.setLastModified(System.currentTimeMillis())
            return opened(f)
        }
        if (!Link.sessions.connected.value) return Original.Failed(Why.Link)
        if (!Link.wholePictures()) return Original.Failed(Why.Desk)
        // After a drop the conversation is asked for again first: until then the desk refuses its pictures.
        withTimeoutOrNull(10_000) { Link.sessions.transcript(k).first { it.attached } } ?: return Original.Failed(Why.Link)
        dir.mkdirs()
        val part = File(dir, "download.part")
        try { return pieces(root, dir, part, k, p, st) } finally { part.delete() }   // gone already when it became the picture
    }

    private suspend fun pieces(root: File, dir: File, part: File, k: Key, p: Pic, st: MutableStateFlow<Original>): Original {
        originalSlot.withPermit {
            var at = 0L
            var refused = 0
            var size = 0L   // what the first piece said; the rest must keep to it
            part.outputStream().use { out ->
                while (true) {
                    // Asked anew each time: an item that was replaced lives under another seq.
                    val seq = seq(k, p) ?: return Original.Failed(Why.Gone)
                    val (r, piece) = suspendCancellableCoroutine<Pair<Reply, SessProtocol.PictureReply?>> { c ->
                        Link.sessions.picture(k, seq, p.index, at) { r, x -> if (c.isActive) c.resume(r to x) }
                    }
                    if (piece == null) {
                        if (r.err == Err.Arg && refused++ < 3) { delay(700); continue }   // it may still be replaying
                        Log.w(TAG, "original ${p.key} at $at: ${r.errCode} ${r.msg ?: ""}")
                        return Original.Failed(when (r.err) { Err.Link, Err.Time, Err.Broker -> Why.Link; Err.Op -> Why.Desk; else -> Why.Gone })
                    }
                    if (at == 0L) size = piece.size
                    if (piece.offset != at || piece.size != size || size !in 1..FILE_MAX || at + piece.data.size > size) return Original.Failed(Why.Unreadable)
                    out.write(piece.data)
                    at += piece.data.size
                    st.value = Original.Loading(at, piece.size)
                    if (piece.eof) break
                    if (piece.data.isEmpty()) return Original.Failed(Why.Gone)
                }
            }
        }
        val ext = when (bounds(part)?.outMimeType) {
            "image/png" -> "png"; "image/jpeg" -> "jpg"; "image/webp" -> "webp"; "image/gif" -> "gif"
            "image/heif", "image/heic" -> "heic"; "image/avif" -> "avif"; "image/bmp", "image/x-ms-bmp" -> "bmp"
            else -> { part.delete(); return Original.Failed(Why.Unreadable) }
        }
        val whenMade = Date(p.at.takeIf { it > 0 } ?: System.currentTimeMillis())
        val file = File(dir, "lattice-${SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(whenMade)}-${p.index + 1}.$ext")
        if (!part.renameTo(file)) return Original.Failed(Why.Unreadable)
        trim(root, keep = dir)
        return opened(file)
    }

    private fun bounds(f: File): BitmapFactory.Options? =
        BitmapFactory.Options().apply { inJustDecodeBounds = true }.also { BitmapFactory.decodeFile(f.path, it) }.takeIf { it.outWidth > 0 && it.outHeight > 0 }

    /** What the FILE says it is; the desk's word for it is not used. */
    private fun opened(f: File): Original {
        val b = bounds(f)
        if (b == null) { f.delete(); return Original.Failed(Why.Unreadable) }
        return Original.Ready(f, b.outMimeType ?: "image/*", b.outWidth, b.outHeight)
    }

    private fun trim(root: File, keep: File) {
        val dirs = root.listFiles()?.sortedByDescending { it.lastModified() } ?: return
        var sum = 0L
        for (d in dirs) {
            sum += d.listFiles()?.sumOf { it.length() } ?: 0L
            if (sum > DISK_MAX && d != keep) d.deleteRecursively()
        }
    }

    /** The original as pixels, shrunk only past what a phone can draw ([PictureMath.decodeScale]). Upright as its file says. */
    suspend fun decode(f: File): Bitmap? = withContext(Dispatchers.IO) {
        try {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(f)) { d, info, _ ->
                d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val k = PictureMath.decodeScale(info.size.width, info.size.height)
                if (k < 1f) d.setTargetSize((info.size.width * k).toInt().coerceAtLeast(1), (info.size.height * k).toInt().coerceAtLeast(1))
            }
        } catch (e: Exception) { Log.w(TAG, "decode: $e"); null } catch (e: OutOfMemoryError) { Log.w(TAG, "decode: $e"); null }
    }
}
