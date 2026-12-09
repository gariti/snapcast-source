package com.lattice.app

/**
 * Conversation mode's wire logic, with no Android in it (unit-tested in
 * `ConvProtocolTest`). [Conversation] does the audio, the Wi-Fi lock and the
 * service; this decides what a frame means and what to send.
 *
 * Wire (PHONE-LINK.md, conversation mode):
 * - phone → desktop `{t:"conv", op:"start", session?}` (push-to-talk down),
 *   then `dicta` frames, then `{t:"conv", op:"stop"|"cancel"}`; `op:"hush"`
 *   stops the desktop speaking.
 * - desktop → phone `{t:"say", op:"begin"|"end", id}` around `{t:"saya", id, d}`
 *   (s16le 24 kHz mono), and `{t:"conv", op:"state", state, text?}`.
 * - Hands-free (cap `conv-hf`): `{t:"conv", op:"start", mode:"handsfree",
 *   session?}`, then `dicta` for as long as it is on, then `{op:"end"}`. The
 *   desktop sends `{op:"barge"}` (the user talked over the reply: stop playing
 *   it, send nothing back) and `{op:"ended", reason}` (the conversation is
 *   over on the desktop: close the mic, let the goodbye play out).
 * - Started from the desk (cap `conv-invite`): desktop → phone `{t:"conv",
 *   op:"invite", mode:"handsfree"|"ptt", b, s}`; the phone answers `{t:"conv",
 *   op:"invite", state:"waiting"|"started"|"refused", b, s, reason?}` and, on
 *   started, sends its usual `conv start` naming `b`/`s`. `{op:"ended",
 *   reason:"desk"}` also withdraws an invite not yet answered.
 */
object ConvProtocol {
    const val CAP = "conv"
    /** The desktop speaks hands-free conversation (`mode:"handsfree"`, `end`, `barge`, `ended`). */
    const val CAP_HF = "conv-hf"
    /** The desk may start a conversation here (`conv invite`; the app advertises it, the desk checks it). */
    const val CAP_INVITE = "conv-invite"
    /** The Agent Session Card App's app id; its window's `tag` is the session name. */
    const val AGENT_SESSION_APP = "agent-session"

    /**
     * The low-latency Wi-Fi lock lets go on its own after this long with no
     * conv frame in either direction (a take, a state, the reply's audio), as
     * well as on idle / error / unlink. A constant for now; VOICE.md lists it
     * as a future knob.
     */
    const val WIFI_QUIET_MS = 120_000L

    /** How long the Wi-Fi lock may still be held, given the last conv frame; ≤ 0 = release now. */
    fun wifiQuietLeft(lastFrameMs: Long, nowMs: Long, quietMs: Long = WIFI_QUIET_MS): Long =
        lastFrameMs + quietMs - nowMs

    /** Why the control is (not) there. */
    enum class Gate { Ready, NotLinked, DesktopTooOld }

    /**
     * Conversation needs a proto-2 link, the desktop's user-session bridge,
     * and a desktop that says it speaks `conv`. An old desktop never gets a
     * `conv` frame: every sender checks this first.
     */
    fun gate(connected: Boolean, proto: Long, bridgeUp: Boolean, caps: Set<String>): Gate = when {
        !connected || proto < 2 || !bridgeUp -> Gate.NotLinked
        CAP !in caps -> Gate.DesktopTooOld
        else -> Gate.Ready
    }

    /**
     * Hands-free is offered only on top of a ready conversation gate AND a
     * desktop that advertises [CAP_HF]; otherwise the app is push-to-talk only
     * and never sends `mode:"handsfree"` or `end`.
     */
    fun handsFreeAvailable(gate: Gate, caps: Set<String>): Boolean = gate == Gate.Ready && CAP_HF in caps

    /**
     * The session hint: the focused window's tag when it is an Agent Session
     * window. Only a hint; the desktop validates it and falls back to its own
     * focused session.
     */
    fun sessionHint(windows: List<Link.Win>): String? {
        val f = windows.firstOrNull { it.focused } ?: return null
        if (!f.app.startsWith(AGENT_SESSION_APP)) return null
        return f.tag.takeIf { it.isNotBlank() }
    }

    /**
     * [b] / [s] name an Agent Session outright (cap `sess`, SESS-PROTOCOL.md
     * § Conversation and dictation); the desk then ignores the focus hint.
     */
    fun startFrame(session: String?, handsFree: Boolean = false, b: String? = null, s: String? = null): Map<String, Any?> = buildMap {
        put("t", "conv")
        put("op", "start")
        if (handsFree) put("mode", "handsfree")
        if (session != null) put("session", session)
        if (s != null) { put("b", b ?: ""); put("s", s) }
    }

    /** Hands-free off: the button, the tile, the notification's Stop, the switch. */
    fun endFrame(): Map<String, Any?> = opFrame("end")

    fun opFrame(op: String): Map<String, Any?> = mapOf("t" to "conv", "op" to op)

    fun audioFrame(pcm: ByteArray): Map<String, Any?> = mapOf("t" to "dicta", "d" to pcm)

    // ---- started from the desk (cap `conv-invite`) ------------------------------

    /** The desk asks this phone to listen and speak for session [b]/[s]. */
    data class Invite(val handsFree: Boolean, val b: String, val s: String) {
        val key: SessProtocol.Key get() = SessProtocol.Key(b, s)
        val mode: String get() = if (handsFree) "handsfree" else "ptt"
    }

    /** `{t:"conv", op:"invite", mode, b, s}` → the invite, or null if it is not a well-formed one. */
    fun parseInvite(msg: Map<String, Any?>): Invite? {
        if (msg["t"] != "conv" || msg["op"] != "invite" || msg.containsKey("state")) return null
        val hf = when (msg["mode"]) { "handsfree" -> true; "ptt" -> false; else -> return null }
        val b = msg["b"] as? String ?: ""
        val s = (msg["s"] as? String)?.takeIf { it.isNotBlank() && it.length <= 128 } ?: return null
        if (b.length > 64) return null
        return Invite(hf, b, s)
    }

    /** What the phone does with an invite. */
    sealed class InviteDecision {
        /** Start now (the app is in front): answer `started`. */
        data object Start : InviteDecision()
        /** It is already this conversation: answer `started`, change nothing. */
        data object AlreadyOn : InviteDecision()
        /** Show the heads-up with Start: answer `waiting`. */
        data object Ask : InviteDecision()
        /** Answer `refused` with [reason]. */
        data class Refuse(val reason: String) : InviteDecision()
    }

    /**
     * Android 14 will not start a microphone foreground service from the
     * background, so an invite starts at once only with the app in front
     * ([foreground]); otherwise the user's tap on the heads-up's Start (an
     * activity: the app in front again) does it. A conversation already on
     * with the same session and mode is the invite's answer already; one with
     * another session asks (Start moves it).
     */
    fun decideInvite(
        inv: Invite, gate: Gate, hfAvailable: Boolean, micAllowed: Boolean, dictating: Boolean,
        foreground: Boolean, active: Boolean, activeHandsFree: Boolean, activeTarget: SessProtocol.Key?,
    ): InviteDecision = when {
        gate != Gate.Ready -> InviteDecision.Refuse("not linked")
        inv.handsFree && !hfAvailable -> InviteDecision.Refuse("hands-free is not available")
        !micAllowed -> InviteDecision.Refuse("no microphone permission")
        dictating -> InviteDecision.Refuse("dictation is using the microphone")
        active && activeTarget == inv.key && activeHandsFree == inv.handsFree -> InviteDecision.AlreadyOn
        foreground && !active -> InviteDecision.Start
        else -> InviteDecision.Ask
    }

    /** The phone's answer to [inv]. */
    fun inviteAnswer(inv: Invite, state: String, reason: String? = null): Map<String, Any?> = buildMap {
        put("t", "conv")
        put("op", "invite")
        put("state", state)
        put("b", inv.b)
        put("s", inv.s)
        if (!reason.isNullOrBlank()) put("reason", reason)
    }

    /** What the desktop says the conversation is doing. */
    sealed class State {
        data object Idle : State()
        data object Listening : State()
        /** [text] is the transcript of the take being answered. */
        data class Thinking(val text: String) : State()
        data object Speaking : State()
        data class Error(val text: String) : State()
    }

    /** What one incoming frame asks the phone to do. */
    sealed class Event {
        data class StateChanged(val state: State) : Event()
        data class Begin(val id: Long) : Event()
        data class Audio(val id: Long, val pcm: ByteArray) : Event()
        data class End(val id: Long) : Event()
        /** The user talked over the reply (hands-free): stop playing it now, send nothing. */
        data object Barge : Event()
        /** The hands-free conversation is over on the desktop: close the mic, keep playing. */
        data class Ended(val reason: String) : Event()
    }

    fun parseState(msg: Map<String, Any?>): State? {
        if (msg["t"] != "conv" || msg["op"] != "state") return null
        val text = (msg["text"] as? String).orEmpty()
        return when (msg["state"]) {
            "listening" -> State.Listening
            "thinking" -> State.Thinking(text)
            "speaking" -> State.Speaking
            "error" -> State.Error(text.ifBlank { "error" })
            else -> State.Idle
        }
    }

    /**
     * Which utterance is playing. Saya frames play only for the id whose
     * `begin` was seen and not hushed; everything else is dropped.
     *
     * After [hush], begins are dropped until the desktop reports a state
     * other than speaking: a `begin` already in flight when the hush left
     * belongs to the turn the user talked over.
     */
    class Utterances {
        var current: Long? = null
            private set
        private var hushed = false

        /** Returns the events [msg] produces (empty for frames that are not ours or are dropped). */
        fun handle(msg: Map<String, Any?>): List<Event> {
            when (msg["t"]) {
                "conv" -> {
                    when (msg["op"]) {
                        "barge" -> { barge(); return listOf(Event.Barge) }
                        "ended" -> return listOf(Event.Ended((msg["reason"] as? String)?.takeIf { it.isNotBlank() } ?: "user"))
                    }
                    val s = parseState(msg) ?: return emptyList()
                    if (s !is State.Speaking) hushed = false
                    return listOf(Event.StateChanged(s))
                }
                "say" -> {
                    val id = msg["id"] as? Long ?: return emptyList()
                    return when (msg["op"]) {
                        "begin" -> {
                            if (hushed) return emptyList()
                            val prev = current
                            current = id
                            // A begin without the previous end: close that one first.
                            if (prev != null && prev != id) listOf(Event.End(prev), Event.Begin(id)) else listOf(Event.Begin(id))
                        }
                        "end" -> if (id == current) { current = null; listOf(Event.End(id)) } else emptyList()
                        else -> emptyList()
                    }
                }
                "saya" -> {
                    val id = msg["id"] as? Long ?: return emptyList()
                    val d = msg["d"] as? ByteArray ?: return emptyList()
                    return if (id == current && d.isNotEmpty()) listOf(Event.Audio(id, d)) else emptyList()
                }
            }
            return emptyList()
        }

        /** The user talked over the reply: drop the current utterance and any begin still on its way. */
        fun hush() {
            current = null
            hushed = true
        }

        /**
         * The desktop heard the user over the reply (hands-free): drop the
         * current utterance only. Unlike [hush] the NEXT begin still plays (a
         * queued summary, the next earcon): the desktop already stopped what
         * it was saying, and nothing is sent back.
         */
        fun barge() {
            current = null
        }

        fun reset() {
            current = null
            hushed = false
        }
    }
}
