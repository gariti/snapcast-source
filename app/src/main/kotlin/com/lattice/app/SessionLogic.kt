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
    /** What the New session form starts on. */
    data class StartPick(val repo: String, val host: String, val harness: String, val model: String)

    /**
     * Each value is one the form offers: what this form already had, else what the
     * desk used last, else the first. The desk's `last` is empty for a person who
     * never started a session, and can name a repo that is gone; taken as it came,
     * every Start was refused with "repo is missing" (2026-12-24). Host "" is this
     * desk; an empty repo here means the desk has none.
     */
    fun startPick(p: SessProtocol.Pills, repo: String?, host: String?, harness: String?, model: String?): StartPick {
        val r = listOf(repo, p.last["repo"]).firstOrNull { it in p.repos } ?: p.repos.firstOrNull().orEmpty()
        val up = p.hosts.filter { it.ok }.map { it.id }
        val h = listOf(host, p.last["host"]).firstOrNull { it in up } ?: up.firstOrNull().orEmpty()
        val hn = listOf(harness, p.last["harness"], "claude").firstNotNullOfOrNull { id -> p.harnesses.firstOrNull { it.id == id } }
            ?: p.harnesses.firstOrNull()
        val offered = hn?.let { it.models + it.model }.orEmpty().filter { it.isNotEmpty() }
        val m = listOf(model, p.last["model"], hn?.model).firstOrNull { it in offered } ?: offered.firstOrNull().orEmpty()
        return StartPick(r, h, hn?.id.orEmpty(), m)
    }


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
        /** The desk takes any file here: a small menu, picture or file. */
        Attach("attach_file", "Attach a picture or file"),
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
        /** A heading: one of the drawer's lists ([Sect]) and how many it holds. */
        data class Heading(val sect: Sect, val count: Int) : ListRow()
        /**
         * A session in list [sect]. [windowed]: a column is up for it on the
         * desk (drawn with the monitor); [host]: the broker's host when it is
         * not this desk, so a row says where it runs (the list is not grouped
         * by host, the drawer's isn't).
         */
        data class Row(val sect: Sect, val session: Session, val windowed: Boolean, val host: String?, val dim: Boolean) : ListRow()
        /** A quiet line under an empty Open: "No session has a column open." */
        data class Empty(val sect: Sect, val nothingRunning: Boolean) : ListRow()
        /** The Older fold under Recent: the ended sessions past [RECENT_SHOWN]. */
        data class Folded(val count: Int, val open: Boolean) : ListRow()
        /** A broker that does not answer: one line, last. */
        data class Down(val b: String, val host: String) : ListRow()
    }

    /** The Agents drawer's lists, in its order (lmod-agent-menu `AgentMenuModel.build`). */
    enum class Sect { Needs, Open, NotOpen, Stopped, Recent }

    /** Ended sessions shown before the Older fold (the drawer's `agent-menu.recent-count`). */
    const val RECENT_SHOWN = 3
    private val GROUP = mapOf("needs-you" to 0, "writing" to 1, "starting" to 1, "ready" to 2)

    /** A column is up on the desk for it (the relay's `windowed`; a desk from before 2026-12-18 never says so). */
    fun windowed(s: Session): Boolean = s.raw["windowed"] == true

    /** It ended (or failed): Recent, unless a column is still up for it. */
    fun ended(s: Session): Boolean = s.state == "ended" || s.state == "failed"

    /**
     * Which of the drawer's lists a session is in, besides Needs you. A column
     * up on the desk is Open whatever the agent behind it is doing, ended too
     * (lmod-agent-menu 0.2.8, AP-260): until 2.6.2 the ended check came first,
     * and a desk whose every column showed an ended session read "No session
     * has a column open" (the user, 2026-12-19).
     */
    fun sectOf(s: Session): Sect = when {
        windowed(s) -> Sect.Open
        ended(s) -> Sect.Recent
        s.state == "stopped" -> Sect.Stopped
        else -> Sect.NotOpen
    }

    /** It is asking something: an agent-ask waiting, or a question in the conversation. */
    fun needsYou(s: Session): Boolean = s.awake && (s.asks > 0 || s.state == "needs-you")

    /**
     * The sessions as the Agents drawer lists them: Needs you (only when
     * something asks), Open (a column is up on the desk; always there, it
     * answers "what have I got open"), Not open (running, no column; most recently
     * active first), Stopped (no process; a message starts it again; the same), then Recent (ended, newest
     * first, folded past [RECENT_SHOWN] unless [olderOpen]). Every broker's
     * sessions go into the same lists; one that does not answer is a line at
     * the end. A session asking something is under Needs you AND its own list,
     * as in the drawer.
     */
    fun listRows(brokers: List<Broker>, olderOpen: Boolean): List<ListRow> {
        val out = ArrayList<ListRow>()
        val all = brokers.filter { it.ok }.flatMap { br -> br.sessions.map { it to br.host.takeIf { _ -> br.b != "" } } }
        val live = compareBy<Pair<Session, String?>> { GROUP[it.first.state] ?: 3 }
            .thenByDescending { it.first.at }.thenBy { it.first.name }.thenBy { it.first.b }
        val newest = compareByDescending<Pair<Session, String?>> { it.first.at }.thenBy { it.first.name }.thenBy { it.first.b }
        fun add(sect: Sect, list: List<Pair<Session, String?>>, dim: Boolean = false) {
            out.add(ListRow.Heading(sect, list.size))
            // An ended one under Open is dim, as every ended row is.
            list.forEach { (s, host) -> out.add(ListRow.Row(sect, s, windowed(s), host, dim || ended(s))) }
        }
        val needs = all.filter { needsYou(it.first) }.sortedWith(live)
        if (needs.isNotEmpty()) add(Sect.Needs, needs)
        val by = all.groupBy { sectOf(it.first) }
        val open = by[Sect.Open].orEmpty().sortedWith(live)
        // Not open is most recently active first, as the drawer's (lmod-agent-menu 0.2.5) and
        // every harness's session list: a writing session is not put above a ready one that
        // was busier lately (the user, 2026-12-18: "not organized by newest to oldest").
        val shut = by[Sect.NotOpen].orEmpty().sortedWith(newest)
        val stopped = by[Sect.Stopped].orEmpty().sortedWith(newest)
        add(Sect.Open, open)
        if (open.isEmpty()) out.add(ListRow.Empty(Sect.Open, nothingRunning = shut.isEmpty() && stopped.isEmpty()))
        if (shut.isNotEmpty()) add(Sect.NotOpen, shut)
        if (stopped.isNotEmpty()) add(Sect.Stopped, stopped, dim = true)
        val ended = by[Sect.Recent].orEmpty().sortedWith(newest)
        if (ended.isNotEmpty()) {
            out.add(ListRow.Heading(Sect.Recent, -1))   // no count: the fold holds the rest, as in the drawer
            val shown = if (olderOpen) ended else ended.take(RECENT_SHOWN)
            shown.forEach { (s, host) -> out.add(ListRow.Row(Sect.Recent, s, false, host, dim = true)) }
            if (ended.size > RECENT_SHOWN) out.add(ListRow.Folded(ended.size - RECENT_SHOWN, olderOpen))
        }
        brokers.filter { !it.ok }.forEach { out.add(ListRow.Down(it.b, it.host)) }
        return out
    }

    /** The state as a word a person says. */
    fun stateWord(state: String): String = when (state) {
        "needs-you" -> "needs you"
        // "stopped", not "asleep": nothing is running (the drawer's word since 2026-12-05).
        "stopped" -> "stopped"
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
