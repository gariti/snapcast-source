package com.lattice.app.todo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** todo.txt text → the words a row shows (lattice-phone-todo mock). Today = Friday 2026-12-11, as in every mock frame. */
class TodoTextTest {
    private val fri = LocalDate.of(2026, 12, 11)

    private fun todo(text: String, due: String = "", priority: String = "", projects: List<String> = emptyList(), contexts: List<String> = emptyList()) =
        Todo(id = "x", text = text, due = due, priority = priority, projects = projects, contexts = contexts)

    @Test fun tokensNeverShowInTheTitle() {
        assertEquals("Renew car registration", TodoText.parts("Renew car registration +car due:2026-12-09").title)
        assertEquals("Flour", TodoText.parts("Flour +grocery-list anydo:J85xobh5SliYMqkTHx-bhQ==").title)
        assertEquals("Dentist appointment 9:30", TodoText.parts("Dentist appointment 9:30 +health due:2026-12-14").title)
    }

    @Test fun wordsAfterTheTokensAreTheNote() {
        val p = TodoText.parts("Coffee beans +groceries whole bean, not ground")
        assertEquals("Coffee beans", p.title)
        assertEquals("whole bean, not ground", p.note)
    }

    @Test fun aTodoThatStartsWithATokenKeepsItsWords() {
        assertEquals(TodoText.Parts("call mum", ""), TodoText.parts("@phone call mum"))
    }

    @Test fun urlsAreWordsNotTokens() {
        assertFalse(TodoText.isToken("https://example.com/x"))
        assertTrue(TodoText.isToken("due:2026-12-14"))
        assertTrue(TodoText.isToken("+health"))
        assertTrue(TodoText.isToken("@email"))
        assertFalse(TodoText.isToken("+"))
        assertFalse(TodoText.isToken("9:30"))
    }

    @Test fun dueWords() {
        assertEquals("today", TodoText.dateWord(fri, fri))
        assertEquals("tomorrow", TodoText.dateWord(fri.plusDays(1), fri))
        assertEquals("Mon", TodoText.dateWord(LocalDate.of(2026, 12, 14), fri))
        assertEquals("Thu", TodoText.dateWord(LocalDate.of(2026, 12, 17), fri))
        assertEquals("Dec 18", TodoText.dateWord(LocalDate.of(2026, 12, 18), fri))
        assertEquals("Jan 4 2027", TodoText.dateWord(LocalDate.of(2027, 1, 4), fri))
        assertEquals("yesterday", TodoText.dateWord(fri.minusDays(1), fri))
        assertEquals("Wed", TodoText.dateWord(LocalDate.of(2026, 12, 9), fri))
        assertEquals("Nov 30", TodoText.dateWord(LocalDate.of(2026, 11, 30), fri))
    }

    @Test fun captionIsDueProjectContextEachOnlyWhenItExists() {
        val c = TodoText.caption(todo("Renew car registration +car due:2026-12-09", due = "2026-12-09", projects = listOf("car")), fri)
        assertEquals("overdue · Wed · car", c.text)
        assertTrue(c.overdue)
        assertEquals("Dec 18 · home · email", TodoText.caption(
            todo("Ask the landlord +home @email due:2026-12-18", due = "2026-12-18", projects = listOf("home"), contexts = listOf("email")), fri).text)
        assertEquals("today · home", TodoText.caption(todo("Pay the electricity bill +home due:2026-12-11", due = "2026-12-11", projects = listOf("home")), fri).text)
        assertFalse(TodoText.caption(todo("x", due = "2026-12-11"), fri).overdue)
        assertEquals("", TodoText.caption(todo("Return library books"), fri).text)
    }

    @Test fun aFilteredProjectLeavesTheCaption() {
        val t = todo("Coffee beans +groceries whole bean, not ground", projects = listOf("groceries"))
        assertEquals("groceries · whole bean, not ground", TodoText.caption(t, fri).text)
        assertEquals("whole bean, not ground", TodoText.caption(t, fri, hideProject = "groceries").text)
    }

    @Test fun spokenRowReadsLikeTheMock() {
        val t = todo("Renew car registration +car due:2026-12-09", due = "2026-12-09", priority = "A", projects = listOf("car"))
        assertEquals("Renew car registration, overdue since Wednesday, car, priority A", TodoText.spoken(t, fri))
        assertEquals("Dentist, due Monday, health", TodoText.spoken(todo("Dentist +health", due = "2026-12-14", projects = listOf("health")), fri))
    }

    @Test fun typedDueWordsResolve() {
        assertEquals(LocalDate.of(2026, 12, 14), TodoText.resolveDue("mon", fri))
        assertEquals(LocalDate.of(2026, 12, 14), TodoText.resolveDue("Monday", fri))
        // The same weekday as today means next week, not today.
        assertEquals(LocalDate.of(2026, 12, 18), TodoText.resolveDue("fri", fri))
        assertEquals(fri, TodoText.resolveDue("today", fri))
        assertEquals(fri.plusDays(1), TodoText.resolveDue("tom", fri))
        assertEquals(fri.plusDays(3), TodoText.resolveDue("3d", fri))
        assertEquals(fri.plusWeeks(2), TodoText.resolveDue("2w", fri))
        assertEquals(LocalDate.of(2027, 2, 1), TodoText.resolveDue("2027-02-01", fri))
        assertNull(TodoText.resolveDue("someday", fri))
        assertNull(TodoText.resolveDue("mo", fri))
    }

    @Test fun normalizeWritesTheDateNotesPyStores() {
        assertEquals("Call the vet about Juniper's shots +health due:2026-12-14",
            TodoText.normalize("  Call the vet about Juniper's shots   +health due:mon ", fri))
        assertEquals("x due:someday", TodoText.normalize("x due:someday", fri))
    }

    @Test fun readbackSaysWhatTheTokensMean() {
        assertEquals(listOf("in health", "due Mon Dec 14"), TodoText.readback("Call the vet +health due:mon", fri))
        assertEquals(listOf("at phone", "due ?"), TodoText.readback("x @phone due:blah", fri))
        assertEquals(emptyList<String>(), TodoText.readback("plain words", fri))
    }

    @Test fun aTodoAddedOfflineAlreadyReadsRight() {
        val t = TodoText.local("local-1", "Call the vet +health due:2026-12-14", "", fri)
        assertEquals(listOf("health"), t.projects)
        assertEquals("2026-12-14", t.due)
        assertEquals("Mon · health", TodoText.caption(t, fri).text)
    }

    @Test fun projectChipsByOpenCount() {
        val open = listOf(
            todo("a", projects = listOf("groceries")), todo("b", projects = listOf("groceries")),
            todo("c", projects = listOf("home")), todo("d", projects = listOf("car")), todo("e"),
        )
        assertEquals(listOf("groceries" to 2, "car" to 1, "home" to 1), TodoText.projectCounts(open))
    }

    @Test fun doneBucketsAreTodayThenTheWeek() {
        val done = listOf(
            Todo("1", done = true, completed = "2026-12-11"), Todo("2", done = true, completed = "2026-12-10"),
            Todo("3", done = true, completed = "2026-12-05"), Todo("4", done = true, completed = "2026-12-04"),
        )
        val (today, week) = TodoText.doneBuckets(done, fri)
        assertEquals(listOf("1"), today.map { it.id })
        assertEquals(listOf("2", "3"), week.map { it.id })
        assertEquals("yesterday · health", TodoText.doneCaption(Todo("2", done = true, completed = "2026-12-10", projects = listOf("health")), fri))
        assertEquals("Tue", TodoText.doneCaption(Todo("5", done = true, completed = "2026-12-08"), fri))
        assertEquals("groceries", TodoText.doneCaption(Todo("1", done = true, completed = "2026-12-11", projects = listOf("groceries")), fri))
    }

    @Test fun sectionsGoBiggestListFirstAndNoListLast() {
        val rows = listOf(
            Todo("1", text = "a", projects = listOf("travel")),
            Todo("2", text = "b"),
            Todo("3", text = "c", projects = listOf("books")),
            Todo("4", text = "d", projects = listOf("books")),
            Todo("5", text = "e", done = true, projects = listOf("travel")),
        )
        val s = TodoText.sections(rows) { it }
        assertEquals(listOf("books", "travel", null), s.map { it.first })
        assertEquals(listOf("3", "4"), s[0].second.map { it.id })
        assertEquals(listOf("1", "5"), s[1].second.map { it.id })  // a struck row stays in its list
        assertEquals(listOf("2"), s[2].second.map { it.id })
    }

    @Test fun aListChipMovesTheDraft() {
        assertEquals("Milk +grocery-list", TodoText.withList("Milk", "grocery-list"))
        assertEquals("Milk due:fri +books", TodoText.withList("Milk +travel due:fri", "books"))
        assertEquals("Milk", TodoText.withList("Milk +travel", null))
        assertEquals("+books", TodoText.withList("", "books"))
        assertEquals("travel", TodoText.listIn("Pack +travel due:fri"))
        assertNull(TodoText.listIn("Pack"))
    }
}
