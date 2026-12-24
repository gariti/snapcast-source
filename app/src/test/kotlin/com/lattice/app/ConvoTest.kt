package com.lattice.app

import com.lattice.app.SessProtocol.Item
import com.lattice.app.Sessions.Row
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConvoTest {
    private var seq = 0L
    private fun e(kind: String, vararg kv: Pair<String, Any?>): Pair<Long, Item> = ++seq to Item(mapOf("kind" to kind, "id" to "$kind$seq") + kv)
    private fun step(tk: String, title: String, vararg kv: Pair<String, Any?>) = e("tool", "toolKind" to tk, "title" to title, "status" to "completed", *kv)

    @Test fun aHelpersWorkIsOnlyInItsOwnView() {
        val items = listOf(e("user"), e("subagent", "agent" to "a1"), e("brief", "parent" to "a1"), e("tool", "parent" to "a1"), e("agent", "parent" to "a1"), e("agent"))
        assertEquals(listOf("user", "subagent", "agent"), Convo.rows(items).map { (it as Row.One).item.kindName })
        assertEquals(listOf("brief", "tool", "agent"), Convo.rows(items, "a1").map { (it as Row.One).item.kindName })
    }

    @Test fun aThoughtBetweenStepsDoesNotSplitTheRunButOneAfterItIsItsOwn() {
        val rows = Convo.rows(listOf(step("read", "Read a"), e("thought"), step("execute", "ls"), e("thought"), e("agent")))
        val run = rows[0] as Row.ToolRun
        assertEquals(3, run.items.size); assertEquals(2, run.count)
        assertEquals(listOf("thought", "agent"), rows.drop(1).map { (it as Row.One).item.kindName })
    }

    @Test fun aFormsOwnToolCallIsNotDrawn() {
        val rows = Convo.rows(listOf(e("tool", "id" to "tc"), e("form", "toolCallId" to "tc")))
        assertEquals(1, rows.size)
    }

    @Test fun summaryAndWhatAShutRunShows() {
        val s = listOf(step("edit", "Edit a.kt"), step("edit", "Edit a.kt"), step("execute", "ls"), step("read", "Read b"), step("execute", "x", "status" to "failed"), step("zz", "q"), step("search", "s"))
        assertEquals("Edited 1 file, ran 2 commands, read 1 file, searched 1 time, 1 other step, 1 failed", Convo.runSummary(s.map { it.second }))
        val run = Row.ToolRun(s)
        assertEquals(listOf(s[0], s[1], s[6]), Convo.shown(run, false))
        assertEquals(7, Convo.shown(run, true).size)
    }

    @Test fun stepLines() {
        val c = "/home/g/x"
        assertEquals("Run ls", Convo.stepLine("Run cd /home/g/x && ls", c))
        assertEquals("ls -a", Convo.stepLine("cd ~/x; ls -a", c))
        assertEquals("cd …-b && make", Convo.stepLine("cd \"/home/g/x-b\" && make", c))
        assertEquals("cd /tmp && make", Convo.stepLine("cd /tmp && make", c))
        assertEquals("Edit src/a.kt", Convo.drawnTitle(step("edit", "Edit /home/g/x/src/a.kt").second, c))
    }

    @Test fun diffs() {
        val d = Convo.diff("a\nb\nc\n", "a\nB\nc\nd\n")
        assertEquals(listOf("-b", "+B", " c", "+d"), d.map { "${it.mark}${it.text}" })
        assertEquals(listOf("+x"), Convo.diff("", "x\n").map { "${it.mark}${it.text}" })
        assertTrue(Convo.diff("a", "a").isEmpty())
        val big = Convo.Diff(null, Convo.diff("", (1..30).joinToString("\n")))
        assertEquals(30, big.added)
        assertEquals(10 to true, Convo.preview(big).let { it.first.size to it.second })
        assertEquals(1000, Convo.diff((1..500).joinToString("\n"), (501..1000).joinToString("\n")).size)
    }

    @Test fun words() {
        assertEquals("3 min 12 s", Convo.duration(192.0)); assertEquals("1 h 2 min", Convo.duration(3725.0)); assertEquals("", Convo.duration(0.2))
        assertEquals("Thought for 1 s", Convo.thought(Item(mapOf("kind" to "thought", "done" to true, "seconds" to 0.1))))
        assertEquals("Failed · exit 2 · 4 s", Convo.job(Item(mapOf("status" to "failed", "done" to true, "exitCode" to 2L, "seconds" to 4.0))))
        assertEquals("Done · 2 min 31 s", Convo.job(Item(mapOf("status" to "completed", "done" to true, "exitCode" to 0L, "seconds" to 151.3))))
        assertEquals("Working · 1 step · Read a.kt", Convo.helper(Item(mapOf("status" to "running", "count" to 1L, "activity" to "Read  a.kt"))))
        assertEquals("Done · 3 steps · 39 s", Convo.helper(Item(mapOf("status" to "done", "count" to 3L, "activity" to "x", "seconds" to 39.4))))
        assertEquals("Interrupted · What should Claude do instead?", Convo.notice(Item(mapOf("status" to "interrupted", "text" to "Interrupted")), "Claude"))
    }

    @Test fun answersReadAsTheyWereGiven() {
        val f = Item(mapOf("kind" to "form", "answered" to "accept", "fields" to listOf(
            mapOf("key" to "q0", "title" to "Triage", "options" to listOf(mapOf("value" to "v", "label" to "Mine")), "otherKey" to "q0_c"),
            mapOf("key" to "q1", "title" to "When"),
        ), "values" to mapOf("q0" to "v", "q0_c" to "but later")))
        assertEquals(listOf("Triage: Mine — but later", "When: skipped"), Convo.answers(f, "Claude"))
        assertEquals(listOf("Skipped by desk"), Convo.answers(Item(mapOf("kind" to "form", "answered" to "decline", "answeredBy" to "desk")), "Claude"))
        val q = Item(mapOf("kind" to "question", "answered" to "o1", "options" to listOf(mapOf("id" to "o1", "name" to "Allow")), "detail" to listOf(mapOf("command" to " rm x "))))
        assertEquals(listOf("Allow"), Convo.answers(q, "Claude")); assertEquals("rm x", Convo.questionCommand(q))
        val two = Item(mapOf("kind" to "question", "detail" to listOf(mapOf("type" to "text", "text" to "harmless"), mapOf("command" to "rm -rf x"), mapOf("command" to "ls"))))
        assertEquals("rm -rf x\n\nls\n\nharmless", Convo.questionCommand(two))
        assertTrue(Convo.fitsHeading("ls -la")); assertFalse(Convo.fitsHeading("ls\nrm x")); assertFalse(Convo.fitsHeading("a".repeat(200)))
    }

    @Test fun aQuestionFindsItsStep() {
        fun s(seq: Long, id: String, kind: String = "tool") = seq to Item(mapOf("id" to id, "kind" to kind))
        val items = listOf(s(1, "toolu_1"), s(2, "toolu_12"), s(3, "toolu_1", "agent"))
        fun q(id: String) = Convo.askedStep(items, Item(mapOf("id" to id, "kind" to "question")))?.first
        assertEquals(1L, q("q-toolu_1")); assertEquals(2L, q("q-toolu_12")); assertEquals(1L, q("q-toolu_1-109")); assertEquals(null, q("q-toolu_1-x")); assertEquals(null, q("q7"))
    }

    @Test fun restartOnlyOnTheNewestNoticeOfAStoppedAgent() {
        val n = Item(mapOf("kind" to "notice", "text" to "Crashed"))
        assertTrue(Convo.restartable(n, true, "failed")); assertFalse(Convo.restartable(n, false, "failed")); assertFalse(Convo.restartable(n, true, "ready"))
        assertFalse(Convo.restartable(Item(n.raw + ("status" to "event")), true, "ended"))
    }

    @Test fun picturesOfOneViewInOrderAndFoundAgainAfterAReplacement() {
        val a = e("agent", "images" to 2L, "text" to " hi ", "at" to 5L); val b = e("agent", "images" to 1L, "parent" to "h"); val c = 9L to Item(mapOf("kind" to "user", "images" to 1L))
        val items = listOf(a, b, c)
        assertEquals(listOf("${a.second.id}#0", "${a.second.id}#1", "seq:9#0"), Convo.pictures(items).map { it.key })
        assertEquals("hi", Convo.pictures(items)[0].caption)
        assertEquals(1, Convo.pictures(items, "h").size)
        assertEquals(77L, Convo.seqOf(listOf(77L to a.second), a.second.id!!)); assertEquals(9L, Convo.seqOf(items, "seq:9")); assertEquals(null, Convo.seqOf(items, "gone"))
    }

    @Test fun newRowsSinceYouScrolledAway() {
        assertEquals(2, Convo.newSince(listOf("a", "b", "c"), "a")); assertEquals(0, Convo.newSince(listOf("a"), "a")); assertEquals(0, Convo.newSince(listOf("a"), null))
    }
}
