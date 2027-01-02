package com.lattice.app

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * The desktop as the app sees it — the proto-2 session channel decoded into
 * state the screens draw, plus the verbs they call. The screen mirror and
 * window thumbnails are gone (2.0.0); the window list, keys, pointer,
 * terminal, dictation, sessions and the live theme remain.
 *
 * Attached to the live [ControlChannelClient] by MediaSessionBeaconService;
 * everything here survives the client reconnecting (the desk snapshot is
 * re-pushed by the bridge on every link).
 */
object Link {
    private const val TAG = "Link"

    data class Output(val name: String, val x: Int, val y: Int, val w: Int, val h: Int, val scale: Double)
    data class Workspace(
        val id: Long, val idx: Long, val name: String, val output: String,
        val active: Boolean, val focused: Boolean, val activeWindow: Long?,
    )
    data class Win(
        val id: Long, val title: String, val app: String, val workspace: Long?, val output: String,
        val focused: Boolean, val floating: Boolean, val visible: Boolean,
        /** Output-relative logical px of the window, null while scrolled out of view. */
        val rect: FloatArray?,
        /** The window's tag (an Agent Session window's session name); empty from older desktops. */
        val tag: String = "",
    )
    data class Desk(
        val outputs: List<Output> = emptyList(),
        val workspaces: List<Workspace> = emptyList(),
        val windows: List<Win> = emptyList(),
    ) {
        val focused: Win? get() = windows.firstOrNull { it.focused }
        fun windowsOn(ws: Long) = windows.filter { it.workspace == ws }
    }

    sealed class DictState {
        data object Idle : DictState()
        data object Listening : DictState()
        data object Transcribing : DictState()
        data class Done(val text: String) : DictState()
        data class Failed(val reason: String) : DictState()
    }

    private val _client = MutableStateFlow<ControlChannelClient?>(null)
    val client: StateFlow<ControlChannelClient?> = _client.asStateFlow()

    private val _desk = MutableStateFlow(Desk())
    val desk: StateFlow<Desk> = _desk.asStateFlow()

    private val _dict = MutableStateFlow<DictState>(DictState.Idle)
    val dict: StateFlow<DictState> = _dict.asStateFlow()

    private val _listening = MutableStateFlow(false)
    /** Desktop audio is being streamed to this phone. */
    val listening: StateFlow<Boolean> = _listening.asStateFlow()

    /**
     * The agent terminal being read, parsed and ready to draw. Null whenever
     * terminal mode is off or the bridge has not sent a screen yet.
     */
    private val _term = MutableStateFlow<Vt.Screen?>(null)
    val term: StateFlow<Vt.Screen?> = _term.asStateFlow()

    /** Why the bridge refused or dropped the terminal, when it did. */
    private val _termError = MutableStateFlow<String?>(null)
    val termError: StateFlow<String?> = _termError.asStateFlow()

    /** Raw PCM frames for ListenService; DROP_OLDEST keeps latency bounded. */
    val pcm = MutableSharedFlow<ByteArray>(extraBufferCapacity = 64, onBufferOverflow = kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST)

    /** Replies to actions, keyed by the request number the caller chose. */
    val actionReplies = MutableSharedFlow<Pair<Long, String?>>(extraBufferCapacity = 32, onBufferOverflow = kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST)

    /** Agent Sessions over this link (cap `sess`): the store the session pages draw. */
    val sessions = Sessions()

    private val _sessAvailable = MutableStateFlow(false)
    /** The desk offered `sess` on this link (it does only over the tailnet) and its bridge is up. */
    val sessAvailable: StateFlow<Boolean> = _sessAvailable.asStateFlow()

    /** The desk can send a session's pictures whole (cap `sess-pic`), not only previews. */
    fun wholePictures(): Boolean =
        (_client.value?.state?.value as? ControlChannelClient.LinkState.Connected)?.caps?.contains(SessProtocol.CAP_PICTURE) == true

    /** The desk takes files of any type with a message (cap `sess-file`), not only pictures. */
    fun takesFiles(): Boolean =
        (_client.value?.state?.value as? ControlChannelClient.LinkState.Connected)?.caps?.contains(SessProtocol.CAP_FILE) == true

    /** The desk's shared folders (cap `files`). */
    val files = FileLink { msg -> _client.value?.send(msg) == true }
    private val _filesAvailable = MutableStateFlow(false)
    /** The desk offered `files` (only to this phone's own key over the tailnet) and its bridge is up. */
    val filesAvailable: StateFlow<Boolean> = _filesAvailable.asStateFlow()

    private var collector: Job? = null
    private var sessJob: Job? = null
    @Volatile private var termSession: String? = null
    /** Wall-clock ms of the last screen; 0 when none since the open was asked for. */
    @Volatile var lastTermAt: Long = 0L
        private set
    @Volatile var termAskedAt: Long = 0L
        private set
    private var actionSeq = 0L

    fun attach(client: ControlChannelClient, scope: CoroutineScope) {
        collector?.cancel()
        _client.value = client
        collector = scope.launch(Dispatchers.Default) {
            client.messages.collect { msg -> dispatch(msg) }
        }
        attachSess(client, scope)
    }

    /**
     * Drive [sessions] from the link: connect it (with an in-order sender)
     * while `sess` is negotiated and the bridge is up, drop it otherwise, and
     * run its timeout ticker only while a request is pending.
     */
    private fun attachSess(client: ControlChannelClient, scope: CoroutineScope) {
        sessJob?.cancel()
        sessJob = scope.launch(Dispatchers.Default) {
            launch {
                combine(client.state, client.bridgeUp) { st, up ->
                    st is ControlChannelClient.LinkState.Connected && st.proto >= 3 && up && FileLink.CAP in st.caps
                }.distinctUntilChanged().collect { on ->
                    _filesAvailable.value = on
                    if (!on) files.onDisconnected()
                }
            }
            launch {
                combine(client.state, client.bridgeUp) { st, up ->
                    st is ControlChannelClient.LinkState.Connected && st.proto >= 2 && up && SessProtocol.CAP in st.caps
                }.distinctUntilChanged().collectLatest { on ->
                    _sessAvailable.value = on
                    if (!on) { sessions.onDisconnected(); return@collectLatest }
                    // One writer, so a prompt never overtakes the attach before it.
                    val out = Channel<Map<String, Any?>>(Channel.UNLIMITED)
                    sessions.onConnected { msg -> out.trySend(msg).isSuccess }
                    try {
                        for (msg in out) if (!client.send(msg)) Log.w(TAG, "sess: send failed (${msg["op"]})")
                    } finally {
                        out.close()
                    }
                }
            }
            launch {
                // A session the relay let go of for `broker` is asked for again.
                sessions.retrying.collectLatest { n ->
                    while (n > 0) { delay(1000L); sessions.retryDue() }
                }
            }
            launch {
                sessions.pendingCount.collectLatest { n ->
                    while (n > 0) {
                        val next = sessions.nextDeadline() ?: break
                        delay((next - System.currentTimeMillis()).coerceIn(50L, Sessions.TIMEOUT_MS))
                        sessions.tick()
                    }
                }
            }
        }
    }

    fun detach() {
        collector?.cancel()
        collector = null
        sessJob?.cancel()
        sessJob = null
        _sessAvailable.value = false
        sessions.onDisconnected()
        _filesAvailable.value = false
        files.onDisconnected()
        _client.value = null
        _term.value = null
        termSession = null
        _listening.value = false
        _dict.value = DictState.Idle
    }

    private fun dispatch(msg: Map<String, Any?>) {
        when (msg["t"]) {
            "sessr", "sesse" -> sessions.onFrame(msg)
            "filesr" -> files.onFrame(msg)
            "desk" -> parseDesk(msg)?.let { _desk.value = it }
            // The desk's live theme (THEME-PROTOCOL.md): colours, faces, the kit's ratios.
            "theme" -> com.lattice.app.lx.ThemeStore.onFrame(msg)
            "actr" -> {
                val n = msg["n"] as? Long ?: 0L
                val ok = msg["ok"] as? Boolean ?: false
                val err = msg["err"] as? String
                if (!ok) Log.w(TAG, "action #$n failed: $err")
                actionReplies.tryEmit(n to (if (ok) null else (err ?: "failed")))
            }
            "dictr" -> {
                val text = msg["text"] as? String ?: ""
                _dict.value = when (msg["state"]) {
                    "listening" -> DictState.Listening
                    "transcribing" -> DictState.Transcribing
                    "done" -> DictState.Done(text)
                    "failed" -> DictState.Failed(text.ifBlank { "failed" })
                    else -> DictState.Idle
                }
            }
            "pcm" -> (msg["d"] as? ByteArray)?.let { pcm.tryEmit(it) }
            "listen" -> {
                _listening.value = msg["on"] as? Boolean ?: false
                (msg["err"] as? String)?.let { Log.w(TAG, "listen: $it") }
            }
            "termo" -> {
                val session = msg["session"] as? String ?: return
                // A screen from a terminal we already closed (or moved off)
                // must not resurrect a stale one.
                if (session != termSession) return
                val d = msg["d"] as? ByteArray ?: return
                fun n(k: String, dflt: Int) = (msg[k] as? Long)?.toInt() ?: dflt
                val rows = n("rows", 24).coerceIn(1, 200)
                lastTermAt = System.currentTimeMillis()
                _termError.value = null
                _term.value = Vt.Screen(
                    session = session,
                    cols = n("cols", 80).coerceIn(1, 500),
                    rows = rows,
                    cx = n("cx", -1), cy = n("cy", -1),
                    off = n("off", 0), hist = n("hist", 0),
                    title = msg["title"] as? String ?: "",
                    lines = Vt.parse(d, rows),
                )
            }
            "term" -> {
                val err = (msg["err"] as? String)?.takeIf { it.isNotBlank() }
                if (msg["op"] == "closed") {
                    termSession = null
                    _term.value = null
                }
                _termError.value = err
                if (err != null) Log.w(TAG, "terminal: $err")
            }
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun parseDesk(m: Map<String, Any?>): Desk? {
        fun num(v: Any?): Double = when (v) {
            is Long -> v.toDouble(); is Double -> v; is Int -> v.toDouble(); else -> 0.0
        }
        val outputs = (m["outputs"] as? List<Map<String, Any?>>)?.map {
            Output(
                it["name"] as? String ?: "", num(it["x"]).toInt(), num(it["y"]).toInt(),
                num(it["w"]).toInt(), num(it["h"]).toInt(), num(it["scale"]).takeIf { s -> s > 0 } ?: 1.0,
            )
        } ?: return null
        val workspaces = (m["workspaces"] as? List<Map<String, Any?>>)?.map {
            Workspace(
                it["id"] as? Long ?: 0L, it["idx"] as? Long ?: 0L, it["name"] as? String ?: "",
                it["output"] as? String ?: "", it["active"] as? Boolean ?: false,
                it["focused"] as? Boolean ?: false, it["win"] as? Long,
            )
        } ?: emptyList()
        val windows = (m["windows"] as? List<Map<String, Any?>>)?.map {
            val r = (it["rect"] as? List<Any?>)?.map { v -> num(v).toFloat() }
            Win(
                it["id"] as? Long ?: 0L, it["title"] as? String ?: "", it["app"] as? String ?: "",
                it["ws"] as? Long, it["output"] as? String ?: "",
                it["focused"] as? Boolean ?: false, it["floating"] as? Boolean ?: false,
                it["visible"] as? Boolean ?: true,
                if (r != null && r.size == 4) r.toFloatArray() else null,
                it["tag"] as? String ?: "",
            )
        } ?: emptyList()
        return Desk(outputs, workspaces, windows)
    }

    // ---- verbs ----------------------------------------------------------------

    val ready: Boolean get() = _client.value?.sessionReady == true

    /** Run a compositor action. The argument is the niri_ipc `Action` JSON. */
    fun act(action: JSONObject): Long {
        val n = ++actionSeq
        _client.value?.post(mapOf("t" to "act", "n" to n, "a" to action.toString()))
        return n
    }

    fun act(name: String, vararg fields: Pair<String, Any?>): Long =
        act(JSONObject().put(name, JSONObject().apply { for ((k, v) in fields) put(k, v) }))

    fun requestDesk() { _client.value?.post(mapOf("t" to "desk")) }

    /**
     * Read a dispatched agent's tmux session. The phone finds the name in the
     * focused window's app-id (`tmux-attach-<session>`), but the bridge checks
     * it against the windows the desktop actually has before opening anything —
     * keys into the wrong agent's session submit a prompt it then acts on.
     */
    fun term(session: String, hz: Int = 6) {
        if (session == termSession) return
        Log.i(TAG, "term(open $session)")
        termSession = session
        lastTermAt = 0L
        termAskedAt = System.currentTimeMillis()
        _term.value = null
        _termError.value = null
        _client.value?.post(mapOf("t" to "term", "op" to "open", "session" to session, "hz" to hz))
    }

    /** Ask again for the terminal we already believe is open (the watchdog). */
    fun termReopen(hz: Int = 6) {
        val s = termSession ?: return
        termAskedAt = System.currentTimeMillis()
        _client.value?.post(mapOf("t" to "term", "op" to "open", "session" to s, "hz" to hz))
    }

    fun termClose() {
        if (termSession == null) return
        Log.i(TAG, "term(close)")
        termSession = null
        _term.value = null
        _client.value?.post(mapOf("t" to "term", "op" to "close"))
    }

    /** Show the screen `off` lines above the live tail; 0 follows it again. */
    fun termScroll(off: Int) {
        if (termSession == null) return
        _client.value?.post(mapOf("t" to "term", "op" to "scroll", "off" to off.coerceAtLeast(0)))
    }

    /** Raw bytes into the pane — printable text and control bytes alike. */
    fun termInput(bytes: ByteArray) {
        if (bytes.isEmpty() || termSession == null) return
        _client.value?.post(mapOf("t" to "termi", "d" to bytes))
    }

    fun termInput(text: String) = termInput(text.toByteArray())

    fun pointerRel(dx: Float, dy: Float) {
        _client.value?.post(mapOf("t" to "ptr", "op" to "rel", "dx" to dx.toDouble(), "dy" to dy.toDouble()))
    }
    fun button(name: String, down: Boolean) {
        _client.value?.post(mapOf("t" to "ptr", "op" to "btn", "btn" to name, "down" to down))
    }
    fun click(name: String = "left") { button(name, true); button(name, false) }
    fun scroll(dx: Float, dy: Float) {
        _client.value?.post(mapOf("t" to "ptr", "op" to "scroll", "dx" to dx.toDouble(), "dy" to dy.toDouble()))
    }
    fun typeText(text: String) {
        if (text.isNotEmpty()) _client.value?.post(mapOf("t" to "key", "text" to text))
    }
    /** A named key or chord in lattice's send-key spelling: "Return", "ctrl+c", "super+Tab". */
    fun key(chord: String) { _client.value?.post(mapOf("t" to "key", "key" to chord)) }

    /**
     * [to] = `"sess"` (start only, cap `sess`): the transcript comes back in
     * `dictr` for a session's prompt and nothing is typed into the desktop.
     */
    fun dict(op: String, to: String? = null) {
        if (op == "start") _dict.value = DictState.Listening
        _client.value?.post(if (to == null) mapOf("t" to "dict", "op" to op) else mapOf("t" to "dict", "op" to op, "to" to to))
    }
    fun dictAudio(pcm: ByteArray) { _client.value?.post(mapOf("t" to "dicta", "d" to pcm)) }
    fun clearDict() { _dict.value = DictState.Idle }

    fun listen(on: Boolean) { _client.value?.post(mapOf("t" to "listen", "on" to on)) }

    fun audioRoute(out: String, name: String, battery: Int?) {
        _client.value?.post(
            if (battery == null) mapOf("t" to "audio", "out" to out, "name" to name)
            else mapOf("t" to "audio", "out" to out, "name" to name, "battery" to battery)
        )
    }
}
