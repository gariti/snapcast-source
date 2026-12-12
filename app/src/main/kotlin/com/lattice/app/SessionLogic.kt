package com.lattice.app

import com.lattice.app.SessProtocol.Broker
import com.lattice.app.SessProtocol.FormField
import com.lattice.app.SessProtocol.Item
import com.lattice.app.SessProtocol.Kind
import com.lattice.app.SessProtocol.QuestionOption
import com.lattice.app.SessProtocol.Session

/**
 * The session screens' decisions, with no Android in them (unit-tested in
 * `SessionLogicTest`): which buttons the bottom band shows, the list's rows,
 * a form's steps, the words for an age.
 */
object SessionLogic {

    // ---- the bottom band --------------------------------------------------------

    /**
     * The band's buttons. Each with a common picture is a round ICON button
     * ([icon] = its Material Symbols name) with [description] as its spoken
     * name and long-press tooltip; [VoiceOff] alone is words, and disabled.
     */
    enum class Btn(val icon: String?, val description: String) {
        Dictate("mic", "Dictate"),
        Send("arrow_upward", "Send"),
        Stop("stop", "Stop the agent"),
        Converse("graphic_eq", "Start conversation"),
        /** The conversation strip's lower right: the same waveform, lit; tapping it ends the conversation. */
        EndConversation("graphic_eq", "End conversation"),
        VoiceOff(null, "Voice is off on the desk"),
        /** The list's field: start a new session with what is typed. */
        Start("arrow_upward", "Start session"),
        AddPicture("add_photo_alternate", "Add a picture"),
    }

    /** [right] is the lower-right (confirming) button; [left] sits to its left. Lower left holds nothing. */
    data class Band(val right: Btn?, val left: Btn?, val rightLive: Boolean = false)

    /** States in which the agent is mid-turn (Stop is offered). */
    private val WRITING = setOf("writing")

    /**
     * Field empty → Dictate; text in it → Send; mid-turn with the field empty
     * → Stop. Converse sits left of it, and gives its place to Stop while the
     * agent writes with text in the field. Dictating live: the lit Dictate
     * alone. Voice off on the desk: Dictate reads so, Converse is absent.
     */
    fun band(fieldEmpty: Boolean, state: String?, voice: Boolean, dictating: Boolean): Band {
        val writing = state in WRITING
        if (dictating) return Band(Btn.Dictate, null, rightLive = true)
        val talk = if (voice) Btn.Dictate else Btn.VoiceOff
        val conv = if (voice) Btn.Converse else null
        return when {
            writing && fieldEmpty -> Band(Btn.Stop, conv)
            writing -> Band(Btn.Send, Btn.Stop)
            fieldEmpty -> Band(talk, conv)
            else -> Band(Btn.Send, conv)
        }
    }

    /** The conversation strip: one state word and the lit waveform, lower right. */
    fun convBand(): Band = Band(Btn.EndConversation, null, rightLive = true)

    /** The list's band: the microphone while the field is empty, the start arrow once it has text. */
    fun listBand(fieldEmpty: Boolean, voice: Boolean, dictating: Boolean): Band = when {
        dictating -> Band(Btn.Dictate, null, rightLive = true)
        !fieldEmpty -> Band(Btn.Start, null)
        voice -> Band(Btn.Dictate, null)
        else -> Band(null, null)
    }

    // ---- what needs you ---------------------------------------------------------

    /** The open question or form, if any: the newest unanswered one. */
    /**
     * The agent's own label for an ask's Yes, for the caption "Yes runs: …"
     * only (never the button: the agent writes it). Null when absent or
     * just "Yes"; one line, capped at 60 characters with an ellipsis.
     */
    fun yesRuns(label: String?): String? {
        val t = label?.replace(Regex("\\s+"), " ")?.trim().orEmpty()
        if (t.isEmpty() || t.equals("yes", ignoreCase = true)) return null
        return if (t.length <= 60) t else t.take(59).trimEnd() + "…"
    }

    fun pendingAsk(items: List<Pair<Long, Item>>): Pair<Long, Item>? =
        items.lastOrNull { (_, it) -> (it.kind == Kind.Question || it.kind == Kind.Form) && it.answered == null }

    /**
     * A permission question's buttons, left to right, so the allow-once ends up
     * lower right: rejects first, then always-allow, then allow-once. Unknown
     * kinds sit with the rejects (the quiet side).
     */
    fun questionButtons(options: List<QuestionOption>): List<QuestionOption> {
        fun rank(k: String) = when (k) { "reject_always" -> 0; "reject_once" -> 1; "allow_always" -> 3; "allow_once" -> 4; else -> 2 }
        return options.sortedBy { rank(it.kind) }
    }

    // ---- a form, one question at a time -----------------------------------------

    /**
     * One form's answers so far. Choice fields keep one value, multi a set,
     * text / number / boolean their text; [other] holds each field's "Other"
     * box. Immutable: every verb returns the next state.
     */
    data class FormSteps(
        val fields: List<FormField>,
        val index: Int = 0,
        val picks: Map<String, List<String>> = emptyMap(),
        val text: Map<String, String> = emptyMap(),
        val other: Map<String, String> = emptyMap(),
    ) {
        val current: FormField? get() = fields.getOrNull(index)
        val isLast: Boolean get() = index >= fields.size - 1
        val done: Boolean get() = index >= fields.size

        fun picked(value: String): Boolean = current?.let { value in (picks[it.key] ?: emptyList()) } ?: false

        fun pick(value: String): FormSteps {
            val f = current ?: return this
            val now = picks[f.key] ?: emptyList()
            val next = if (f.type == "multi") (if (value in now) now - value else now + value) else listOf(value)
            return copy(picks = picks + (f.key to next))
        }

        fun typeText(t: String): FormSteps { val f = current ?: return this; return copy(text = text + (f.key to t)) }
        fun typeOther(t: String): FormSteps { val f = current ?: return this; return copy(other = other + (f.key to t)) }

        /** Answered enough to go on: a required field needs a pick, text or an Other. */
        val canNext: Boolean get() {
            val f = current ?: return false
            if (!f.required) return true
            return !(picks[f.key].isNullOrEmpty() && text[f.key].isNullOrBlank() && other[f.key].isNullOrBlank())
        }

        fun next(): FormSteps = copy(index = (index + 1).coerceAtMost(fields.size))

        /** Skip this question: drop whatever was set on it and go on. */
        fun skip(): FormSteps {
            val f = current ?: return this
            return copy(picks = picks - f.key, text = text - f.key, other = other - f.key).next()
        }

        fun back(): FormSteps = copy(index = (index - 1).coerceAtLeast(0))

        /** The `content` of an accept: field key → value, and `otherKey` → the Other text. */
        fun content(): Map<String, Any?> = buildMap {
            for (f in fields) {
                val p = picks[f.key]
                if (!p.isNullOrEmpty()) put(f.key, if (f.type == "multi") p else p.first())
                text[f.key]?.takeIf { it.isNotBlank() }?.let { t ->
                    put(f.key, when (f.type) {
                        "number" -> t.trim().toLongOrNull() ?: t.trim().toDoubleOrNull() ?: t
                        "boolean" -> t == "true"
                        else -> t
                    })
                }
                val o = other[f.key]
                if (!o.isNullOrBlank() && f.otherKey != null) put(f.otherKey, o)
            }
        }

        /** `accept` when anything was answered, else `decline` (the user skipped it all). */
        fun action(): String = if (content().isEmpty()) "decline" else "accept"
    }

    // ---- the list ---------------------------------------------------------------

    sealed class ListRow {
        /** A broker heading: its host, how many sessions, whether it answers. */
        data class Heading(val b: String, val host: String, val count: Int, val ok: Boolean) : ListRow()
        data class Row(val session: Session, val dim: Boolean) : ListRow()
        /** "N more asleep": the sleeping rows past [SLEEP_SHOWN], folded. */
        data class Folded(val b: String, val count: Int) : ListRow()
    }

    const val SLEEP_SHOWN = 2
    private val GROUP = mapOf("needs-you" to 0, "writing" to 1, "starting" to 1, "ready" to 2)

    /**
     * Every broker as a heading over its sessions: awake ones first (needs
     * you, writing, ready; newest first), then the sleeping ones, newest
     * first, folded after two unless the broker is in [expanded]. A broker
     * that does not answer is a heading alone.
     */
    fun listRows(brokers: List<Broker>, expanded: Set<String>): List<ListRow> {
        val out = ArrayList<ListRow>()
        for (br in brokers) {
            out.add(ListRow.Heading(br.b, br.host, br.sessions.size, br.ok))
            if (!br.ok) continue
            val awake = br.sessions.filter { it.awake }
                .sortedWith(compareBy<Session> { GROUP[it.state] ?: 3 }.thenByDescending { it.at }.thenBy { it.name })
            val asleep = br.sessions.filter { !it.awake }.sortedWith(compareByDescending<Session> { it.at }.thenBy { it.name })
            awake.forEach { out.add(ListRow.Row(it, dim = false)) }
            val open = br.b in expanded
            val shown = if (open) asleep else asleep.take(SLEEP_SHOWN)
            shown.forEach { out.add(ListRow.Row(it, dim = true)) }
            if (!open && asleep.size > SLEEP_SHOWN) out.add(ListRow.Folded(br.b, asleep.size - SLEEP_SHOWN))
        }
        return out
    }

    /** The state as a word a person says. */
    fun stateWord(state: String): String = when (state) {
        "needs-you" -> "needs you"
        "stopped", "ended" -> "asleep"
        "" -> "unknown"
        else -> state
    }

    /** How long ago [at] (unix s) was, in words: now, 4 min, 2 h, yesterday, 3 d. */
    fun age(nowSec: Long, at: Long): String {
        if (at <= 0) return ""
        val s = (nowSec - at).coerceAtLeast(0)
        return when {
            s < 60 -> "now"
            s < 3600 -> "${s / 60} min"
            s < 86_400 -> "${s / 3600} h"
            s < 2 * 86_400 -> "yesterday"
            else -> "${s / 86_400} d"
        }
    }

    // ---- the pages ----------------------------------------------------------------

    /**
     * Detent 0 is the Todo page (one left of the Desk, lattice-phone-todo T1),
     * 1 the Desk, 2 the list, then one per session page from [FIRST].
     */
    const val TODO = 0
    const val DESK = 1
    const val LIST = 2
    const val FIRST = 3

    /** Where a remembered page key lands now; a session that went away falls back to the list. */
    fun indexOf(saved: String?, pages: List<SessProtocol.Key>): Int = when (saved) {
        null, "list" -> LIST
        "desk" -> DESK
        "todo" -> TODO
        else -> pages.indexOfFirst { keyString(it) == saved }.let { if (it < 0) LIST else it + FIRST }
    }

    fun keyString(k: SessProtocol.Key): String = "s:${k.b}/${k.s}"
    fun pageKey(index: Int, pages: List<SessProtocol.Key>): String = when (index) {
        TODO -> "todo"; DESK -> "desk"; LIST -> "list"; else -> pages.getOrNull(index - FIRST)?.let { keyString(it) } ?: "list"
    }

    /** The keys to keep attached: the page on screen and its neighbours, at most four. */
    fun attachKeys(index: Int, pages: List<SessProtocol.Key>): List<SessProtocol.Key> {
        val i = index - FIRST
        return listOf(i, i - 1, i + 1, i + 2).mapNotNull { pages.getOrNull(it) }.take(SessProtocol.MAX_ATTACHED)
    }

    // ---- deep links ------------------------------------------------------------

    /**
     * A request to open a page, from an intent. [trusted] = it came through
     * [OpenActivity] (not exported: only this app's own notification and tile
     * can start it). [session] names "<b>/<s>" or a bare session name; null with
     * [converse] = the last page.
     */
    data class OpenRequest(val session: String?, val converse: Boolean, val trusted: Boolean)

    sealed class Open {
        /** The session list has not loaded yet: decide when it has. */
        data object Wait : Open()
        /** Nothing to do. */
        data object Nothing : Open()
        data object List : Open()
        data class Page(val key: SessProtocol.Key, val converse: Boolean) : Open()
    }

    /**
     * What an open request may do. An untrusted request (any app can start
     * MainActivity, the launcher) may only NAVIGATE to a session page that
     * exists; it never starts conversation mode or anything else. Only a
     * trusted one (the user tapped our tile) may open in conversation mode.
     * A name that matches no known session (or more than one) opens the list.
     */
    fun open(req: OpenRequest?, lastPage: String?, known: kotlin.collections.List<SessProtocol.Key>, loaded: Boolean): Open {
        if (req == null) return Open.Nothing
        val converse = req.converse && req.trusted
        val want = req.session?.takeIf { it.isNotBlank() && it.length <= 256 }
            ?: if (converse) lastPage?.takeIf { it.startsWith("s:") }?.removePrefix("s:") else null
        if (want == null) return if (req.session != null) Open.List else Open.Nothing
        if (!loaded) return Open.Wait
        val exact = known.firstOrNull { "${it.b}/${it.s}" == want }
        val k = exact ?: known.filter { it.s == want }.singleOrNull() ?: return Open.List
        return Open.Page(k, converse)
    }
}
