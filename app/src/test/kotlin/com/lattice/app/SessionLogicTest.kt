package com.lattice.app

import com.lattice.app.SessProtocol.Broker
import com.lattice.app.SessProtocol.FieldOption
import com.lattice.app.SessProtocol.FormField
import com.lattice.app.SessProtocol.Item
import com.lattice.app.SessProtocol.Key
import com.lattice.app.SessProtocol.QuestionOption
import com.lattice.app.SessionLogic.Band
import com.lattice.app.SessionLogic.Btn
import com.lattice.app.SessionLogic.ListRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionLogicTest {
    // ---- the bottom band ----

    @Test fun lowerRightFollowsTheFieldAndTheTurn() {
        assertEquals(Band(Btn.Dictate, Btn.Converse), SessionLogic.band(fieldEmpty = true, state = "ready", voice = true, dictating = false))
        assertEquals(Band(Btn.Send, Btn.Converse), SessionLogic.band(false, "ready", true, false))
        assertEquals(Band(Btn.Stop, Btn.Converse), SessionLogic.band(true, "writing", true, false))
        assertEquals(Band(Btn.Send, Btn.Stop), SessionLogic.band(false, "writing", true, false))
    }

    @Test fun dictatingLightsDictateAlone() {
        assertEquals(Band(Btn.Dictate, null, rightLive = true), SessionLogic.band(false, "writing", true, true))
    }

    @Test fun voiceOffSaysSoAndDropsConverse() {
        assertEquals(Band(Btn.VoiceOff, null), SessionLogic.band(true, "ready", false, false))
        assertEquals(Band(Btn.Send, null), SessionLogic.band(false, "ready", false, false))
        assertEquals(Band(Btn.Stop, null), SessionLogic.band(true, "writing", false, false))
    }

    @Test fun everyBandStateHasItsIconAndWords() {
        fun icons(b: Band) = listOf(b.left, b.right).map { it?.let { x -> x.icon to x.description } }
        assertEquals(listOf("graphic_eq" to "Start conversation", "mic" to "Dictate"), icons(SessionLogic.band(true, "ready", true, false)))
        assertEquals(listOf("graphic_eq" to "Start conversation", "arrow_upward" to "Send"), icons(SessionLogic.band(false, "ready", true, false)))
        assertEquals(listOf("graphic_eq" to "Start conversation", "stop" to "Stop the agent"), icons(SessionLogic.band(true, "writing", true, false)))
        assertEquals(listOf("stop" to "Stop the agent", "arrow_upward" to "Send"), icons(SessionLogic.band(false, "writing", true, false)))
        assertEquals(listOf(null, "mic" to "Dictate"), icons(SessionLogic.band(true, "ready", true, true)))
        assertTrue(SessionLogic.band(true, "ready", true, true).rightLive)
        // Voice off is words, not a picture.
        assertEquals(listOf(null, null to "Voice is off on the desk"), icons(SessionLogic.band(true, "ready", false, false)))
        // The conversation strip: the same waveform, lit, ends it.
        val conv = SessionLogic.convBand()
        assertEquals(listOf(null, "graphic_eq" to "End conversation"), icons(conv))
        assertTrue(conv.rightLive)
        assertEquals("add_photo_alternate" to "Add a picture", SessionLogic.Btn.AddPicture.let { it.icon to it.description })
        assertEquals("attach_file" to "Attach a picture or file", SessionLogic.Btn.Attach.let { it.icon to it.description })
    }

    @Test fun theListBandStartsWithTheArrow() {
        assertEquals(Band(Btn.Dictate, null), SessionLogic.listBand(true, true, false))
        assertEquals(Band(Btn.Start, null), SessionLogic.listBand(false, true, false))
        assertEquals("arrow_upward" to "Start session", Btn.Start.icon to Btn.Start.description)
        assertEquals(Band(null, null), SessionLogic.listBand(true, false, false))
        assertEquals(Band(Btn.Dictate, null, rightLive = true), SessionLogic.listBand(false, true, true))
    }

    // ---- needs you ----

    private fun item(vararg kv: Pair<String, Any?>) = Item(mapOf(*kv))

    @Test fun yesLabelIsOnlyACappedCaption() {
        assertNull(SessionLogic.yesRuns(null))
        assertNull(SessionLogic.yesRuns("  "))
        assertNull(SessionLogic.yesRuns("Yes"))
        assertEquals("Later", SessionLogic.yesRuns("Later"))   // shown as "Yes runs: Later", never on the button
        assertEquals("Restart it now", SessionLogic.yesRuns(" Restart\n it   now "))
        val long = SessionLogic.yesRuns("x".repeat(200))!!
        assertEquals(60, long.length)
        assertTrue(long.endsWith("…"))
    }

    @Test fun pendingAskIsTheNewestUnanswered() {
        val items = listOf(
            1L to item("kind" to "question", "id" to "q1", "answered" to "allow_once"),
            2L to item("kind" to "form", "id" to "f1"),
            3L to item("kind" to "agent", "text" to "hi"),
        )
        assertEquals("f1", SessionLogic.pendingAsk(items)?.second?.id)
        assertNull(SessionLogic.pendingAsk(items.take(1)))
    }

    @Test fun allowOnceEndsUpLowerRight() {
        val opts = listOf(
            QuestionOption("a", "Allow once", "allow_once"), QuestionOption("r", "Reject", "reject_once"),
            QuestionOption("w", "Always", "allow_always"),
        )
        assertEquals(listOf("r", "w", "a"), SessionLogic.questionButtons(opts).map { it.id })
    }

    // ---- a form ----

    private fun choice(key: String, required: Boolean = true, other: String? = null) = FormField(
        key, "choice", "Pick $key", null, required,
        listOf(FieldOption("x", "X", null, null), FieldOption("y", "Y", null, null)), other, null,
    )

    @Test fun stepsOneQuestionAtATime() {
        var f = SessionLogic.FormSteps(listOf(choice("question_0", other = "question_0_custom"), choice("question_1")))
        assertEquals("question_0", f.current?.key)
        assertFalse(f.canNext)
        assertFalse(f.isLast)
        f = f.pick("x").pick("y")                   // single choice: the last pick wins
        assertTrue(f.picked("y")); assertFalse(f.picked("x"))
        assertTrue(f.canNext)
        f = f.next()
        assertTrue(f.isLast)
        f = f.typeOther("z")                        // no otherKey on this field: Other text alone answers it
        assertTrue(f.canNext)
        f = f.next()
        assertTrue(f.done)
        assertEquals(mapOf("question_0" to "y"), f.content())
        assertEquals("accept", f.action())
    }

    @Test fun otherTextGoesUnderOtherKey() {
        val f = SessionLogic.FormSteps(listOf(choice("q", other = "q_custom"))).pick("x").typeOther("more")
        assertEquals(mapOf("q" to "x", "q_custom" to "more"), f.content())
    }

    @Test fun multiTogglesAndSkipDrops() {
        val multi = FormField("m", "multi", null, null, false, listOf(FieldOption("a", "A", null, null), FieldOption("b", "B", null, null)), null, null)
        var f = SessionLogic.FormSteps(listOf(multi, choice("c", required = false)))
        f = f.pick("a").pick("b").pick("a")
        assertEquals(mapOf("m" to listOf("b")), f.content())
        f = f.next().pick("x").skip()
        assertTrue(f.done)
        assertEquals(mapOf("m" to listOf("b")), f.content())
    }

    @Test fun skippingEverythingDeclines() {
        val f = SessionLogic.FormSteps(listOf(choice("a", required = false))).skip()
        assertEquals("decline", f.action())
    }

    @Test fun textNumberAndBoolean() {
        val f = SessionLogic.FormSteps(listOf(
            FormField("n", "number", null, null, true, emptyList(), null, null),
            FormField("t", "text", null, null, true, emptyList(), null, null),
        ))
        assertEquals(mapOf("n" to 42L, "t" to "hi"), f.typeText("42").next().typeText("hi").content())
        assertEquals(1, f.back().index + 1)
    }

    // ---- the list ----

    private fun s(b: String, n: String, state: String, at: Long, windowed: Boolean = false, asks: Long = 0) =
        SessProtocol.parseSession(b, mapOf("session" to n, "title" to n, "state" to state, "at" to at, "windowed" to windowed, "asks" to asks))

    private fun shape(rows: List<ListRow>) = rows.map {
        when (it) {
            is ListRow.Heading -> "#${it.sect}:${it.count}"
            is ListRow.Row -> (if (it.windowed) "[]" else "") + (if (it.dim) "~" else "") + it.session.name + (it.host?.let { h -> "@$h" } ?: "")
            is ListRow.Empty -> "-" + (if (it.nothingRunning) "nothing" else "none-open")
            is ListRow.Folded -> "+${it.count}" + (if (it.open) "v" else "")
            is ListRow.Down -> "!${it.host}"
        }
    }

    @Test fun listsAsTheDrawerDoes() {
        val brokers = listOf(
            Broker("", "framework", true, null, listOf(
                s("", "ready1", "ready", 50, windowed = true), s("", "write", "writing", 10), s("", "need", "needs-you", 5, windowed = true),
                s("", "asker", "ready", 60, asks = 1),
                s("", "z1", "stopped", 100), s("", "z3", "stopped", 200),
                s("", "e1", "ended", 300), s("", "e2", "ended", 290), s("", "e3", "failed", 280), s("", "e4", "ended", 1), s("", "e5", "ended", 2),
            )),
            Broker("v3", "v3", true, null, listOf(s("v3", "a", "ready", 1), s("v3", "card", "writing", 2, windowed = true))),
            Broker("home-services", "home-services", false, "no socket", emptyList()),
        )
        assertEquals(listOf(
            "#Needs:2", "[]need", "asker",
            "#Open:3", "[]need", "[]card@v3", "[]ready1",
            // Most recently active first: asker (60) above write (10), writing or not.
            "#NotOpen:3", "asker", "write", "a@v3",
            "#Stopped:2", "~z3", "~z1",
            "#Recent:-1", "~e1", "~e2", "~e3", "+2",
            "!home-services",
        ), shape(SessionLogic.listRows(brokers, olderOpen = false)))
        assertEquals(listOf("~e1", "~e2", "~e3", "~e5", "~e4", "+2v"),
            shape(SessionLogic.listRows(brokers, olderOpen = true)).dropWhile { it != "~e1" }.dropLast(1))
    }

    @Test fun openIsAlwaysThere() {
        val bg = listOf(Broker("", "framework", true, null, listOf(s("", "w", "writing", 1))))
        assertEquals(listOf("#Open:0", "-none-open", "#NotOpen:1", "w"), shape(SessionLogic.listRows(bg, false)))
        val none = listOf(Broker("", "framework", true, null, listOf(s("", "e", "ended", 1))))
        assertEquals(listOf("#Open:0", "-nothing", "#Recent:-1", "~e"), shape(SessionLogic.listRows(none, false)))
        // A desk from before `windowed`: nothing is open, nothing is lost.
        val old = SessProtocol.parseSession("", mapOf("session" to "x", "state" to "ready"))
        assertEquals(SessionLogic.Sect.NotOpen, SessionLogic.sectOf(old))
    }

    /** 2026-12-19: every column on the desk showed an ended session, and Open said none was open. */
    @Test fun anEndedSessionWithAColumnUpIsOpen() {
        val desk = listOf(Broker("", "framework", true, null, listOf(
            s("", "col1", "ended", 300, windowed = true), s("", "col2", "failed", 200, windowed = true),
            s("", "gone", "ended", 100), s("", "w", "writing", 50),
        )))
        assertEquals(listOf(
            "#Open:2", "[]~col1", "[]~col2",   // under Open, with the monitor, dim as ended rows are
            "#NotOpen:1", "w",
            "#Recent:-1", "~gone",              // and not under Recent as well
        ), shape(SessionLogic.listRows(desk, olderOpen = false)))
    }

    @Test fun ageInWords() {
        assertEquals("now", SessionLogic.age(1000, 990))
        assertEquals("2 min", SessionLogic.age(1000, 1000 - 150))
        assertEquals("1 h", SessionLogic.age(10_000, 10_000 - 3700))
        assertEquals("yesterday", SessionLogic.age(200_000, 200_000 - 90_000))
        assertEquals("3 d", SessionLogic.age(400_000, 400_000 - 3 * 86_400))
        assertEquals("", SessionLogic.age(1000, 0))
    }

    @Test fun stateWords() {
        assertEquals("needs you", SessionLogic.stateWord("needs-you"))
        assertEquals("stopped", SessionLogic.stateWord("stopped"))
        assertEquals("writing", SessionLogic.stateWord("writing"))
    }

    // ---- pages ----

    @Test fun pageKeysSurviveAndFallBackToTheList() {
        val pages = listOf(Key("", "a"), Key("v3", "b"))
        assertEquals(SessionLogic.LIST, SessionLogic.indexOf(null, pages))
        assertEquals(SessionLogic.DESK, SessionLogic.indexOf("desk", pages))
        assertEquals(SessionLogic.TODO, SessionLogic.indexOf("todo", pages))
        assertEquals("todo", SessionLogic.pageKey(SessionLogic.TODO, pages))
        assertEquals(SessionLogic.FIRST + 1, SessionLogic.indexOf(SessionLogic.pageKey(SessionLogic.FIRST + 1, pages), pages))
        assertEquals(3, SessionLogic.indexOf(SessionLogic.pageKey(3, pages), pages))
        assertEquals(SessionLogic.LIST, SessionLogic.indexOf("s:/gone", pages))
    }

    @Test fun attachesThePageAndItsNeighboursAtMostFour() {
        val pages = (0 until 8).map { Key("", "s$it") }
        assertEquals(listOf("s3", "s2", "s4", "s5"), SessionLogic.attachKeys(SessionLogic.FIRST + 3, pages).map { it.s })
        assertEquals(listOf("s0", "s1"), SessionLogic.attachKeys(SessionLogic.LIST, pages).map { it.s })   // on the list: the first sessions
        assertEquals(listOf("s7", "s6"), SessionLogic.attachKeys(SessionLogic.FIRST + 7, pages).map { it.s })
    }

    // ---- deep links: what an intent may do -------------------------------------

    private val known = listOf(Key("b1", "alpha"), Key("b1", "beta"), Key("b2", "beta"))
    private fun req(s: String?, conv: Boolean, trusted: Boolean) = SessionLogic.OpenRequest(s, conv, trusted)

    @Test fun anUntrustedIntentOnlyNavigatesAndNeverConverses() {
        assertEquals(SessionLogic.Open.Page(Key("b1", "alpha"), false), SessionLogic.open(req("b1/alpha", true, false), null, known, true))
        // Converse alone from outside: nothing at all (no last-page fallback, no mic).
        assertEquals(SessionLogic.Open.Nothing, SessionLogic.open(req(null, true, false), "s:b1/alpha", known, true))
    }

    @Test fun theTrustedTileOpensTheLastPageConversing() {
        assertEquals(SessionLogic.Open.Page(Key("b1", "alpha"), true), SessionLogic.open(req(null, true, true), "s:b1/alpha", known, true))
        assertEquals(SessionLogic.Open.Nothing, SessionLogic.open(req(null, true, true), "list", known, true))
    }

    @Test fun anUnknownOrAmbiguousSessionOpensTheList() {
        assertEquals(SessionLogic.Open.List, SessionLogic.open(req("b9/nope", false, false), null, known, true))
        assertEquals(SessionLogic.Open.List, SessionLogic.open(req("beta", false, true), null, known, true))     // two brokers have one
        assertEquals(SessionLogic.Open.Page(Key("b1", "alpha"), false), SessionLogic.open(req("alpha", false, true), null, known, true))
        assertEquals(SessionLogic.Open.List, SessionLogic.open(req("x".repeat(300), false, false), null, known, true))
    }

    @Test fun itWaitsForTheListAndIgnoresNoRequest() {
        assertEquals(SessionLogic.Open.Wait, SessionLogic.open(req("b1/alpha", false, false), null, known, false))
        assertEquals(SessionLogic.Open.Nothing, SessionLogic.open(null, "s:b1/alpha", known, true))
    }

    // ---- what the New session form starts on ----------------------------------

    private fun pills(last: Map<String, String>, repos: List<String> = listOf("workspace", "notes")) = SessProtocol.Pills(
        repos,
        listOf(SessProtocol.Host("", "desk", true), SessProtocol.Host("v3", "v3", false)),
        listOf(SessProtocol.Harness("codex", listOf("gpt"), "gpt"), SessProtocol.Harness("claude", listOf("opus", "haiku"), "opus")),
        last,
    )

    @Test fun aFirstSessionStartsOnTheFirstRepoNotOnNothing() {
        val none = mapOf("repo" to "", "host" to "", "harness" to "", "model" to "")
        val want = SessionLogic.StartPick("workspace", "", "claude", "opus")
        assertEquals(want, SessionLogic.startPick(pills(none), null, null, null, null))
        assertEquals(want, SessionLogic.startPick(pills(emptyMap()), null, null, null, null))
    }

    @Test fun theLastPickIsKeptOnlyWhileItIsOffered() {
        val last = mapOf("repo" to "notes", "host" to "", "harness" to "claude", "model" to "haiku")
        assertEquals(SessionLogic.StartPick("notes", "", "claude", "haiku"), SessionLogic.startPick(pills(last), null, null, null, null))
        val gone = mapOf("repo" to "deleted", "host" to "v3", "harness" to "pi", "model" to "old")
        assertEquals(SessionLogic.StartPick("workspace", "", "claude", "opus"), SessionLogic.startPick(pills(gone), null, null, null, null))
        assertEquals(SessionLogic.StartPick("workspace", "", "codex", "gpt"), SessionLogic.startPick(pills(last), "workspace", "", "codex", "gpt"))
        assertEquals("", SessionLogic.startPick(pills(last, emptyList()), null, null, null, null).repo)
    }
}
