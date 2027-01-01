package com.lattice.app

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/** The desk's `files` capability (lattice-phone-bridge docs/FILES-PROTOCOL.md): read only. */
class FileLink(private val send: suspend (Map<String, Any?>) -> Boolean) {
    data class Entry(val name: String, val dir: Boolean, val size: Long, val at: Long)

    class Failed(val code: String, message: String) : Exception(message)

    private val waiting = ConcurrentHashMap<Long, CompletableDeferred<Map<String, Any?>>>()
    private val ids = AtomicLong()

    /** A `filesr` frame. */
    fun onFrame(m: Map<String, Any?>) {
        val id = m["id"] as? Long ?: return
        waiting.remove(id)?.complete(m)
    }

    /** The link went: nobody is going to answer. */
    fun onDisconnected() {
        val all = waiting.keys.toList()
        for (id in all) waiting.remove(id)?.completeExceptionally(Failed("link", "The link to the desk dropped."))
    }

    /** [quiet]: the desk must refuse rather than raise the fingerprint prompt. */
    private suspend fun ask(op: String, vararg more: Pair<String, Any?>, quiet: Boolean = false): Map<String, Any?> {
        val id = ids.incrementAndGet()
        val reply = CompletableDeferred<Map<String, Any?>>()
        waiting[id] = reply
        try {
            if (!send(mapOf("t" to "files", "id" to id, "op" to op, "quiet" to quiet) + more)) throw Failed("link", "Not linked to the desk.")
            val m = withTimeoutOrNull(TIMEOUT_MS) { reply.await() } ?: throw Failed("time", "The desk did not answer.")
            if (m["ok"] != true) throw Failed(m["err"] as? String ?: "io", m["msg"] as? String ?: "The desk refused.")
            return m
        } finally {
            waiting.remove(id)
        }
    }

    suspend fun roots(): List<String> = (ask("roots")["roots"] as? List<*>).orEmpty().filterIsInstance<String>()

    /** The entries, and whether the desk had more than it sent. */
    suspend fun list(root: String, path: String): Pair<List<Entry>, Boolean> {
        val m = ask("list", "root" to root, "path" to path)
        return parseEntries(m["entries"]) to (m["more"] == true)
    }

    /** The whole file into [out], a piece per request. Over [limit] bytes it is refused. */
    suspend fun read(root: String, path: String, out: OutputStream, limit: Long = MAX_BYTES, quiet: Boolean = false) {
        var offset = 0L
        var size = -1L
        var at = -1L
        while (true) {
            val m = ask("read", "root" to root, "path" to path, "offset" to offset, quiet = quiet)
            val total = m["size"] as? Long ?: throw Failed("io", "The desk sent no size.")
            if (total > limit) throw Failed("big", "That file is too large to open here.")
            val changed = m["at"] as? Long ?: 0L
            if (size >= 0 && (total != size || changed != at)) throw Failed("changed", "The file changed while it was being read. Try again.")
            size = total
            at = changed
            val data = m["data"] as? ByteArray ?: throw Failed("io", "The desk sent no data.")
            // What arrives is capped, not only what was announced.
            if (offset + data.size > total) throw Failed("changed", "The file changed while it was being read. Try again.")
            out.write(data)
            offset += data.size
            if (m["eof"] == true) break
            if (data.isEmpty()) throw Failed("io", "The desk stopped sending.")
        }
        if (offset != size) throw Failed("changed", "The file changed while it was being read. Try again.")
    }

    companion object {
        const val CAP = "files"
        const val MAX_BYTES = 256L * 1024 * 1024
        /** The desk holds the first answer while the fingerprint is up (60 s there). */
        private const val TIMEOUT_MS = 75_000L

        fun parseEntries(raw: Any?): List<Entry> = (raw as? List<*>).orEmpty().mapNotNull {
            val m = it as? Map<*, *> ?: return@mapNotNull null
            // A name is one path step: anything else from the wire is dropped.
            val name = (m["name"] as? String)?.takeIf { n -> n.isNotEmpty() && n != "." && n != ".." && '/' !in n }
                ?: return@mapNotNull null
            Entry(name, m["dir"] == true, m["size"] as? Long ?: 0L, m["at"] as? Long ?: 0L)
        }
    }
}
