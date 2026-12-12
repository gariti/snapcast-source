package com.lattice.app.todo

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale

/**
 * todo.txt text → the words a row shows (lattice-phone-todo mock, "Words,
 * not badges"): markup never shows in a row. `+health` becomes the word
 * "health" in the caption, `due:2026-12-14` becomes "Mon", `@email` the word
 * "email"; any other `key:value` (`anydo:…`, `id:…`) is dropped. The same
 * token rules as `scripts/notes.py` (`(?<!\S)\+(\S+)`, `(?<!\S)@(\S+)`,
 * `(?<!\S)([a-z]+):(\S+)`), so a todo added offline already reads right.
 *
 * Pure: no Android, every date relative to a [LocalDate] the caller passes.
 */
object TodoText {
    private val KV = Regex("^[a-z]+:\\S+$")
    private val ISO = Regex("^\\d{4}-\\d{2}-\\d{2}$")

    /** A todo.txt token: `+project`, `@context`, or `key:value` (a URL is words, not a token). */
    fun isToken(w: String): Boolean =
        (w.length > 1 && (w[0] == '+' || w[0] == '@')) || (KV.matches(w) && !w.contains("://"))

    /**
     * The todo's words ([title]) and, when more words follow its tokens, a
     * [note] ("Coffee beans +groceries whole bean, not ground" → "Coffee
     * beans" / "whole bean, not ground").
     */
    data class Parts(val title: String, val note: String)

    fun parts(text: String): Parts {
        val ws = text.split(Regex("\\s+")).filter { it.isNotEmpty() }
        val first = ws.indexOfFirst(::isToken)
        if (first <= 0) return Parts(ws.filterNot(::isToken).joinToString(" "), "")
        return Parts(ws.take(first).joinToString(" "), ws.drop(first).filterNot(::isToken).joinToString(" "))
    }

    fun date(s: String): LocalDate? = if (ISO.matches(s)) runCatching { LocalDate.parse(s) }.getOrNull() else null

    private fun wd(d: LocalDate) = d.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.US)
    private fun wdLong(d: LocalDate) = d.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.US)
    private fun mon(d: LocalDate) = d.month.getDisplayName(TextStyle.SHORT, Locale.US)
    private fun monLong(d: LocalDate) = d.month.getDisplayName(TextStyle.FULL, Locale.US)

    /**
     * A date as a word: "today", "tomorrow", a weekday within the week
     * ("Mon"), then a date ("Dec 18"), the year only when it is not this
     * year. Backwards the same: "yesterday", a weekday within the last week.
     */
    fun dateWord(d: LocalDate, today: LocalDate): String {
        val days = today.until(d, java.time.temporal.ChronoUnit.DAYS)
        return when {
            days == 0L -> "today"
            days == 1L -> "tomorrow"
            days == -1L -> "yesterday"
            days in 2..6 || days in -6..-2 -> wd(d)
            d.year == today.year -> "${mon(d)} ${d.dayOfMonth}"
            else -> "${mon(d)} ${d.dayOfMonth} ${d.year}"
        }
    }

    /** The same word, the way TalkBack should say it: "Wednesday", "December 18". */
    fun dateSpoken(d: LocalDate, today: LocalDate): String {
        val days = today.until(d, java.time.temporal.ChronoUnit.DAYS)
        return when {
            days == 0L -> "today"
            days == 1L -> "tomorrow"
            days == -1L -> "yesterday"
            days in 2..6 || days in -6..-2 -> wdLong(d)
            d.year == today.year -> "${monLong(d)} ${d.dayOfMonth}"
            else -> "${monLong(d)} ${d.dayOfMonth} ${d.year}"
        }
    }

    /**
     * A row's line under its title: due · projects · contexts · note, each
     * only when it exists. [due] is its first part ("overdue · Wed" when
     * [overdue], drawn in the caution colour), [rest] the others joined.
     * [hideProject] = the project a filter shows (a fact drawn once: the
     * chip already says it).
     */
    data class Caption(val due: String, val overdue: Boolean, val rest: String) {
        val text: String get() = listOf(due, rest).filter { it.isNotEmpty() }.joinToString(" · ")
    }

    fun caption(t: Todo, today: LocalDate, hideProject: String? = null): Caption {
        val d = date(t.due)
        val overdue = d != null && d.isBefore(today)
        val due = when {
            d == null -> ""
            overdue -> "overdue · ${dateWord(d, today)}"
            else -> dateWord(d, today)
        }
        val rest = (t.projects.filter { it != hideProject } + t.contexts + listOf(parts(t.text).note))
            .filter { it.isNotEmpty() }.joinToString(" · ")
        return Caption(due, overdue, rest)
    }

    /** What TalkBack says for a row: "Renew car registration, overdue since Wednesday, car, priority A". */
    fun spoken(t: Todo, today: LocalDate): String {
        val d = date(t.due)
        val due = when {
            d == null -> null
            d.isBefore(today) -> "overdue since ${dateSpoken(d, today)}"
            else -> "due ${dateSpoken(d, today)}"
        }
        return listOfNotNull(parts(t.text).title.ifEmpty { null }, due)
            .plus(t.projects).plus(t.contexts)
            .plus(listOfNotNull(parts(t.text).note.ifEmpty { null }, t.priority.ifEmpty { null }?.let { "priority $it" }))
            .joinToString(", ")
    }

    /**
     * When a done todo was finished, for the done fold (T5): nothing today
     * (its heading says "done today"), the weekday this week. The API sends
     * a date, not a time, so the mock's "4:53" is not drawable.
     */
    fun doneCaption(t: Todo, today: LocalDate, hideProject: String? = null): String {
        val c = date(t.completed)
        val whenWord = if (c == null || c == today) "" else dateWord(c, today)
        return (listOf(whenWord) + t.projects.filter { it != hideProject } + t.contexts)
            .filter { it.isNotEmpty() }.joinToString(" · ")
    }

    /** Done today, and done in the six days before it (newest first, as the API sends them). Older stays in done.txt. */
    fun doneBuckets(done: List<Todo>, today: LocalDate): Pair<List<Todo>, List<Todo>> {
        val weekStart = today.minusDays(6)
        val todays = done.filter { date(it.completed) == today }
        val week = done.filter { val c = date(it.completed); c != null && c.isBefore(today) && !c.isBefore(weekStart) }
        return todays to week
    }

    // ── typing a todo ─────────────────────────────────────────────────────

    private val DAYS = DayOfWeek.entries.associateBy { it.getDisplayName(TextStyle.FULL, Locale.US).lowercase() }

    /** A `due:` value as typed → the date it means: ISO, today/tod, tomorrow/tom, a weekday (the next one after today), Nd, Nw. */
    fun resolveDue(v: String, today: LocalDate): LocalDate? {
        val s = v.lowercase()
        date(s)?.let { return it }
        when (s) {
            "today", "tod" -> return today
            "tomorrow", "tom" -> return today.plusDays(1)
        }
        Regex("^(\\d{1,3})([dw])$").matchEntire(s)?.let { m ->
            val n = m.groupValues[1].toLong()
            return if (m.groupValues[2] == "d") today.plusDays(n) else today.plusWeeks(n)
        }
        if (s.length >= 3) DAYS.entries.firstOrNull { it.key.startsWith(s) }?.value?.let { dow ->
            var d = today.plusDays(1)
            while (d.dayOfWeek != dow) d = d.plusDays(1)
            return d
        }
        return null
    }

    /** The text to send: every `due:<word>` the phone understands written as the date it means (notes.py stores ISO only). */
    fun normalize(text: String, today: LocalDate): String =
        text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ") { w ->
            if (w.startsWith("due:")) resolveDue(w.removePrefix("due:"), today)?.let { "due:$it" } ?: w else w
        }

    /** What the field reads back under itself as you type: "in health", "at phone", "due Mon Dec 14". */
    fun readback(text: String, today: LocalDate): List<String> {
        val ws = text.split(Regex("\\s+")).filter { it.isNotEmpty() }
        val out = mutableListOf<String>()
        ws.filter { it.length > 1 && it[0] == '+' }.forEach { out += "in ${it.drop(1)}" }
        ws.filter { it.length > 1 && it[0] == '@' }.forEach { out += "at ${it.drop(1)}" }
        ws.lastOrNull { it.startsWith("due:") && it.length > 4 }?.let { w ->
            val d = resolveDue(w.removePrefix("due:"), today)
            out += if (d == null) "due ?" else "due ${wd(d)} ${mon(d)} ${d.dayOfMonth}" + if (d.year != today.year) " ${d.year}" else ""
        }
        return out
    }

    /**
     * A todo typed here, as the row it will be once home-services has it
     * (added offline: W5 "already reads Mon · health"). Same fields as
     * notes.py's `parse_todo`.
     */
    fun local(id: String, text: String, priority: String, today: LocalDate): Todo {
        val ws = text.split(Regex("\\s+")).filter { it.isNotEmpty() }
        return Todo(
            id = id, priority = priority, created = today.toString(), text = ws.joinToString(" "),
            projects = ws.filter { it.length > 1 && it[0] == '+' }.map { it.drop(1) },
            contexts = ws.filter { it.length > 1 && it[0] == '@' }.map { it.drop(1) },
            due = ws.lastOrNull { it.startsWith("due:") }?.removePrefix("due:").orEmpty(),
        )
    }

    /** Projects as filter chips: ordered by how many open todos hold each, then by name; a project with none drops out. */
    fun projectCounts(open: List<Todo>): List<Pair<String, Int>> =
        open.flatMap { it.projects.distinct() }.groupingBy { it }.eachCount().toList()
            .sortedWith(compareByDescending<Pair<String, Int>> { it.second }.thenBy { it.first })

    /**
     * The widget's sections: rows grouped by their first list, biggest list
     * first (the page's chip order), rows keeping their order inside a
     * section; todos in no list last, under a null name. A struck row stays
     * in its section.
     */
    fun <R> sections(rows: List<R>, todo: (R) -> Todo): List<Pair<String?, List<R>>> {
        val order = projectCounts(rows.map(todo).filter { !it.done }).map { it.first }
        val groups = rows.groupBy { todo(it).projects.firstOrNull() }
        val named = (order + groups.keys.filterNotNull().filter { it !in order }.sorted()).mapNotNull { p -> groups[p]?.let { p to it } }
        return named + listOfNotNull(groups[null]?.let { null to it })
    }

    /** The list a draft is in: its first `+word`, or null. */
    fun listIn(text: String): String? =
        text.split(Regex("\\s+")).firstOrNull { it.length > 1 && it[0] == '+' }?.drop(1)

    /** The draft moved into [list] (null = no list): every `+word` out, `+list` on the end. */
    fun withList(text: String, list: String?): String {
        val kept = text.split(Regex("\\s+")).filter { it.isNotEmpty() && !(it.length > 1 && it[0] == '+') }.joinToString(" ")
        return if (list == null) kept else listOf(kept, "+$list").filter { it.isNotEmpty() }.joinToString(" ")
    }
}
