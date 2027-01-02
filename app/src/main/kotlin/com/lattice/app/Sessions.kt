package com.lattice.app

import com.lattice.app.SessProtocol.Broker
import com.lattice.app.SessProtocol.Err
import com.lattice.app.SessProtocol.Event
import com.lattice.app.SessProtocol.Item
import com.lattice.app.SessProtocol.Key
import com.lattice.app.SessProtocol.Reply
import com.lattice.app.SessProtocol.Session
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The phone's copy of the desk's Agent Sessions, fed by the `sess` frames
 * (SessProtocol). Pure JVM: the link hands it a send function on connect
 * ([onConnected]) and every `sessr` / `sesse` frame ([onFrame]); the clock is
 * injected so timeouts are testable ([tick]).
 *
 * Thread-safe: every entry point takes the store's lock; reply callbacks run
 * after it is released, on the caller's thread.
 */
class Sessions(
    private val clock: () -> Long = System::currentTimeMillis,
    private val timeoutMs: Long = TIMEOUT_MS,
) {
    companion object {
        const val TIMEOUT_MS = 15_000L
        const val RETRY_FIRST_MS = 3_000L
        const val RETRY_CAP_MS = 30_000L
        const val RETRY_MAX = 10
        private val GROUP = mapOf("needs-you" to 0, "writing" to 1, "starting" to 1, "ready" to 2)
    }

    // ---- observable state -------------------------------------------------------

    private val _brokers = MutableStateFlow<List<Broker>>(emptyList())
    val brokers: StateFlow<List<Broker>> = _brokers.asStateFlow()

    private val _voice = MutableStateFlow(false)
    /** The desk's voiced socket is connectable (dictation into a prompt, conversation). */
    val voice: StateFlow<Boolean> = _voice.asStateFlow()

    private val _connected = MutableStateFlow(false)
    val connected: StateFlow<Boolean> = _connected.asStateFlow()

    private val _pending = MutableStateFlow(0)
    /** Requests waiting for a reply; the link runs its timeout ticker only while this is > 0. */
    val pendingCount: StateFlow<Int> = _pending.asStateFlow()

    /** One transcript row as drawn: a single item, or a run of consecutive tool items folded into one. */
    sealed class Row {
        data class One(val seq: Long, val item: Item) : Row()
        data class ToolRun(val items: List<Pair<Long, Item>>) : Row() {
            /** The steps alone: [items] may hold the thoughts between them. */
            val steps: List<Pair<Long, Item>> get() = items.filter { it.second.kind == SessProtocol.Kind.Tool }
            val count: Int get() = steps.size
            val firstSeq: Long get() = items.first().first
        }
    }

    data class Transcript(
        /** (seq, item) oldest first, at most [SessProtocol.MAX_ITEMS]. */
        val items: List<Pair<Long, Item>> = emptyList(),
        /** Older items exist on the desk (`more` would return some). */
        val hasMore: Boolean = false,
        /** A `more` is in flight. */
        val loading: Boolean = false,
        /** The relay is sending this session's events to us right now. */
        val attached: Boolean = false,
        val state: String? = null,
        /** The broker's info map, merged across `info` events. */
        val info: Map<String, Any?> = emptyMap(),
        /** Why the relay last let go of it (`detached` event), if it did. */
        val detachedWhy: String? = null,
        /** agent-ask questions waiting for a Yes / Later, oldest first. */
        val asks: List<SessProtocol.Ask> = emptyList(),
    ) {
        /** The main conversation's rows ([Convo.rows]). */
        val rows: List<Row> get() = Convo.rows(items)
    }

    private val transcripts = HashMap<Key, MutableStateFlow<Transcript>>()

    fun transcript(k: Key): StateFlow<Transcript> = synchronized(this) { flow(k).asStateFlow() }

    // ---- private bookkeeping ----------------------------------------------------

    private class Pending(val deadline: Long, val cb: (Reply) -> Unit)

    private var send: ((Map<String, Any?>) -> Boolean)? = null
    private var nextId = 1L
    private val pending = LinkedHashMap<Long, Pending>()

    /** Sessions we want attached, least recently attached first (the LRU order of the cap). Survives a link drop. */
    private val wanted = LinkedHashSet<Key>()
    /** Highest item seq received per session: the `from` of a re-attach. */
    private val lastSeq = HashMap<Key, Long>()
    /** A seq that was replaced (same item id, new seq) → the seq its item lives under now. */
    private val alias = HashMap<Key, HashMap<Long, Long>>()

    private class Retry(var at: Long, var tries: Int)
    /** Sessions the relay detached because its broker went: re-attached by [retryDue]. */
    private val retry = HashMap<Key, Retry>()
    private val _retrying = MutableStateFlow(0)
    /** How many sessions wait for a re-attach; call [retryDue] about once a second while it is above 0. */
    val retrying: StateFlow<Int> = _retrying.asStateFlow()

    private val drafts = HashMap<Key, String>()
    private var lastPages: List<Key> = emptyList()

    private fun flow(k: Key) = transcripts.getOrPut(k) { MutableStateFlow(Transcript()) }
    private fun edit(k: Key, f: (Transcript) -> Transcript) { val fl = flow(k); fl.value = f(fl.value) }

    /** Another pairing: nothing read from the last desk stays. */
    fun forgetAll() = synchronized(this) {
        for ((_, fl) in transcripts) fl.value = Transcript()
        wanted.clear(); lastSeq.clear(); alias.clear(); drafts.clear(); lastPages = emptyList()
        retry.clear(); _retrying.value = 0
        _brokers.value = emptyList()
    }

    // ---- link lifecycle --------------------------------------------------------

    /**
     * The link is up with the `sess` cap. Ids restart at 1; every session that
     * was attached before the drop is re-attached from its last seq, and the
     * list is asked for.
     */
    fun onConnected(sender: (Map<String, Any?>) -> Boolean) {
        val fails: List<Pair<(Reply) -> Unit, Reply>>
        synchronized(this) {
            fails = failAllLocked()
            send = sender
            retry.clear(); _retrying.value = 0 // onConnected re-attaches every wanted one
            nextId = 1L
            _connected.value = true
        }
        fails.forEach { (cb, r) -> cb(r) }
        refresh()
        val keys = synchronized(this) { wanted.toList() }
        for (k in keys) sendAttach(k)
    }

    /** The link dropped: every pending request fails with [Err.Link]; attachments are remembered for [onConnected]. */
    fun onDisconnected() {
        val fails: List<Pair<(Reply) -> Unit, Reply>>
        synchronized(this) {
            send = null
            _connected.value = false
            fails = failAllLocked()
            for ((_, fl) in transcripts) fl.value = fl.value.copy(attached = false, loading = false)
        }
        fails.forEach { (cb, r) -> cb(r) }
    }

    private fun failAllLocked(): List<Pair<(Reply) -> Unit, Reply>> {
        val out = pending.map { (id, p) -> p.cb to Reply.local(id, Err.Link) }
        pending.clear()
        _pending.value = 0
        return out
    }

    /** Fail every request older than the timeout with [Err.Time]. Call it about once a second while [pendingCount] > 0. */
    fun tick() {
        val now = clock()
        val fails = synchronized(this) {
            val late = pending.filter { it.value.deadline <= now }
            late.keys.forEach { pending.remove(it) }
            _pending.value = pending.size
            late.map { (id, p) -> p.cb to Reply.local(id, Err.Time) }
        }
        fails.forEach { (cb, r) -> cb(r) }
    }

    /** Re-attach what the relay let go of for `broker`, 3 s, 6 s … 30 s apart, [RETRY_MAX] times. */
    fun retryDue() {
        val now = clock()
        val go = synchronized(this) {
            val due = retry.filter { it.value.at <= now }.keys.toList()
            for (k in due) {
                val r = retry[k]!!
                if (k !in wanted || r.tries >= RETRY_MAX) { retry.remove(k); continue }
                r.tries++
                r.at = now + minOf(RETRY_CAP_MS, RETRY_FIRST_MS shl r.tries)
            }
            _retrying.value = retry.size
            due.filter { it in retry }
        }
        go.forEach { sendAttach(it) }
    }

    /** Earliest deadline of a pending request, or null. */
    fun nextDeadline(): Long? = synchronized(this) { pending.values.minOfOrNull { it.deadline } }

    /**
     * Send one request built by [build] (which gets the id) and call [cb] with
     * its reply, or with a local failure: [Err.Link] when there is no link,
     * [Err.Time] after the timeout. Returns the id (0 when nothing was sent).
     */
    fun call(build: (Long) -> Map<String, Any?>, cb: (Reply) -> Unit = {}): Long {
        val (id, ok) = synchronized(this) {
            val s = send ?: return@synchronized 0L to false
            val id = nextId++
            pending[id] = Pending(clock() + timeoutMs, cb)
            _pending.value = pending.size
            id to s(build(id))
        }
        if (id == 0L) { cb(Reply.local(0, Err.Link)); return 0 }
        if (!ok) {
            val p = synchronized(this) { pending.remove(id).also { _pending.value = pending.size } }
            p?.cb?.invoke(Reply.local(id, Err.Link))
        }
        return id
    }

    /** A `sessr` or `sesse` frame from the link. Returns false for any other frame. */
    fun onFrame(m: Map<String, Any?>): Boolean {
        when (m["t"]) {
            "sessr" -> {
                val r = SessProtocol.parseReply(m) ?: return true
                val p = synchronized(this) { pending.remove(r.id).also { _pending.value = pending.size } }
                p?.cb?.invoke(r)
                return true
            }
            "sesse" -> {
                val ev = SessProtocol.parseEvent(m) ?: return true
                synchronized(this) { applyLocked(ev) }
                return true
            }
        }
        return false
    }

    // ---- events ---------------------------------------------------------------

    private fun applyLocked(ev: Event) {
        when (ev) {
            is Event.Sessions -> { _brokers.value = ev.brokers; _voice.value = ev.voice }
            is Event.State -> {
                edit(ev.key) { it.copy(state = ev.state) }
                _brokers.value = _brokers.value.map { br ->
                    if (br.b != ev.key.b) br
                    else br.copy(sessions = br.sessions.map { if (it.name == ev.key.s) it.copy(state = ev.state) else it })
                }
            }
            is Event.Info -> edit(ev.key) { it.copy(info = it.info + ev.info) }
            is Event.ItemEv -> {
                lastSeq[ev.key] = maxOf(lastSeq[ev.key] ?: 0L, ev.seq)
                edit(ev.key) { putItem(ev.key, it, ev.seq, ev.item) }
            }
            is Event.Delta -> edit(ev.key) { t ->
                val seq = resolve(ev.key, ev.seq)
                val i = t.items.indexOfFirst { it.first == seq }
                if (i < 0) putItem(ev.key, t, ev.seq, Item.provisional(ev.text))
                else t.copy(items = t.items.toMutableList().also { l -> l[i] = seq to l[i].second.withText(l[i].second.text + ev.text) })
            }
            is Event.Rewound -> edit(ev.key) { t ->
                val keep = ev.item
                t.copy(items = if (keep == null) emptyList() else t.items.filter { it.first <= keep })
            }
            is Event.Detached -> {
                // The relay lost its broker (a restart) and could not win it back:
                // stay wanted and try again, backing off (`retryDue`).
                if (ev.why == "broker" && ev.key in wanted) retry[ev.key] = Retry(clock() + RETRY_FIRST_MS, 0) else wanted.remove(ev.key)
                _retrying.value = retry.size
                edit(ev.key) { it.copy(attached = false, loading = false, detachedWhy = ev.why) }
            }
            is Event.AskEv -> edit(ev.key) { t ->
                t.copy(asks = (t.asks.filter { it.key != ev.ask.key } + ev.ask).sortedBy { it.at })
            }
            is Event.AskGone -> dropAskLocked(ev.key, ev.askKey)
            is Event.Unknown -> {}
        }
    }

    private fun dropAskLocked(k: Key, askKey: String) = edit(k) { t ->
        if (t.asks.none { it.key == askKey }) t else t.copy(asks = t.asks.filter { it.key != askKey })
    }

    private fun resolve(k: Key, seq: Long): Long {
        var s = seq
        val a = alias[k] ?: return s
        repeat(8) { s = a[s] ?: return s }
        return s
    }

    /** Insert or replace [item] at [seq] (also replacing an item with the same id), sorted by seq, capped. */
    private fun putItem(k: Key, t: Transcript, seq: Long, item: Item): Transcript {
        val list = t.items.toMutableList()
        val at = list.indexOfFirst { it.first == seq }
        if (at >= 0) {
            list[at] = seq to item
            return t.copy(items = list)
        }
        val id = item.id
        val same = if (id != null) list.indexOfFirst { it.second.id == id } else -1
        if (same >= 0) {
            // A replacement under a new seq keeps its place; deltas for either seq land on it.
            val old = list[same].first
            alias.getOrPut(k) { HashMap() }[old] = seq
            list[same] = seq to item
            return t.copy(items = list)
        }
        var i = list.size
        while (i > 0 && list[i - 1].first > seq) i--
        list.add(i, seq to item)
        var more = t.hasMore
        while (list.size > SessProtocol.MAX_ITEMS) { list.removeAt(0); more = true }
        return t.copy(items = list, hasMore = more)
    }

    // ---- verbs ----------------------------------------------------------------

    /** Ask for the broker list; the reply replaces [brokers] and [voice]. */
    fun refresh(cb: (Reply) -> Unit = {}) {
        call({ SessProtocol.list(it) }) { r ->
            if (r.ok) {
                val l = SessProtocol.parseList(r.raw)
                synchronized(this) { _brokers.value = l.brokers; _voice.value = l.voice }
            }
            cb(r)
        }
    }

    /**
     * Attach [k] (no-op when already attached). Past [SessProtocol.MAX_ATTACHED]
     * the least recently attached one is detached first.
     */
    fun attach(k: Key, cb: (Reply) -> Unit = {}) {
        val evict: List<Key> = synchronized(this) {
            if (k in wanted) { wanted.remove(k); wanted.add(k); return }
            val out = ArrayList<Key>()
            while (wanted.size >= SessProtocol.MAX_ATTACHED) wanted.first().also { wanted.remove(it); out.add(it) }
            wanted.add(k)
            out
        }
        for (e in evict) sendDetach(e)
        sendAttach(k, cb)
    }

    /** Keep exactly [keys] attached (the page on screen and its neighbours); at most [SessProtocol.MAX_ATTACHED] of them, first wins. */
    fun attachOnly(keys: List<Key>) {
        val want = keys.distinct().take(SessProtocol.MAX_ATTACHED)
        val drop = synchronized(this) { wanted.filter { it !in want } }
        drop.forEach { detach(it) }
        want.forEach { attach(it) }
    }

    fun detach(k: Key, cb: (Reply) -> Unit = {}) {
        val was = synchronized(this) { retry.remove(k); _retrying.value = retry.size; wanted.remove(k) }
        if (!was) return
        sendDetach(k, cb)
    }

    fun attached(): List<Key> = synchronized(this) { wanted.toList() }

    private fun sendDetach(k: Key, cb: (Reply) -> Unit = {}) {
        synchronized(this) { edit(k) { it.copy(attached = false, loading = false) } }
        call({ SessProtocol.detach(it, k) }, cb)
    }

    private fun sendAttach(k: Key, cb: (Reply) -> Unit = {}) {
        val from = synchronized(this) { lastSeq[k]?.takeIf { it > 0 && flow(k).value.items.isNotEmpty() } }
        call({ SessProtocol.attach(it, k, from) }) { r ->
            synchronized(this) {
                if (r.ok && k in wanted) {
                    retry.remove(k); _retrying.value = retry.size
                    val a = SessProtocol.parseAttach(r.raw)
                    edit(k) { t ->
                        val fresh = a.reset || from == null
                        if (a.reset) { lastSeq.remove(k); alias.remove(k) }
                        t.copy(
                            items = if (a.reset) emptyList() else t.items,
                            hasMore = if (fresh) a.more else t.hasMore,
                            attached = true, detachedWhy = null,
                            // The relay sends the pending set after this reply.
                            asks = emptyList(),
                        )
                    }
                } else if (!r.ok) {
                    // A refused attach is not retried on reconnect; a dropped link keeps it wanted.
                    if (r.err != Err.Link && !(k in retry && (r.err == Err.Broker || r.err == Err.Time))) { wanted.remove(k); retry.remove(k); _retrying.value = retry.size }
                }
            }
            cb(r)
        }
    }

    /** Fetch older items for [k] (no-op while loading or when there are none). */
    fun loadMore(k: Key, limit: Int = SessProtocol.LIMIT_DEFAULT, cb: (Reply) -> Unit = {}) {
        val before = synchronized(this) {
            val t = flow(k).value
            if (t.loading || !t.hasMore) return
            val b = t.items.firstOrNull()?.first ?: return
            edit(k) { it.copy(loading = true) }
            b
        }
        call({ SessProtocol.more(it, k, before, limit) }) { r ->
            synchronized(this) {
                edit(k) { t ->
                    if (!r.ok) return@edit t.copy(loading = false)
                    val m = SessProtocol.parseMore(r.raw)
                    val have = t.items.map { it.first }.toHashSet()
                    val lowest = t.items.firstOrNull()?.first ?: Long.MAX_VALUE
                    var older = m.items.filter { it.seq < lowest && it.seq !in have }.sortedBy { it.seq }.map { it.seq to it.item }
                    var more = m.more
                    val room = SessProtocol.MAX_ITEMS - t.items.size
                    if (older.size > room) { older = older.takeLast(room.coerceAtLeast(0)); more = true }
                    t.copy(items = older + t.items, hasMore = more, loading = false)
                }
            }
            cb(r)
        }
    }

    fun prompt(k: Key, text: String, images: List<String> = emptyList(), files: List<String> = emptyList(), cb: (Reply) -> Unit = {}) =
        call({ SessProtocol.prompt(it, k, text, images, files) }, cb)

    /** Upload a picture for a later [prompt]; the reply's `ref` goes in `images`. Over [SessProtocol.PUT_MAX] fails at once with [Err.Big]. */
    fun put(k: Key, name: String, mime: String, data: ByteArray, cb: (Reply, String?) -> Unit) {
        if (data.size > SessProtocol.PUT_MAX) { cb(Reply.local(0, Err.Big), null); return }
        call({ SessProtocol.put(it, k, name, mime, data) }) { r -> cb(r, if (r.ok) SessProtocol.parsePut(r.raw) else null) }
    }

    fun answer(k: Key, request: String, option: String, cb: (Reply) -> Unit = {}) =
        call({ SessProtocol.answer(it, k, request, option) }, cb)
    fun submit(k: Key, request: String, action: String, content: Map<String, Any?> = emptyMap(), cb: (Reply) -> Unit = {}) =
        call({ SessProtocol.submit(it, k, request, action, content) }, cb)
    /** Answer an agent-ask question `"yes"` or `"later"`; on success it leaves [Transcript.asks] at once. */
    fun answerAsk(k: Key, askKey: String, answer: String, cb: (Reply) -> Unit = {}) =
        call({ SessProtocol.answerAsk(it, k, askKey, answer) }) { r ->
            if (r.ok) synchronized(this) { dropAskLocked(k, askKey) }
            cb(r)
        }
    fun interrupt(k: Key, cb: (Reply) -> Unit = {}) = call({ SessProtocol.interrupt(it, k) }, cb)
    fun set(k: Key, key: String, value: String, cb: (Reply) -> Unit = {}) = call({ SessProtocol.set(it, k, key, value) }, cb)
    fun wake(k: Key, cb: (Reply) -> Unit = {}) = call({ SessProtocol.wake(it, k) }, cb)
    fun stop(k: Key, cb: (Reply) -> Unit = {}) = call({ SessProtocol.stop(it, k) }, cb)
    /** GATED on the desk: may wait for the phone-auth challenge (biometric) before replying. */
    fun end(k: Key, cb: (Reply) -> Unit = {}) = call({ SessProtocol.end(it, k) }, cb)
    /** GATED, as [end]. */
    fun forget(k: Key, cb: (Reply) -> Unit = {}) = call({ SessProtocol.forget(it, k) }, cb)
    /** GATED, as [end]. [cb] gets the new session's key on success. */
    fun new(repo: String, host: String, harness: String, model: String, text: String, cb: (Reply, Key?) -> Unit) =
        call({ SessProtocol.new(it, repo, host, harness, model, text) }) { r -> cb(r, if (r.ok) SessProtocol.parseNew(r.raw) else null) }
    fun pills(cb: (Reply, SessProtocol.Pills?) -> Unit) =
        call({ SessProtocol.pills(it) }) { r -> cb(r, if (r.ok) SessProtocol.parsePills(r.raw) else null) }
    fun body(k: Key, seq: Long, cb: (Reply, SessProtocol.BodyReply?) -> Unit) =
        call({ SessProtocol.body(it, k, seq) }) { r -> cb(r, if (r.ok) SessProtocol.parseBody(r.raw) else null) }
    fun image(k: Key, seq: Long, index: Int, edge: Int? = null, cb: (Reply, SessProtocol.ImageReply?) -> Unit) =
        call({ SessProtocol.image(it, k, seq, index, edge) }) { r -> cb(r, if (r.ok) SessProtocol.parseImage(r.raw) else null) }

    /** One piece of an original picture ([SessProtocol.CAP_PICTURE]). */
    fun picture(k: Key, seq: Long, index: Int, offset: Long, cb: (Reply, SessProtocol.PictureReply?) -> Unit) =
        call({ SessProtocol.picture(it, k, seq, index, offset) }) { r -> cb(r, if (r.ok) SessProtocol.parsePicture(r.raw) else null) }

    /** One piece of a file for a later [prompt]: the reply's `ref` goes in `files` once `got` is all of it. */
    fun file(k: Key, ref: String?, name: String, size: Long, offset: Long, data: ByteArray, cb: (Reply, String?, Long) -> Unit) =
        call({ SessProtocol.file(it, k, ref, name, size, offset, data) }) { r ->
            cb(r, if (r.ok) SessProtocol.parsePut(r.raw) else null, (r.raw["got"] as? Long) ?: 0L)
        }

    // ---- drafts ---------------------------------------------------------------

    fun draft(k: Key): String = synchronized(this) { drafts[k] ?: "" }
    fun setDraft(k: Key, text: String) = synchronized(this) { if (text.isEmpty()) drafts.remove(k) else drafts[k] = text }

    // ---- the pager ------------------------------------------------------------

    /** Every awake session, in pager order: needs-you, then writing/starting, then ready; newest `at` first; ties by name. */
    private fun sorted(): List<Session> =
        _brokers.value.flatMap { it.sessions }.filter { it.awake }.sortedWith(
            compareBy<Session> { GROUP[it.state] ?: 3 }.thenByDescending { it.at }.thenBy { it.name }.thenBy { it.b }
        )

    /**
     * The pages, one per awake session. While [frozen] (a page is on screen)
     * the order does not move: sessions that went to sleep or vanished are
     * removed, new ones append at the end in pager order.
     */
    fun pages(frozen: Boolean): List<Session> = synchronized(this) {
        val now = sorted()
        val out = if (!frozen) now else {
            val byKey = now.associateBy { it.key }
            val kept = lastPages.mapNotNull { byKey[it] }
            val keptKeys = kept.map { it.key }.toHashSet()
            kept + now.filter { it.key !in keptKeys }
        }
        lastPages = out.map { it.key }
        out
    }
}
