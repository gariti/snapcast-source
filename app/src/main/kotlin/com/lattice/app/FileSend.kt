package com.lattice.app

import java.io.InputStream
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * A picked file to the desk, as it is, in pieces (cap [SessProtocol.CAP_FILE]): one
 * [Sessions.file] at a time, each after the reply to the one before. Nothing is kept on the phone.
 */
object FileSend {
    sealed interface Out {
        /** All of it is there; [ref] goes in a message. */
        data class Sent(val ref: String) : Out
        data object Unreadable : Out
        data object Empty : Out
        data object Big : Out
        data class Failed(val reply: SessProtocol.Reply) : Out
    }

    /** [size] as the phone's file provider tells it, null when it does not: then the file is read to its end first. */
    suspend fun send(
        store: Sessions, k: SessProtocol.Key, name: String, size: Long?, open: () -> InputStream?,
        io: CoroutineDispatcher = Dispatchers.IO, progress: (Int) -> Unit = {},
    ): Out {
        val total = try {
            size?.takeIf { it > 0 } ?: withContext(io) { open()?.use { count(it) } } ?: return Out.Unreadable
        } catch (e: Exception) { return unreadable(e) }
        if (total == 0L) return Out.Empty
        if (total > SessProtocol.FILE_MAX) return Out.Big
        val stream = try { withContext(io) { open() } } catch (e: Exception) { return unreadable(e) } ?: return Out.Unreadable
        var ref: String? = null
        var at = 0L
        try {
            while (at < total) {
                val data = try { withContext(io) { piece(stream) } } catch (e: Exception) { return unreadable(e) }
                if (data.isEmpty()) return Out.Unreadable
                val done = CompletableDeferred<Triple<SessProtocol.Reply, String?, Long>>()
                store.file(k, ref, name, total, at, data) { r, rf, got -> done.complete(Triple(r, rf, got)) }
                val (r, rf, got) = done.await()
                if (!r.ok || rf == null) return Out.Failed(r)
                ref = rf
                at += data.size
                if (got != at) return Out.Unreadable
                progress((at * 100 / total).toInt())
            }
        } finally { runCatching { stream.close() } }
        return Out.Sent(ref!!)
    }

    /** A name short enough for a chip: its start, and its end with the type. */
    fun shortName(name: String, max: Int = 32): String =
        if (name.length <= max) name else name.take(max - 11).trimEnd() + "…" + name.takeLast(10)

    private fun unreadable(e: Exception): Out {
        if (e is kotlinx.coroutines.CancellationException) throw e
        return Out.Unreadable
    }

    /** Its length, read no further than one byte past what may go. */
    private fun count(s: InputStream): Long {
        val b = ByteArray(65_536)
        var n = 0L
        while (n <= SessProtocol.FILE_MAX) { val r = s.read(b); if (r < 0) break; n += r }
        return n
    }

    private fun piece(s: InputStream): ByteArray {
        val b = ByteArray(SessProtocol.PUT_MAX)
        var n = 0
        while (n < b.size) { val r = s.read(b, n, b.size - n); if (r < 0) break; n += r }
        return if (n == b.size) b else b.copyOf(n)
    }
}
