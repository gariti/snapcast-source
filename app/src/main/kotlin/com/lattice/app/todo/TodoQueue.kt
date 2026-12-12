package com.lattice.app.todo

import java.time.LocalDate

/** One change made on the phone, waiting for home-services: add, done, undo. */
data class Op(val kind: Kind, val id: String, val text: String = "", val priority: String = "") {
    enum class Kind { Add, Done, Undo }
}

/** A todo finished here that keeps its place, struck through, until the next refresh (W1, T3). */
data class Struck(val index: Int, val todo: Todo)

/** A row as the widget and the page draw it. [waiting] = a change to it has not reached home-services yet. */
data class Row(val todo: Todo, val waiting: Boolean) {
    val done: Boolean get() = todo.done
}

/**
 * The one queue the widget and the page share (W2, T7): every add / done /
 * undo is applied to the cached list at once and sent in order when
 * home-services answers. Pure; [TodoStore] persists it.
 */
object TodoQueue {
    /** The id an add carries until the server gives it a real one. */
    const val LOCAL = "local-"

    fun isLocal(id: String) = id.startsWith(LOCAL)

    /**
     * Add [op] to [ops]. Done and undo are idempotent and cancel each other:
     * a second done on the same todo is nothing; an undo whose done has not
     * been sent yet takes that done back out (so nothing is sent at all).
     * [inFlight] is on its way to the server right now: it cannot be taken
     * back, so its opposite is queued after it instead.
     */
    fun enqueue(ops: List<Op>, op: Op, inFlight: Op? = null): List<Op> {
        if (op.kind == Op.Kind.Add) return ops + op
        val i = ops.indexOfLast { it.id == op.id && it.kind != Op.Kind.Add }
        val last = ops.getOrNull(i)
        return when {
            last?.kind == op.kind -> ops
            last != null && last == inFlight -> ops + op
            last != null -> ops.toMutableList().apply { removeAt(i) }
            else -> ops + op
        }
    }

    /** todo.txt order, as notes.py sorts: priority (none last), due (none last), created, text. */
    val ORDER: Comparator<Todo> = compareBy<Todo>({ it.priority.ifEmpty { "~" } }, { it.due.ifEmpty { "9999" } }, { it.created.ifEmpty { "9999" } }, { it.text.lowercase() })

    /**
     * The open list as it is on the phone: the server's [open] list (its
     * order), with the queue applied (adds at the top until sent: W5; a
     * done struck in place; an undo back in its sorted place) and every
     * [struck] todo kept where it was.
     */
    fun view(open: List<Todo>, done: List<Todo>, ops: List<Op>, struck: List<Struck>, today: LocalDate): List<Row> {
        val rows = open.toMutableList()
        var adds = 0
        for (op in ops) {
            val i = rows.indexOfFirst { it.id == op.id }
            when (op.kind) {
                Op.Kind.Add -> if (i < 0) rows.add(adds++, TodoText.local(op.id, op.text, op.priority, today))
                Op.Kind.Done -> if (i >= 0) rows[i] = rows[i].copy(done = true, completed = today.toString())
                Op.Kind.Undo -> if (i >= 0) rows[i] = rows[i].copy(done = false, completed = "") else {
                    // Struck here: back where the thumb is. From the done fold: its sorted place.
                    val s = struck.firstOrNull { it.todo.id == op.id }
                    val back = (s?.todo ?: done.firstOrNull { it.id == op.id })?.copy(done = false, completed = "")
                    if (s != null && back != null) rows.add(s.index.coerceIn(0, rows.size), back)
                    else if (back != null) {
                        val at = rows.indices.firstOrNull { j -> j >= adds && !rows[j].done && ORDER.compare(back, rows[j]) < 0 } ?: rows.size
                        rows.add(at, back)
                    }
                }
            }
        }
        for (s in struck.sortedBy { it.index }) {
            if (rows.none { it.id == s.todo.id }) rows.add(s.index.coerceIn(0, rows.size), s.todo.copy(done = true))
        }
        val pending = ops.map { it.id }.toSet()
        return rows.map { Row(it, it.id in pending) }
    }

    /** The recently done list as it is on the phone: an undo waiting to be sent has already taken its todo out. */
    fun doneView(done: List<Todo>, ops: List<Op>): List<Todo> {
        val undone = ops.filter { it.kind == Op.Kind.Undo }.map { it.id }.toSet()
        return done.filter { it.id !in undone }
    }

    /** What sending one op came to. */
    sealed class Outcome {
        /** Accepted ([todo] = the server's copy, for an add: its real id). */
        data class Ok(val todo: Todo?) : Outcome()
        /** Refused (4xx: already done on the desk, an unknown id): dropped quietly, the refreshed list is the truth. */
        data object Refused : Outcome()
        /** Not answered (no network, a 5xx, a timeout): stop here, keep this op and every one after it. */
        data object Offline : Outcome()
    }

    /**
     * The queue after [sent] (its head) came back [out]: accepted or refused,
     * it leaves; an add's real id replaces its local one in every later op
     * (so a done tapped on a todo added offline goes to the right todo); an
     * add the server refused takes every later op on it along. Null = not
     * answered: keep everything and stop sending.
     */
    fun step(ops: List<Op>, sent: Op, out: Outcome): List<Op>? {
        val i = ops.indexOf(sent)
        val rest = if (i >= 0) ops.toMutableList().apply { removeAt(i) } else ops
        return when (out) {
            Outcome.Offline -> null
            is Outcome.Ok -> {
                val real = out.todo?.id
                if (sent.kind == Op.Kind.Add && real != null) rest.map { if (it.id == sent.id) it.copy(id = real) else it } else rest
            }
            Outcome.Refused -> if (sent.kind == Op.Kind.Add) rest.filter { it.id != sent.id } else rest
        }
    }

    data class Replay(val remaining: List<Op>, val offline: Boolean)

    /**
     * Send [ops] in order through [send], one [step] at a time, stopping at
     * the first one the server does not answer. [persist] gets what is left
     * after each op, so a process killed mid-replay never sends one twice.
     */
    fun replay(ops: List<Op>, persist: (List<Op>) -> Unit = {}, send: (Op) -> Outcome): Replay {
        var rest = ops
        while (rest.isNotEmpty()) {
            val op = rest.first()
            rest = step(rest, op, send(op)) ?: return Replay(rest, true)
            persist(rest)
        }
        return Replay(emptyList(), false)
    }
}
