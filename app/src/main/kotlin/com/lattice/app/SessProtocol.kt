package com.lattice.app

/**
 * The `sess` capability's wire shapes, with no Android in it (unit-tested in
 * `SessProtocolTest` and `SessVectorsTest`). The contract is the bridge's
 * `docs/SESS-PROTOCOL.md`; the Item schema is acp-broker's SPEC.md §2.
 *
 * Three frame types ride the proto-2 link: `sess` (phone → desk, a request
 * with an `id`), `sessr` (the reply to exactly one `sess`) and `sesse` (an
 * event). Every builder here returns the CBOR map for one frame; every parser
 * takes the decoded map and never throws: unknown kinds, keys and events are
 * kept, not dropped.
 */
object SessProtocol {
    const val CAP = "sess"
    /** The desk answers `picture`: a session's picture whole, in pieces. Without it only previews exist. */
    const val CAP_PICTURE = "sess-pic"
    /** The desk answers `file`: a file of any type for a message, in pieces. Without it only pictures go. */
    const val CAP_FILE = "sess-file"
    /** Largest file the desk takes. */
    const val FILE_MAX = 40L * 1024 * 1024

    /** Largest `data` a `put` may carry. */
    const val PUT_MAX = 196_608
    /** The phone keeps at most this many items per session; the relay replays at most this many. */
    const val MAX_ITEMS = 600
    /** The relay keeps at most this many attachments per phone. */
    const val MAX_ATTACHED = 4
    const val LIMIT_DEFAULT = 60
    const val LIMIT_MAX = 200

    // ---- errors ---------------------------------------------------------------

    /** `err` of a failed `sessr`. [Link] and [Unknown] never come from the desk as such: [Link] is the phone's own (the link dropped), [Unknown] any code this app does not know. */
    enum class Err(val code: String) {
        Op("op"), Arg("arg"), Broker("broker"), Session("session"), Auth("auth"),
        Busy("busy"), Big("big"), Time("time"), Link("link"), Unknown("");

        companion object {
            fun of(code: String?): Err = entries.firstOrNull { it.code == code && it != Unknown } ?: Unknown
        }
    }

    // ---- models ---------------------------------------------------------------

    /** Session states that make a pager page; everything else (`stopped`, `ended`, `failed`) is asleep. */
    private val ASLEEP = setOf("stopped", "ended", "failed")
    fun awake(state: String): Boolean = state !in ASLEEP

    data class Usage(
        val cpuPct: Double, val memBytes: Long, val contextUsed: Long, val contextSize: Long,
        /** `usage.jobs`: the broker sends an array; a count is tolerated too. */
        val jobs: Int,
        val raw: Map<String, Any?>,
    )

    /** The broker's `list` object plus `at` (unix seconds of its last item), and the broker it came from in [b]. */
    data class Session(
        val b: String,
        val name: String,
        val title: String,
        val state: String,
        val harness: String,
        val model: String,
        val acpMode: String,
        val repo: String,
        val cwd: String,
        val usage: Usage?,
        val attached: Long,
        val asks: Long,
        val at: Long,
        val raw: Map<String, Any?>,
    ) {
        val key: Key get() = Key(b, name)
        val awake: Boolean get() = awake(state)
    }

    /** One session's address: broker (`""` = this desk) and name. */
    data class Key(val b: String, val s: String)

    data class Broker(val b: String, val host: String, val ok: Boolean, val err: String?, val sessions: List<Session>)

    enum class Kind(val wire: String) {
        User("user"), Agent("agent"), Thought("thought"), Tool("tool"), Plan("plan"),
        Question("question"), Form("form"), Subagent("subagent"), Brief("brief"), Job("job"),
        Notice("notice"), Unknown("");

        companion object {
            fun of(w: String?): Kind = entries.firstOrNull { it.wire == w && it != Unknown } ?: Unknown
        }
    }

    /**
     * A question the agent asked through `agent-ask` (or the broker's own ask):
     * "Restart Home Assistant…", answered Yes / Later. [yes] is the Yes
     * button's own label when the asker named one; [at] is unix seconds.
     */
    data class Ask(val key: String, val what: String, val why: String?, val title: String?, val yes: String?, val at: Double)

    fun parseAsk(v: Any?): Ask? {
        val m = strMap(v) ?: return null
        val key = (m["key"] as? String)?.takeIf { it.isNotEmpty() } ?: return null
        val what = (m["what"] as? String)?.takeIf { it.isNotEmpty() } ?: return null
        fun opt(k: String) = (m[k] as? String)?.takeIf { it.isNotBlank() }
        return Ask(key, what, opt("why"), opt("title"), opt("yes"), num(m["at"]) ?: 0.0)
    }

    data class QuestionOption(val id: String, val name: String, val kind: String)
    data class PlanEntry(val text: String, val status: String)
    data class FieldOption(val value: String, val label: String, val description: String?, val preview: String?)
    data class FormField(
        val key: String, val type: String, val title: String?, val description: String?, val required: Boolean,
        val options: List<FieldOption>, val otherKey: String?, val otherTitle: String?,
    )

    /**
     * One transcript item. Typed accessors for what the views draw; [raw] keeps
     * every member (unknown ones included) so nothing the broker adds is lost.
     */
    data class Item(val raw: Map<String, Any?>) {
        val id: String? get() = raw["id"] as? String
        val kindName: String get() = raw["kind"] as? String ?: ""
        val kind: Kind get() = Kind.of(raw["kind"] as? String)
        val text: String get() = raw["text"] as? String ?: ""
        val title: String get() = raw["title"] as? String ?: ""
        val status: String? get() = raw["status"] as? String
        val toolKind: String? get() = raw["toolKind"] as? String
        val done: Boolean get() = raw["done"] as? Boolean ?: false
        /** The relay cut a text member to 4096 bytes; `body` fetches it whole. */
        val cut: Boolean get() = raw["cut"] as? Boolean ?: false
        /** How many pictures the item carries (the relay replaces them by a count; `image` fetches one). */
        val images: Int get() = when (val v = raw["images"]) {
            is Long -> v.toInt(); is List<*> -> v.size; else -> 0
        }
        val parent: String? get() = raw["parent"] as? String
        val agent: String? get() = raw["agent"] as? String
        val answered: String? get() = raw["answered"] as? String
        val seconds: Double? get() = num(raw["seconds"])
        val count: Long? get() = raw["count"] as? Long
        val activity: String? get() = raw["activity"] as? String
        val exitCode: Long? get() = raw["exitCode"] as? Long
        val messageId: String? get() = raw["messageId"] as? String
        val toolCallId: String? get() = raw["toolCallId"] as? String
        val openUrl: String? get() = (raw["open"] as? Map<*, *>)?.get("url") as? String
        val openTitle: String? get() = (raw["open"] as? Map<*, *>)?.get("title") as? String
        val detail: List<Map<String, Any?>> get() = maps(raw["detail"])
        val values: Map<String, Any?>? get() = strMap(raw["values"])
        val options: List<QuestionOption> get() = maps(raw["options"]).map {
            QuestionOption(it["id"] as? String ?: "", it["name"] as? String ?: "", it["kind"] as? String ?: "")
        }
        /** Pictures to choose among (the broker's `pick`): option n is picture n, and the last is none of them. */
        val isPick: Boolean get() = kind == Kind.Question && images > 0 && options.size == images + 1 &&
            options.dropLast(1).all { it.kind == "picture" } && options.last().kind == "picture_none"
        val entries: List<PlanEntry> get() = maps(raw["entries"]).map {
            PlanEntry(it["text"] as? String ?: "", it["status"] as? String ?: "pending")
        }
        val fields: List<FormField> get() = maps(raw["fields"]).map { f ->
            FormField(
                key = f["key"] as? String ?: "",
                type = f["type"] as? String ?: "text",
                title = f["title"] as? String,
                description = f["description"] as? String,
                required = f["required"] as? Boolean ?: false,
                options = maps(f["options"]).map {
                    FieldOption(it["value"] as? String ?: "", it["label"] as? String ?: "", it["description"] as? String, it["preview"] as? String)
                },
                otherKey = f["otherKey"] as? String,
                otherTitle = f["otherTitle"] as? String,
            )
        }

        fun withText(t: String): Item = Item(raw + ("text" to t))

        companion object {
            /** An agent item the phone made up for a `delta` whose item it never saw. */
            fun provisional(text: String) = Item(mapOf("kind" to "agent", "text" to text, "done" to false, "provisional" to true))
        }
    }

    // ---- requests (phone → desk) ---------------------------------------------

    private fun req(id: Long, op: String, vararg kv: Pair<String, Any?>): Map<String, Any?> = buildMap {
        put("t", "sess"); put("id", id); put("op", op)
        for ((k, v) in kv) if (v != null) put(k, v)
    }

    private fun on(id: Long, op: String, k: Key, vararg kv: Pair<String, Any?>) =
        req(id, op, "b" to k.b, "s" to k.s, *kv)

    fun list(id: Long) = req(id, "list")
    fun pills(id: Long) = req(id, "pills")
    fun attach(id: Long, k: Key, from: Long? = null, limit: Int? = null) =
        on(id, "attach", k, "from" to from, "limit" to limit?.toLong())
    fun more(id: Long, k: Key, before: Long, limit: Int? = null) =
        on(id, "more", k, "before" to before, "limit" to limit?.toLong())
    fun detach(id: Long, k: Key) = on(id, "detach", k)
    fun prompt(id: Long, k: Key, text: String, images: List<String> = emptyList(), files: List<String> = emptyList()) =
        on(id, "prompt", k, "text" to text, "images" to images.takeIf { it.isNotEmpty() }, "files" to files.takeIf { it.isNotEmpty() })
    /** One piece of a file: the first has no [ref], the others the one it got. */
    fun file(id: Long, k: Key, ref: String?, name: String, size: Long, offset: Long, data: ByteArray) =
        on(id, "file", k, "ref" to ref, "name" to name, "size" to size, "offset" to offset, "data" to data)
    fun put(id: Long, k: Key, name: String, mime: String, data: ByteArray) =
        on(id, "put", k, "name" to name, "mime" to mime, "data" to data)
    fun answer(id: Long, k: Key, request: String, option: String) =
        on(id, "answer", k, "request" to request, "option" to option)
    fun submit(id: Long, k: Key, request: String, action: String, content: Map<String, Any?> = emptyMap()) =
        on(id, "submit", k, "request" to request, "action" to action, "content" to content)
    fun interrupt(id: Long, k: Key) = on(id, "interrupt", k)
    fun set(id: Long, k: Key, key: String, value: String) = on(id, "set", k, "key" to key, "value" to value)
    fun wake(id: Long, k: Key) = on(id, "wake", k)
    fun stop(id: Long, k: Key) = on(id, "stop", k)
    fun end(id: Long, k: Key) = on(id, "end", k)
    fun forget(id: Long, k: Key) = on(id, "forget", k)
    fun new(id: Long, repo: String, host: String, harness: String, model: String, text: String) =
        req(id, "new", "repo" to repo, "host" to host, "harness" to harness, "model" to model, "text" to text)
    /** Answer an agent-ask question; [answer] is `"yes"` or `"later"`, nothing else. */
    fun answerAsk(id: Long, k: Key, key: String, answer: String): Map<String, Any?> {
        require(answer == "yes" || answer == "later") { "answer is yes or later" }
        return on(id, "answerAsk", k, "key" to key, "answer" to answer)
    }
    fun body(id: Long, k: Key, item: Long) = on(id, "body", k, "item" to item)
    /** A preview; [edge] = its longest side in px (a desk without `sess-pic` ignores it and sends 512). */
    fun image(id: Long, k: Key, item: Long, index: Int, edge: Int? = null) =
        on(id, "image", k, "item" to item, "index" to index.toLong(), "edge" to edge?.toLong())
    /** One piece of the original, from byte [offset]. Named by item and place, never by a path. */
    fun picture(id: Long, k: Key, item: Long, index: Int, offset: Long) =
        on(id, "picture", k, "item" to item, "index" to index.toLong(), "offset" to offset)

    // ---- replies (sessr) ------------------------------------------------------

    data class Reply(val id: Long, val ok: Boolean, val err: Err?, val errCode: String?, val msg: String?, val raw: Map<String, Any?>) {
        companion object {
            /** A failure the phone decides itself (the link dropped, a timeout, a too-big put). */
            fun local(id: Long, err: Err, msg: String? = null) =
                Reply(id, false, err, err.code, msg, mapOf("t" to "sessr", "id" to id, "ok" to false, "err" to err.code))
        }
    }

    fun parseReply(m: Map<String, Any?>): Reply? {
        if (m["t"] != "sessr") return null
        val id = m["id"] as? Long ?: return null
        val ok = m["ok"] as? Boolean ?: false
        val code = m["err"] as? String
        return Reply(id, ok, if (ok) null else Err.of(code), code, m["msg"] as? String, m)
    }

    data class ListReply(val brokers: List<Broker>, val voice: Boolean)
    data class Host(val id: String, val label: String, val ok: Boolean)
    data class Harness(val id: String, val models: List<String>, val model: String)
    data class Pills(val repos: List<String>, val hosts: List<Host>, val harnesses: List<Harness>, val last: Map<String, String>)
    data class AttachReply(val seq: Long, val first: Long, val more: Boolean, val reset: Boolean)
    data class SeqItem(val seq: Long, val item: Item)
    data class MoreReply(val items: List<SeqItem>, val more: Boolean)
    data class BodyReply(val item: Item, val cut: Boolean)
    data class ImageReply(val mime: String, val data: ByteArray)
    /** [size] = the whole file; [mime] only with the first piece. */
    data class PictureReply(val size: Long, val offset: Long, val eof: Boolean, val mime: String?, val data: ByteArray)

    fun parseList(m: Map<String, Any?>) = ListReply(parseBrokers(m["brokers"]), m["voice"] as? Boolean ?: false)

    fun parsePills(m: Map<String, Any?>) = Pills(
        repos = (m["repos"] as? List<*>)?.filterIsInstance<String>() ?: emptyList(),
        hosts = maps(m["hosts"]).map { Host(it["id"] as? String ?: "", it["label"] as? String ?: "", it["ok"] as? Boolean ?: false) },
        harnesses = maps(m["harnesses"]).map {
            Harness(it["id"] as? String ?: "", (it["models"] as? List<*>)?.filterIsInstance<String>() ?: emptyList(), it["model"] as? String ?: "")
        },
        last = (strMap(m["last"]) ?: emptyMap()).mapNotNull { (k, v) -> (v as? String)?.let { k to it } }.toMap(),
    )

    fun parseAttach(m: Map<String, Any?>) = AttachReply(
        seq = m["seq"] as? Long ?: 0L, first = m["first"] as? Long ?: 0L,
        more = m["more"] as? Boolean ?: false, reset = m["reset"] as? Boolean ?: false,
    )

    fun parseMore(m: Map<String, Any?>) = MoreReply(
        items = maps(m["items"]).mapNotNull { e ->
            val seq = e["seq"] as? Long ?: return@mapNotNull null
            val item = strMap(e["item"]) ?: return@mapNotNull null
            SeqItem(seq, Item(item))
        },
        more = m["more"] as? Boolean ?: false,
    )

    fun parsePut(m: Map<String, Any?>): String? = m["ref"] as? String
    fun parseNew(m: Map<String, Any?>): Key? {
        val b = m["b"] as? String ?: return null
        val s = m["s"] as? String ?: return null
        return Key(b, s)
    }
    fun parseBody(m: Map<String, Any?>): BodyReply? = strMap(m["item"])?.let { BodyReply(Item(it), m["cut"] as? Boolean ?: false) }
    fun parseImage(m: Map<String, Any?>): ImageReply? = (m["data"] as? ByteArray)?.let { ImageReply(m["mime"] as? String ?: "image/jpeg", it) }

    fun parsePicture(m: Map<String, Any?>): PictureReply? = (m["data"] as? ByteArray)?.let {
        PictureReply(m["size"] as? Long ?: 0L, m["offset"] as? Long ?: 0L, m["eof"] as? Boolean ?: true, m["mime"] as? String, it)
    }

    fun parseBrokers(v: Any?): List<Broker> = maps(v).map { br ->
        val b = br["b"] as? String ?: ""
        Broker(
            b = b,
            host = br["host"] as? String ?: b,
            ok = br["ok"] as? Boolean ?: false,
            err = br["err"] as? String,
            sessions = maps(br["sessions"]).map { parseSession(b, it) },
        )
    }

    fun parseSession(b: String, s: Map<String, Any?>): Session {
        val u = strMap(s["usage"])
        return Session(
            b = b,
            name = s["session"] as? String ?: "",
            title = s["title"] as? String ?: "",
            state = s["state"] as? String ?: "",
            harness = s["harness"] as? String ?: "",
            model = s["model"] as? String ?: "",
            acpMode = s["acpMode"] as? String ?: s["mode"] as? String ?: "",
            repo = s["repo"] as? String ?: "",
            cwd = s["cwd"] as? String ?: "",
            usage = u?.let {
                Usage(
                    cpuPct = num(it["cpuPct"]) ?: 0.0,
                    memBytes = it["memBytes"] as? Long ?: 0L,
                    contextUsed = it["contextUsed"] as? Long ?: 0L,
                    contextSize = it["contextSize"] as? Long ?: 0L,
                    jobs = when (val j = it["jobs"]) { is List<*> -> j.size; is Long -> j.toInt(); else -> 0 },
                    raw = it,
                )
            },
            attached = s["attached"] as? Long ?: 0L,
            asks = when (val a = s["asks"]) { is Long -> a; is List<*> -> a.size.toLong(); else -> 0L },
            at = s["at"] as? Long ?: 0L,
            raw = s,
        )
    }

    // ---- events (sesse) -------------------------------------------------------

    sealed class Event {
        data class Sessions(val brokers: List<Broker>, val voice: Boolean) : Event()
        data class State(val key: Key, val state: String) : Event()
        data class Info(val key: Key, val info: Map<String, Any?>) : Event()
        data class ItemEv(val key: Key, val seq: Long, val fresh: Boolean, val item: Item) : Event()
        data class Delta(val key: Key, val seq: Long, val text: String) : Event()
        /** Drop every item after [item] (a seq); all of them when null. */
        data class Rewound(val key: Key, val item: Long?) : Event()
        data class Detached(val key: Key, val why: String) : Event()
        /** An agent-ask question is waiting (sent again on every attach; keyed by [Ask.key]). */
        data class AskEv(val key: Key, val ask: Ask) : Event()
        /** That question was answered, withdrawn, or its asker died. */
        data class AskGone(val key: Key, val askKey: String, val why: String) : Event()
        data class Unknown(val ev: String, val raw: Map<String, Any?>) : Event()
    }

    fun parseEvent(m: Map<String, Any?>): Event? {
        if (m["t"] != "sesse") return null
        val ev = m["ev"] as? String ?: return null
        val key = Key(m["b"] as? String ?: "", m["s"] as? String ?: "")
        return when (ev) {
            "sessions" -> Event.Sessions(parseBrokers(m["brokers"]), m["voice"] as? Boolean ?: false)
            "state" -> Event.State(key, m["state"] as? String ?: "")
            "info" -> Event.Info(key, strMap(m["info"]) ?: emptyMap())
            "item" -> {
                val seq = m["seq"] as? Long ?: return Event.Unknown(ev, m)
                val item = strMap(m["item"]) ?: return Event.Unknown(ev, m)
                Event.ItemEv(key, seq, m["fresh"] as? Boolean ?: false, Item(item))
            }
            "delta" -> {
                val seq = m["seq"] as? Long ?: return Event.Unknown(ev, m)
                Event.Delta(key, seq, m["text"] as? String ?: "")
            }
            "rewound" -> Event.Rewound(key, m["item"] as? Long)
            "detached" -> Event.Detached(key, m["why"] as? String ?: "")
            "ask" -> parseAsk(m["ask"])?.let { Event.AskEv(key, it) } ?: Event.Unknown(ev, m)
            "askGone" -> (m["key"] as? String)?.let { Event.AskGone(key, it, m["why"] as? String ?: "") } ?: Event.Unknown(ev, m)
            else -> Event.Unknown(ev, m)
        }
    }

    // ---- helpers --------------------------------------------------------------

    private fun num(v: Any?): Double? = when (v) { is Long -> v.toDouble(); is Double -> v; is Int -> v.toDouble(); else -> null }

    @Suppress("UNCHECKED_CAST")
    private fun strMap(v: Any?): Map<String, Any?>? = v as? Map<String, Any?>

    @Suppress("UNCHECKED_CAST")
    private fun maps(v: Any?): List<Map<String, Any?>> = (v as? List<*>)?.mapNotNull { it as? Map<String, Any?> } ?: emptyList()
}
