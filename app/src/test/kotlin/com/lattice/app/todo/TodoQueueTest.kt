package com.lattice.app.todo

import com.lattice.app.todo.TodoQueue.Outcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** The one offline queue the widget and the page share: ordering, replay, idempotency. */
class TodoQueueTest {
    private val fri = LocalDate.of(2026, 12, 11)
    private fun done(id: String) = Op(Op.Kind.Done, id)
    private fun undo(id: String) = Op(Op.Kind.Undo, id)
    private fun add(id: String, text: String) = Op(Op.Kind.Add, id, text)

    private val a = Todo("aaaa", priority = "A", text = "Renew car registration +car", projects = listOf("car"), due = "2026-12-09")
    private val b = Todo("bbbb", priority = "B", text = "Pay the electricity bill +home", projects = listOf("home"))
    private val c = Todo("cccc", text = "Oat milk +groceries", projects = listOf("groceries"))

    @Test fun doneIsIdempotent() {
        val q = TodoQueue.enqueue(TodoQueue.enqueue(emptyList(), done("aaaa")), done("aaaa"))
        assertEquals(listOf(done("aaaa")), q)
    }

    @Test fun undoTakesBackAnUnsentDone() {
        val q = TodoQueue.enqueue(TodoQueue.enqueue(emptyList(), done("aaaa")), undo("aaaa"))
        assertEquals(emptyList<Op>(), q)
    }

    @Test fun undoAfterADoneInFlightIsQueuedBehindIt() {
        val d = done("aaaa")
        assertEquals(listOf(d, undo("aaaa")), TodoQueue.enqueue(listOf(d), undo("aaaa"), inFlight = d))
    }

    @Test fun undoOfATodoDoneOnTheDeskIsQueued() {
        assertEquals(listOf(undo("zzzz")), TodoQueue.enqueue(emptyList(), undo("zzzz")))
    }

    @Test fun opsKeepTheirOrder() {
        var q = emptyList<Op>()
        q = TodoQueue.enqueue(q, add("local-1", "Buy stamps"))
        q = TodoQueue.enqueue(q, done("aaaa"))
        q = TodoQueue.enqueue(q, add("local-2", "Call the vet"))
        q = TodoQueue.enqueue(q, done("local-1"))
        assertEquals(listOf("local-1", "aaaa", "local-2", "local-1"), q.map { it.id })
    }

    @Test fun replaySendsInOrderAndMapsALocalIdToTheRealOne() {
        val sent = mutableListOf<Op>()
        val persisted = mutableListOf<List<Op>>()
        val q = listOf(add("local-1", "Buy stamps"), done("aaaa"), done("local-1"))
        val r = TodoQueue.replay(q, persist = { persisted += it }) { op ->
            sent += op
            if (op.kind == Op.Kind.Add) Outcome.Ok(Todo("srv1", text = op.text)) else Outcome.Ok(null)
        }
        assertEquals(listOf("local-1", "aaaa", "srv1"), sent.map { it.id })
        assertFalse(r.offline)
        assertTrue(r.remaining.isEmpty())
        // What is left is saved after each op, the local id already rewritten.
        assertEquals(listOf(done("aaaa"), done("srv1")), persisted[0])
        assertEquals(3, persisted.size)
    }

    @Test fun replayStopsAtTheFirstUnansweredOpAndKeepsTheRest() {
        val q = listOf(done("aaaa"), done("bbbb"), add("local-1", "x"))
        var n = 0
        val r = TodoQueue.replay(q) { n++; if (n == 2) Outcome.Offline else Outcome.Ok(null) }
        assertTrue(r.offline)
        assertEquals(listOf(done("bbbb"), add("local-1", "x")), r.remaining)
        assertEquals(2, n)
    }

    @Test fun aRefusedChangeIsDroppedQuietly() {
        // Already done on the desk: 4xx, dropped; the refreshed list is the truth.
        val r = TodoQueue.replay(listOf(done("aaaa"), done("bbbb"))) { if (it.id == "aaaa") Outcome.Refused else Outcome.Ok(null) }
        assertFalse(r.offline)
        assertTrue(r.remaining.isEmpty())
    }

    @Test fun aRefusedAddTakesItsLaterOpsAlong() {
        val sent = mutableListOf<String>()
        TodoQueue.replay(listOf(add("local-1", "x"), done("local-1"), done("bbbb"))) { sent += it.id; if (it.kind == Op.Kind.Add) Outcome.Refused else Outcome.Ok(null) }
        assertEquals(listOf("local-1", "bbbb"), sent)
    }

    @Test fun replayingTwiceSendsNothingTwice() {
        val q = listOf(done("aaaa"))
        var left = q
        TodoQueue.replay(q, persist = { left = it }) { Outcome.Ok(null) }
        var again = 0
        TodoQueue.replay(left) { again++; Outcome.Ok(null) }
        assertEquals(0, again)
    }

    @Test fun viewPutsOfflineAddsOnTopAndMarksWaiting() {
        val rows = TodoQueue.view(listOf(a, b, c), emptyList(), listOf(add("local-1", "Buy stamps"), done("aaaa"), add("local-2", "Call the vet +health due:2026-12-14")), emptyList(), fri)
        assertEquals(listOf("local-1", "local-2", "aaaa", "bbbb", "cccc"), rows.map { it.todo.id })
        assertTrue(rows[0].waiting)
        assertEquals(listOf("health"), rows[1].todo.projects)
        assertTrue(rows[2].done && rows[2].waiting)
        assertFalse(rows[3].waiting || rows[3].done)
    }

    @Test fun aStruckTodoKeepsItsPlaceAfterTheRefresh() {
        // Done here, sent, refreshed: the server's open list no longer has it.
        val rows = TodoQueue.view(listOf(a, c), emptyList(), emptyList(), listOf(Struck(1, b.copy(done = true))), fri)
        assertEquals(listOf("aaaa", "bbbb", "cccc"), rows.map { it.todo.id })
        assertTrue(rows[1].done)
        assertFalse(rows[1].waiting)
    }

    @Test fun undoOfAStruckTodoPutsItBackWhereTheThumbIs() {
        val rows = TodoQueue.view(listOf(a, c), emptyList(), listOf(undo("bbbb")), listOf(Struck(1, b.copy(done = true))), fri)
        assertEquals(listOf("aaaa", "bbbb", "cccc"), rows.map { it.todo.id })
        assertFalse(rows[1].done)
        assertTrue(rows[1].waiting)
    }

    @Test fun undoFromTheDoneFoldGoesToItsSortedPlace() {
        val doneB = b.copy(done = true, completed = "2026-12-10")
        val rows = TodoQueue.view(listOf(a, c), listOf(doneB), listOf(undo("bbbb")), emptyList(), fri)
        assertEquals(listOf("aaaa", "bbbb", "cccc"), rows.map { it.todo.id })
        assertEquals(emptyList<Todo>(), TodoQueue.doneView(listOf(doneB), listOf(undo("bbbb"))))
    }
}
