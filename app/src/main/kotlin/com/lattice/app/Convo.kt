package com.lattice.app

import com.lattice.app.SessProtocol.Item
import com.lattice.app.SessProtocol.Kind
import com.lattice.app.Sessions.Row

/**
 * How a conversation reads, with no Android in it (unit-tested in
 * `ConvoTest`): which items belong to which view, how steps fold, and the
 * words of every row. The desk's Agent Session card (lmod-agent-session
 * `AgentSessionCard.qml`, `MessageRow.qml`, `StepLine.js`) is the model, so the
 * same session says the same thing in both places.
 */
object Convo {

    // ---- the rows -----------------------------------------------------------

    /**
     * The rows of one view: the main conversation ([helper] null) or a
     * helper's own (its agent id). A form's own tool call is not drawn (the
     * form is). Steps next to each other are one run; a thought BETWEEN two
     * steps does not split it, and opens with it.
     */
    fun rows(items: List<Pair<Long, Item>>, helper: String? = null): List<Row> {
        val formTools = items.mapNotNullTo(HashSet()) { (_, it) -> if (it.kind == Kind.Form) it.toolCallId else null }
        val out = ArrayList<Row>()
        var run = ArrayList<Pair<Long, Item>>()
        var held = ArrayList<Pair<Long, Item>>()   // thoughts after the run's last step
        fun flush() {
            when (run.size) {
                0 -> {}
                1 -> out.add(Row.One(run[0].first, run[0].second))
                else -> out.add(Row.ToolRun(run))
            }
            held.forEach { out.add(Row.One(it.first, it.second)) }
            run = ArrayList(); held = ArrayList()
        }
        for (e in items) {
            val it = e.second
            if (it.parent != helper || it.kind == Kind.Unknown) continue
            when {
                it.kind == Kind.Tool -> {
                    if (it.id != null && it.id in formTools) continue
                    run.addAll(held); held.clear(); run.add(e)
                }
                it.kind == Kind.Thought && run.isNotEmpty() -> held.add(e)
                else -> { flush(); out.add(Row.One(e.first, it)) }
            }
        }
        flush()
        return out
    }

    /** A step that changes files stays drawn in a shut run. */
    fun isEdit(it: Item): Boolean = it.toolKind == "edit" || it.toolKind == "delete" || it.toolKind == "move"

    /** What a shut run still draws: its edits and its newest step. */
    fun shown(run: Row.ToolRun, open: Boolean): List<Pair<Long, Item>> {
        if (open) return run.items
        val last = run.steps.last()
        return run.steps.filter { isEdit(it.second) || it === last }
    }

    private fun n(k: Int, one: String, many: String) = "$k ${if (k == 1) one else many}"

    /** "Edited 1 file, ran 3 commands, 1 failed". */
    fun runSummary(steps: List<Item>): String {
        val files = HashSet<String>()
        val counts = HashMap<String, Int>()
        for (s in steps) {
            val k = s.toolKind ?: "other"
            counts[k] = (counts[k] ?: 0) + 1
            if (isEdit(s)) files.add(s.title.trim().substringAfter(' ', s.title.trim()))
        }
        fun c(k: String) = counts[k] ?: 0
        val out = ArrayList<String>()
        if (files.isNotEmpty()) out.add("edited " + n(files.size, "file", "files"))
        if (c("execute") > 0) out.add("ran " + n(c("execute"), "command", "commands"))
        if (c("read") > 0) out.add("read " + n(c("read"), "file", "files"))
        if (c("search") > 0) out.add("searched " + n(c("search"), "time", "times"))
        if (c("fetch") > 0) out.add("fetched " + n(c("fetch"), "page", "pages"))
        val known = listOf("edit", "delete", "move", "execute", "read", "search", "fetch").sumOf { c(it) }
        if (steps.size > known) out.add(n(steps.size - known, "other step", "other steps"))
        val failed = steps.count { it.status == "failed" }
        if (failed > 0) out.add("$failed failed")
        return out.joinToString(", ").replaceFirstChar { it.uppercase() }
    }

    // ---- one step -----------------------------------------------------------

    private val CD = Regex("^((?:Run )?)cd\\s+(\"[^\"]*\"|'[^']*'|[^\\s;&|]+)\\s*(&&|;)\\s*(?=\\S)")
    private val HOME = Regex("^(/home/[^/]+|/root|/Users/[^/]+)(?=/|$)")
    private val TILDE = Regex("^(~|\\\$HOME|\\\$\\{HOME\\})(?=/|$)")

    /**
     * A step's line as drawn: a leading `cd` into the session's own directory
     * says nothing and hides what ran, so it goes; one into its own worktree
     * (`<cwd>-x`) keeps the cd without the repeated head. The open step and
     * Copy keep the whole command.
     */
    fun stepLine(title: String, cwd: String): String {
        val t = title.replace(Regex("\\s+"), " ").trim()
        val c = cwd.trimEnd('/')
        if (c.isEmpty()) return t
        val m = CD.find(t) ?: return t
        var d = m.groupValues[2].trim('"', '\'')
        TILDE.find(d)?.let { h -> HOME.find(c)?.let { d = it.value + d.substring(h.value.length) } }
        d = if (d.length > 1) d.trimEnd('/') else d
        val tail = t.substring(m.range.last + 1)
        return when {
            d == c -> m.groupValues[1] + tail
            d.startsWith("$c-") || d.startsWith("$c/") ->
                m.groupValues[1] + "cd …" + d.substring(c.length) + (if (m.groupValues[3] == ";") "; " else " && ") + tail
            else -> t
        }
    }

    /** A path below [cwd] loses the head every path shares: "Edit src/a.kt". */
    fun drawnTitle(it: Item, cwd: String): String {
        val line = stepLine(it.title.ifBlank { it.toolKind ?: "step" }, cwd)
        val c = cwd.trimEnd('/')
        return if (c.isEmpty()) line else line.replace("$c/", "")
    }

    fun stepRunning(it: Item): Boolean = it.status != "completed" && it.status != "failed"

    // ---- an edit's lines ----------------------------------------------------

    /** One line of a diff: ' ' kept, '-' taken out, '+' put in. */
    data class DiffLine(val mark: Char, val text: String)

    data class Diff(val path: String?, val lines: List<DiffLine>) {
        val added: Int get() = lines.count { it.mark == '+' }
        val removed: Int get() = lines.count { it.mark == '-' }
    }

    /** The edits a step carries, one per file it says it changed. */
    fun diffs(it: Item): List<Diff> = it.detail.mapNotNull { d ->
        val new = d["newText"] as? String ?: return@mapNotNull null
        Diff(d["path"] as? String, diff(d["oldText"] as? String ?: "", new))
    }

    /** Line by line, the lines both ends share kept out; past 400 changed lines a side, the old block then the new. */
    fun diff(old: String, new: String): List<DiffLine> {
        val a = if (old.isEmpty()) emptyList() else old.removeSuffix("\n").split('\n')
        val b = if (new.isEmpty()) emptyList() else new.removeSuffix("\n").split('\n')
        var s = 0
        while (s < a.size && s < b.size && a[s] == b[s]) s++
        var e = 0
        while (e < a.size - s && e < b.size - s && a[a.size - 1 - e] == b[b.size - 1 - e]) e++
        val x = a.subList(s, a.size - e)
        val y = b.subList(s, b.size - e)
        val out = ArrayList<DiffLine>()
        if (x.size > 400 || y.size > 400) {
            x.forEach { out.add(DiffLine('-', it)) }; y.forEach { out.add(DiffLine('+', it)) }
            return out
        }
        val l = Array(x.size + 1) { IntArray(y.size + 1) }
        for (i in x.indices.reversed()) for (j in y.indices.reversed())
            l[i][j] = if (x[i] == y[j]) l[i + 1][j + 1] + 1 else maxOf(l[i + 1][j], l[i][j + 1])
        var i = 0; var j = 0
        while (i < x.size || j < y.size) when {
            i < x.size && j < y.size && x[i] == y[j] -> { out.add(DiffLine(' ', x[i])); i++; j++ }
            i < x.size && (j >= y.size || l[i + 1][j] >= l[i][j + 1]) -> { out.add(DiffLine('-', x[i])); i++ }
            else -> { out.add(DiffLine('+', y[j])); j++ }
        }
        return out
    }

    /** The first [max] changed lines of an edit, and whether more follow. */
    fun preview(d: Diff, max: Int = 10): Pair<List<DiffLine>, Boolean> {
        val ch = d.lines.filter { it.mark != ' ' }
        return ch.take(max) to (ch.size > max)
    }

    // ---- words ----------------------------------------------------------------

    /** "12 s", "3 min 12 s", "1 h 2 min"; "" under half a second. */
    fun duration(sec: Double?): String {
        val t = Math.round(sec ?: 0.0)
        if (t <= 0) return ""
        val h = t / 3600; val m = (t % 3600) / 60; val s = t % 60
        return when {
            h > 0 -> "$h h" + if (m > 0) " $m min" else ""
            m > 0 -> "$m min" + if (s > 0) " $s s" else ""
            else -> "$s s"
        }
    }

    fun thought(it: Item): String =
        if (!it.done) "Thinking…" else "Thought for ${maxOf(1, Math.round(it.seconds ?: 0.0))} s"

    /** "Running", "Done · 3 min 12 s", "Failed · exit 2 · 4 s". */
    fun job(it: Item): String {
        if (!it.done || it.status == "running") return "Running"
        return listOfNotNull(
            when (it.status) { "failed" -> "Failed"; "completed" -> "Done"; else -> "Finished" },
            it.exitCode?.takeIf { _ -> it.status == "failed" }?.let { c -> "exit $c" },
            duration(it.seconds).ifEmpty { null },
        ).joinToString(" · ")
    }

    /** "Working · 3 steps · Read a.kt", "Done · 12 steps · 39 s". */
    fun helper(it: Item): String {
        val live = it.status == "running" || it.status == "needs-you"
        return listOfNotNull(
            when (it.status) {
                "running" -> "Working"; "needs-you" -> "Needs you"; "done" -> "Done"
                "failed" -> "Failed"; "cancelled" -> "Interrupted"
                else -> it.status?.replaceFirstChar { c -> c.uppercase() }
            },
            it.count?.takeIf { c -> c > 0 }?.let { c -> n(c.toInt(), "step", "steps") },
            if (live) it.activity?.replace(Regex("\\s+"), " ")?.trim()?.ifEmpty { null } else duration(it.seconds).ifEmpty { null },
        ).joinToString(" · ")
    }

    /** Everything a permission question asks about: each command, then each text, whole. */
    fun questionCommand(it: Item): String =
        (it.detail.mapNotNull { d -> d["command"] as? String } +
            it.detail.filter { d -> d["type"] == "text" }.mapNotNull { d -> d["text"] as? String })
            .map { x -> x.trim() }.filter { x -> x.isNotEmpty() }.distinct().joinToString("\n\n")

    /** The step a permission question is about: the question's id is `q-<the step's id>`, with a number after it when asked again. */
    fun askedStep(items: List<Pair<Long, Item>>, q: Item): Pair<Long, Item>? {
        val of = q.id?.takeIf { it.startsWith("q-") }?.drop(2) ?: return null
        return items.lastOrNull { (_, s) ->
            val id = s.id
            s.kind == Kind.Tool && !id.isNullOrEmpty() && (of == id || (of.startsWith("$id-") && of.drop(id.length + 1).all { c -> c.isDigit() }))
        }
    }

    /** Whether the heading alone surely shows [text] whole, at any text size. */
    fun fitsHeading(text: String): Boolean = text.length <= 48 && '\n' !in text

    /** An answered question or form, a line each: "Title: answer". */
    fun answers(it: Item, harness: String): List<String> {
        val by = (it.raw["answeredBy"] as? String)?.takeIf { b -> b.isNotBlank() }?.let { b -> " by $b" } ?: ""
        if (it.kind == Kind.Question) {
            val a = it.answered ?: return emptyList()
            return listOf((it.options.firstOrNull { o -> o.id == a }?.name ?: a) + by)
        }
        return when (it.answered) {
            null -> emptyList()
            "decline" -> listOf("Skipped$by")
            "cancel" -> listOf("Cancelled$by")
            "withdrawn" -> listOf("$harness took the question back")
            else -> it.fields.mapIndexed { i, f ->
                val name = f.title ?: f.description ?: "Question ${i + 1}"
                val v = it.values ?: emptyMap()
                fun label(x: Any?): String = f.options.firstOrNull { o -> o.value == x }?.label ?: x.toString()
                val raw = v[f.key]
                val picked = when (raw) { null -> ""; is List<*> -> raw.joinToString(", ") { x -> label(x) }; else -> label(raw) }
                val other = f.otherKey?.let { k -> (v[k] as? String)?.trim() } ?: ""
                val ans = listOf(picked, other).filter { s -> s.isNotEmpty() }.joinToString(" — ")
                "$name: ${ans.ifEmpty { "skipped" }}"
            } + if (by.isNotEmpty()) listOf("Answered$by") else emptyList()
        }
    }

    fun harnessName(id: String): String = when (id.lowercase()) {
        "", "claude", "claude-code" -> "Claude"
        else -> id.replaceFirstChar { it.uppercase() }
    }

    fun interrupted(it: Item): Boolean = it.status == "interrupted" || it.text == "Stopped."

    fun notice(it: Item, harness: String): String =
        if (interrupted(it)) "Interrupted · What should $harness do instead?" else it.text.ifBlank { it.title }

    /** The newest notice of a stopped agent carries Restart; an event or a usage limit is no failure. */
    fun restartable(it: Item, newest: Boolean, state: String): Boolean =
        newest && it.kind == Kind.Notice && it.status != "event" && it.status != "limit" && (state == "failed" || state == "ended")

    /** What Copy takes from a message. */
    fun copyText(it: Item): String =
        if (it.openUrl != null) listOfNotNull(it.openTitle, it.openUrl).joinToString("\n") else it.text

    // ---- the conversation's pictures ----------------------------------------------

    /** One picture: item [id] (its seq when it has none) and its place on the item. */
    data class Pic(val id: String, val index: Int, val caption: String, val at: Long) {
        val key: String get() = "$id#$index"
    }

    fun picId(seq: Long, it: Item): String = it.id ?: "seq:$seq"

    /** Every picture of one view, oldest first: what the full screen swipes through. */
    fun pictures(items: List<Pair<Long, Item>>, helper: String? = null): List<Pic> = items.flatMap { (seq, it) ->
        if (it.parent != helper) emptyList()
        else (0 until it.images).map { i -> Pic(picId(seq, it), i, it.text.trim(), (it.raw["at"] as? Long) ?: 0L) }
    }

    /** The gallery: the picture you chose in each question that offered several, oldest first. */
    fun chosen(items: List<Pair<Long, Item>>): List<Pic> = items.mapNotNull { (seq, it) ->
        val n = if (it.isPick) it.answered?.toIntOrNull() else null
        if (n == null || n !in 1..it.images) null else Pic(picId(seq, it), n - 1, it.title.trim(), (it.raw["at"] as? Long) ?: 0L)
    }

    /** The seq an item lives under NOW (a replaced item gets a new one). */
    fun seqOf(items: List<Pair<Long, Item>>, id: String): Long? =
        id.removePrefix("seq:").takeIf { id.startsWith("seq:") }?.toLongOrNull() ?: items.lastOrNull { it.second.id == id }?.first

    /** How many rows came after the one that was last when you scrolled away. */
    fun newSince(keys: List<String>, mark: String?): Int {
        if (mark == null) return 0
        val i = keys.lastIndexOf(mark)
        return if (i < 0) 0 else keys.size - 1 - i
    }
}
