package com.lattice.app.todo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The notes API's replies (NOTES.md contract). */
class TodoJsonTest {
    private val listing = """
        {"todos":[
          {"id":"1qg9","done":false,"priority":"A","created":"2026-12-01","completed":"","text":"Renew car registration +car due:2026-12-09","projects":["car"],"contexts":[],"due":"2026-12-09"},
          {"id":"lxel","done":false,"priority":"","created":"2023-11-26","completed":"","text":"Flour +grocery-list anydo:J85x","projects":["grocery-list"],"contexts":[],"due":""},
          {"id":"zz01","done":true,"priority":"","created":"2026-12-02","completed":"2026-12-11","text":"Bread +groceries","projects":["groceries"],"contexts":[],"due":""}
        ],"rev":"9f86d081884c7d65"}
    """.trimIndent()

    @Test fun listingSplitsOpenAndDone() {
        val l = TodoJson.listing(listing)
        assertEquals(listOf("1qg9", "lxel"), l.open.map { it.id })
        assertEquals(listOf("zz01"), l.done.map { it.id })
        assertEquals("9f86d081884c7d65", l.rev)
        val t = l.open[0]
        assertEquals("A", t.priority)
        assertEquals(listOf("car"), t.projects)
        assertEquals("2026-12-09", t.due)
        assertEquals("2026-12-11", l.done[0].completed)
    }

    @Test fun missingMembersReadAsEmpty() {
        val l = TodoJson.listing("""{"todos":[{"id":"a1","text":"x"},{"text":"no id"}]}""")
        assertEquals(1, l.open.size)
        assertEquals(Todo("a1", text = "x"), l.open[0])
        assertEquals("", l.rev)
    }

    @Test(expected = TodoJson.Bad::class) fun notTheContractThrows() { TodoJson.listing("""{"error":"boom"}""") }

    @Test(expected = TodoJson.Bad::class) fun notJsonThrows() { TodoJson.listing("<html>502</html>") }

    @Test fun oneTodoReply() {
        val t = TodoJson.one("""{"todo":{"id":"n3w1","done":false,"priority":"B","created":"2026-12-11","completed":"","text":"Buy stamps","projects":[],"contexts":[],"due":""}}""")
        assertEquals("n3w1", t.id)
        assertEquals("B", t.priority)
    }

    @Test fun errorReply() {
        assertEquals("no such todo", TodoJson.error("""{"error":"no such todo"}"""))
        assertNull(TodoJson.error("""{"todo":{}}"""))
        assertNull(TodoJson.error("nope"))
    }

    @Test fun addBodyCarriesPriorityOnlyWhenSet() {
        assertEquals("""{"text":"x"}""", TodoJson.addBody("x", ""))
        assertTrue(TodoJson.addBody("x", "A").contains("\"priority\":\"A\""))
    }

    @Test fun aTodoSurvivesTheCacheRoundTrip() {
        val t = Todo("a1", true, "A", "2026-12-01", "2026-12-11", "x +p @c due:2026-12-12", listOf("p"), listOf("c"), "2026-12-12")
        assertEquals(listOf(t), TodoJson.todos(TodoJson.todos(listOf(t))))
    }
}
