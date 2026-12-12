package com.lattice.app.todo

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalDate
import java.util.UUID

/**
 * The user's todo list on the phone: the last copy home-services sent, the
 * queue of changes made here, and the todos finished here that keep their
 * place until the next refresh. ONE store; the widget and the Todo page both
 * read [state] and write through [add] / [done] / [undo] (W2, T7).
 *
 * Persisted in one file (`files/todo.json`) so the widget draws from it after
 * the process is gone. Nothing polls: a refresh happens when the app opens,
 * after each change, every 15 min while a widget is placed ([TodoWork]), and
 * when the network comes back after a failure.
 */
object TodoStore {
    private const val TAG = "TodoStore"

    /**
     * The notes API on home-services, behind `tailscale serve` (NOTES.md): the
     * phone is on the tailnet as the user and Tailscale adds the identity, so
     * nothing here carries a credential.
     */
    const val BASE = "https://home-services.tailb7f992.ts.net:8443"

    /** How far back the done fold reaches (T5: today, then this week). */
    private const val DONE_DAYS = 7

    data class Snapshot(
        val open: List<Todo> = emptyList(),
        val done: List<Todo> = emptyList(),
        val ops: List<Op> = emptyList(),
        val struck: List<Struck> = emptyList(),
        /** When home-services last answered a refresh (ms), 0 = never. */
        val fetchedAt: Long = 0,
        /** Whether the last attempt reached it; null = not tried since start. */
        val online: Boolean? = null,
    ) {
        val loaded: Boolean get() = fetchedAt > 0
        fun rows(today: LocalDate): List<Row> = TodoQueue.view(open, done, ops, struck, today)
        fun doneRows(): List<Todo> = TodoQueue.doneView(done, ops)
        /** "offline · N waiting": the queue is not empty, or the last refresh failed. */
        val offline: Boolean get() = online == false
    }

    private val _state = MutableStateFlow(Snapshot())
    val state: StateFlow<Snapshot> = _state

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private val syncing = Mutex()
    @Volatile private var inFlight: Op? = null
    @Volatile private var loaded = false
    private var appCtx: Context? = null

    /** Called whenever the snapshot changes: the widget redraws. */
    @Volatile var onChange: ((Context) -> Unit)? = null

    fun init(context: Context) {
        val app = context.applicationContext
        appCtx = app
        if (loaded) return
        synchronized(lock) {
            if (loaded) return
            loaded = true
            runCatching { read(file(app)) }
                .onSuccess { _state.value = it }
                .onFailure { if (file(app).exists()) Log.w(TAG, "cache unreadable: ${it.message}") }
        }
    }

    private fun file(ctx: Context) = File(ctx.filesDir, "todo.json")

    private fun read(f: File): Snapshot {
        val o = JSONObject(f.readText())
        val ops = o.optJSONArray("ops")?.let { a ->
            (0 until a.length()).mapNotNull { a.optJSONObject(it) }.mapNotNull { j ->
                val k = runCatching { Op.Kind.valueOf(j.optString("kind")) }.getOrNull() ?: return@mapNotNull null
                Op(k, j.optString("id"), j.optString("text"), j.optString("priority"))
            }
        }.orEmpty()
        val struck = o.optJSONArray("struck")?.let { a ->
            (0 until a.length()).mapNotNull { a.optJSONObject(it) }.mapNotNull { j ->
                Struck(j.optInt("index"), Todo.of(j.optJSONObject("todo") ?: return@mapNotNull null))
            }
        }.orEmpty()
        return Snapshot(
            open = TodoJson.todos(o.optJSONArray("open")),
            done = TodoJson.todos(o.optJSONArray("done")),
            ops = ops, struck = struck,
            fetchedAt = o.optLong("fetchedAt", 0),
        )
    }

    private fun write(ctx: Context, s: Snapshot) {
        val o = JSONObject()
            .put("open", TodoJson.todos(s.open)).put("done", TodoJson.todos(s.done))
            .put("ops", JSONArray().also { a -> s.ops.forEach { a.put(JSONObject().put("kind", it.kind.name).put("id", it.id).put("text", it.text).put("priority", it.priority)) } })
            .put("struck", JSONArray().also { a -> s.struck.forEach { a.put(JSONObject().put("index", it.index).put("todo", it.todo.toJson())) } })
            .put("fetchedAt", s.fetchedAt)
        val f = file(ctx)
        val tmp = File(f.parentFile, "todo.json.tmp")
        runCatching { tmp.writeText(o.toString()); if (!tmp.renameTo(f)) throw IOException("rename failed") }
            .onFailure { Log.w(TAG, "could not save the todo cache: ${it.message}") }
    }

    /** Change the snapshot, save it, redraw the widget. */
    private fun update(fn: (Snapshot) -> Snapshot) {
        val ctx = appCtx
        val s = synchronized(lock) {
            val n = fn(_state.value)
            if (n == _state.value) return
            _state.value = n
            if (ctx != null) write(ctx, n)
            n
        }
        if (ctx != null) onChange?.invoke(ctx)
        Log.d(TAG, "open=${s.open.size} done=${s.done.size} waiting=${s.ops.size} struck=${s.struck.size}")
    }

    // ── changes ─────────────────────────────────────────────────────────────

    /** Add a todo ([text] as typed: `due:mon` becomes the date here, as notes.py stores ISO only). */
    fun add(text: String, priority: String = ""): String? {
        val t = TodoText.normalize(text, LocalDate.now())
        if (t.isBlank()) return null
        Log.i(TAG, "add (${t.length} chars, priority '${priority}')")
        val op = Op(Op.Kind.Add, TodoQueue.LOCAL + UUID.randomUUID().toString().take(8), t, priority.take(1).uppercase())
        update { it.copy(ops = TodoQueue.enqueue(it.ops, op, inFlight)) }
        syncSoon(clearStruck = false)
        return op.id
    }

    /** Mark done: the row stays where it is, struck, until the next refresh (W1, T3). */
    fun done(id: String) {
        Log.i(TAG, "done $id")
        update { s ->
            val rows = s.rows(LocalDate.now())
            val i = rows.indexOfFirst { it.todo.id == id }
            val struck = if (i >= 0) s.struck.filter { it.todo.id != id } + Struck(i, rows[i].todo.copy(done = true)) else s.struck
            s.copy(ops = TodoQueue.enqueue(s.ops, Op(Op.Kind.Done, id), inFlight), struck = struck)
        }
        syncSoon(clearStruck = false)
    }

    /** Take a done back: the same circle (T3), or a row in the done fold (T5). */
    fun undo(id: String) {
        Log.i(TAG, "undo $id")
        update { s -> s.copy(ops = TodoQueue.enqueue(s.ops, Op(Op.Kind.Undo, id), inFlight)) }
        syncSoon(clearStruck = false)
    }

    /** Leaving the page: the todos finished there move to the done fold. */
    fun clearStruck() = update { s ->
        // A struck todo whose undo is still queued is open again: keep its place until that is sent.
        s.copy(struck = s.struck.filter { st -> s.ops.any { it.id == st.todo.id } })
    }

    // ── sync ────────────────────────────────────────────────────────────────

    fun syncSoon(clearStruck: Boolean) {
        scope.launch { sync(clearStruck) }
    }

    /**
     * Send the queue in order, then fetch the list. [clearStruck] = this is a
     * refresh the user would call one (app open, the 15-min one, pull down),
     * so struck rows move to the done fold; a refresh right after a change
     * keeps them in place. True when home-services answered.
     *
     * Always on IO: the Todo page calls this from a LaunchedEffect and from
     * pull-to-refresh (the Main dispatcher), and HttpURLConnection there
     * throws NetworkOnMainThreadException, so the page said "offline" on
     * every open until the worker caught up (2.2.0 on the Pixel, 2026-12-12).
     */
    suspend fun sync(clearStruck: Boolean): Boolean = withContext(Dispatchers.IO) { syncLocked(clearStruck) }

    private suspend fun syncLocked(clearStruck: Boolean): Boolean = syncing.withLock {
        val ctx = appCtx ?: return false
        while (true) {
            val op = synchronized(lock) { _state.value.ops.firstOrNull() }?.also { inFlight = it } ?: break
            val out = send(op)
            inFlight = null
            if (out == TodoQueue.Outcome.Offline) {
                update { it.copy(online = false) }
                TodoWork.whenOnline(ctx)
                return false
            }
            Log.i(TAG, "sent ${op.kind} ${op.id}: ${if (out is TodoQueue.Outcome.Ok) "ok" else "refused, dropped"}")
            val real = (out as? TodoQueue.Outcome.Ok)?.todo?.id?.takeIf { op.kind == Op.Kind.Add }
            update { s ->
                s.copy(
                    ops = TodoQueue.step(s.ops, op, out) ?: s.ops,
                    struck = if (real == null) s.struck else s.struck.map { if (it.todo.id == op.id) it.copy(todo = it.todo.copy(id = real)) else it },
                )
            }
        }
        val listing = runCatching { fetch() }.getOrElse { e ->
            Log.i(TAG, "refresh failed: ${e.message}")
            update { it.copy(online = false) }
            TodoWork.whenOnline(ctx)
            return false
        }
        update { s ->
            s.copy(
                open = listing.open, done = listing.done, fetchedAt = System.currentTimeMillis(), online = true,
                struck = if (clearStruck) s.struck.filter { st -> s.ops.any { it.id == st.todo.id } } else s.struck,
            )
        }
        true
    }

    // ── HTTP ────────────────────────────────────────────────────────────────

    private class Reply(val code: Int, val body: String)

    private fun http(method: String, path: String, body: String? = null): Reply {
        val c = URL(BASE + path).openConnection() as HttpURLConnection
        try {
            c.requestMethod = method
            c.connectTimeout = 8_000
            c.readTimeout = 10_000
            c.setRequestProperty("Accept", "application/json")
            if (body != null) {
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.outputStream.use { it.write(body.toByteArray()) }
            }
            val code = c.responseCode
            val text = (if (code >= 400) c.errorStream else c.inputStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            return Reply(code, text)
        } finally {
            c.disconnect()
        }
    }

    private fun fetch(): TodoJson.Listing {
        val r = http("GET", "/api/todos?done=$DONE_DAYS")
        if (r.code != 200) throw IOException("GET /api/todos: ${r.code} ${TodoJson.error(r.body) ?: ""}")
        return TodoJson.listing(r.body)
    }

    private fun send(op: Op): TodoQueue.Outcome = try {
        val r = when (op.kind) {
            Op.Kind.Add -> http("POST", "/api/todos", TodoJson.addBody(op.text, op.priority))
            Op.Kind.Done -> http("POST", "/api/todos/${op.id}/done", "{}")
            Op.Kind.Undo -> http("POST", "/api/todos/${op.id}/undo", "{}")
        }
        when (r.code) {
            in 200..299 -> TodoQueue.Outcome.Ok(runCatching { TodoJson.one(r.body) }.getOrNull())
            in 400..499 -> { Log.w(TAG, "${op.kind} ${op.id} refused: ${r.code} ${TodoJson.error(r.body)}"); TodoQueue.Outcome.Refused }
            else -> TodoQueue.Outcome.Offline
        }
    } catch (e: IOException) {
        Log.i(TAG, "${op.kind} ${op.id} not sent: ${e.message}")
        TodoQueue.Outcome.Offline
    }
}
