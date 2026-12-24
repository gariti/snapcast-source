package com.lattice.app

import com.lattice.app.SessProtocol.Err
import com.lattice.app.SessProtocol.Key
import com.lattice.app.SessProtocol.Reply
import com.lattice.app.Sessions.Row
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SessionsTest {
    private var now = 1_000L
    private lateinit var st: Sessions
    private val sent = ArrayList<Map<String, Any?>>()
    private val a = Key("", "alpha")

    @Before fun setUp() {
        now = 1_000L
        st = Sessions(clock = { now })
        sent.clear()
    }

    private fun connect(ok: Boolean = true) { st.onConnected { sent.add(it); ok } }
    private fun last(op: String) = sent.last { it["op"] == op }
    private fun id(m: Map<String, Any?>) = m["id"] as Long
    private fun reply(id: Long, vararg kv: Pair<String, Any?>) = st.onFrame(mapOf("t" to "sessr", "id" to id, "ok" to true) + kv)
    private fun ev(k: Key, name: String, vararg kv: Pair<String, Any?>) = st.onFrame(mapOf("t" to "sesse", "ev" to name, "b" to k.b, "s" to k.s) + kv)
    private fun item(k: Key, seq: Long, kind: String = "agent", text: String = "t$seq", id: String? = null) =
        ev(k, "item", "seq" to seq, "fresh" to false, "item" to (mapOf("kind" to kind, "text" to text) + (if (id != null) mapOf("id" to id) else emptyMap())))
    private fun seqs(k: Key) = st.transcript(k).value.items.map { it.first }

    private fun sess(name: String, state: String, at: Long) = mapOf("session" to name, "state" to state, "at" to at)
    private fun sessions(vararg s: Map<String, Any?>, b: String = "") =
        st.onFrame(mapOf("t" to "sesse", "ev" to "sessions", "voice" to true,
            "brokers" to listOf(mapOf("b" to b, "host" to "fw", "ok" to true, "sessions" to s.toList()))))

    private fun attachOk(k: Key, more: Boolean = false, reset: Boolean = false) {
        st.attach(k)
        reply(id(last("attach")), "seq" to 0L, "first" to 0L, "more" to more, "reset" to reset)
    }

    // ---- the pager ------------------------------------------------------------

    @Test fun pagerOrder() {
        sessions(
            sess("r-old", "ready", 1), sess("w", "writing", 5), sess("n", "needs-you", 1), sess("r-new", "ready", 9),
            sess("s", "starting", 7), sess("zz", "stopped", 99), sess("e", "ended", 99), sess("f", "failed", 99),
            sess("tie-b", "ready", 3), sess("tie-a", "ready", 3),
        )
        assertTrue(st.voice.value)
        assertEquals(listOf("n", "s", "w", "r-new", "tie-a", "tie-b", "r-old"), st.pages(false).map { it.name })
    }

    @Test fun frozenPagerKeepsItsOrder() {
        sessions(sess("a", "ready", 1), sess("b", "ready", 2), sess("c", "ready", 3))
        assertEquals(listOf("c", "b", "a"), st.pages(false).map { it.name })
        // a needs you now, b went to sleep, d is new
        sessions(sess("a", "needs-you", 10), sess("b", "stopped", 2), sess("c", "ready", 3), sess("d", "needs-you", 11))
        assertEquals(listOf("c", "a", "d"), st.pages(true).map { it.name })
        assertEquals(listOf("d", "a", "c"), st.pages(false).map { it.name })
    }

    @Test fun stateEventPatchesTheList() {
        sessions(sess("alpha", "ready", 1), sess("beta", "ready", 2))
        ev(a, "state", "state" to "needs-you")
        assertEquals("alpha", st.pages(false).first().name)
        assertEquals("needs-you", st.transcript(a).value.state)
    }

    // ---- requests -------------------------------------------------------------

    @Test fun idsStartAtOneAndRepliesMatchById() {
        connect()
        assertEquals(1L, id(last("list")))
        reply(1, "brokers" to listOf(mapOf("b" to "", "host" to "fw", "ok" to true, "sessions" to listOf(sess("alpha", "ready", 1)))), "voice" to false)
        assertEquals("alpha", st.brokers.value.single().sessions.single().name)
        val got = ArrayList<Reply>()
        st.wake(a) { got.add(it) }
        st.stop(a) { got.add(it) }
        assertEquals(listOf(2L, 3L), sent.drop(1).map { id(it) })
        st.onFrame(mapOf("t" to "sessr", "id" to 3L, "ok" to false, "err" to "busy", "msg" to "no"))
        assertEquals(Err.Busy, got.single().err)
        reply(2)
        assertTrue(got[1].ok)
        assertEquals(0, st.pendingCount.value)
        // a stray reply is swallowed
        assertTrue(reply(99))
    }

    @Test fun timeoutFailsWithTime() {
        connect()
        reply(1)
        var r: Reply? = null
        st.interrupt(a) { r = it }
        now += 14_999; st.tick(); assertNull(r)
        assertEquals(now + 1, st.nextDeadline())
        now += 1; st.tick()
        assertEquals(Err.Time, r!!.err)
        assertEquals(0, st.pendingCount.value)
    }

    @Test fun noLinkFailsAtOnce() {
        var r: Reply? = null
        st.wake(a) { r = it }
        assertEquals(Err.Link, r!!.err)
        connect(ok = false)
        r = null
        st.wake(a) { r = it }
        assertEquals(Err.Link, r!!.err)
    }

    @Test fun putOverLimitIsBigLocally() {
        connect()
        var err: Err? = null
        st.put(a, "x", "image/jpeg", ByteArray(SessProtocol.PUT_MAX + 1)) { r, _ -> err = r.err }
        assertEquals(Err.Big, err)
        assertTrue(sent.none { it["op"] == "put" })
        var ref: String? = null
        st.put(a, "x", "image/jpeg", ByteArray(10)) { _, rf -> ref = rf }
        reply(id(last("put")), "ref" to "r1")
        assertEquals("r1", ref)
    }

    // ---- reconnect ------------------------------------------------------------

    @Test fun dropFailsPendingAndReconnectReattachesFromLastSeq() {
        connect()
        attachOk(a)
        item(a, 10); item(a, 11); item(a, 12)
        var r: Reply? = null
        st.prompt(a, "hi") { r = it }
        st.onDisconnected()
        assertEquals(Err.Link, r!!.err)
        assertFalse(st.transcript(a).value.attached)
        sent.clear()
        connect()
        assertEquals(1L, id(sent.first()))
        val at = last("attach")
        assertEquals(12L, at["from"])
        assertEquals("alpha", at["s"])
        reply(id(at), "seq" to 14L, "first" to 13L, "more" to false, "reset" to false)
        assertTrue(st.transcript(a).value.attached)
        item(a, 13)
        assertEquals(listOf(10L, 11L, 12L, 13L), seqs(a))
    }

    @Test fun resetReplyDropsWhatWeHeld() {
        connect()
        attachOk(a)
        item(a, 10); item(a, 11)
        st.onDisconnected(); sent.clear(); connect()
        reply(id(last("attach")), "seq" to 900L, "first" to 841L, "more" to true, "reset" to true)
        assertTrue(seqs(a).isEmpty())
        assertTrue(st.transcript(a).value.hasMore)
        item(a, 841)
        assertEquals(listOf(841L), seqs(a))
    }

    @Test fun attachCapIsFourLeastRecentGoes() {
        connect()
        val ks = (1..5).map { Key("", "s$it") }
        ks.take(4).forEach { attachOk(it) }
        st.attach(ks[0]) // touch: s1 is now the most recent
        assertEquals(4, sent.count { it["op"] == "attach" })
        attachOk(ks[4])
        assertEquals("s2", last("detach")["s"])
        assertEquals(listOf("s3", "s4", "s1", "s5"), st.attached().map { it.s })
        st.attachOnly(listOf(ks[4], ks[0]))
        assertEquals(setOf("s5", "s1"), st.attached().map { it.s }.toSet())
    }

    @Test fun detachedEventLetsGo() {
        connect()
        attachOk(a)
        ev(a, "detached", "why" to "ended")
        assertFalse(st.transcript(a).value.attached)
        assertEquals("ended", st.transcript(a).value.detachedWhy)
        assertTrue(st.attached().isEmpty())
        st.onDisconnected(); sent.clear(); connect()
        assertTrue(sent.none { it["op"] == "attach" })
    }

    @Test fun brokerDetachIsRetriedWithBackoff() {
        connect()
        attachOk(a)
        ev(a, "detached", "why" to "broker")
        assertEquals(listOf(a), st.attached())
        assertEquals(1, st.retrying.value)
        sent.clear()
        st.retryDue(); assertTrue(sent.none { it["op"] == "attach" }) // 3 s not up yet
        now += 3_000; st.retryDue()
        assertEquals(1, sent.count { it["op"] == "attach" })
        now += 1_000; st.retryDue() // next try is 6 s out
        assertEquals(1, sent.count { it["op"] == "attach" })
        reply(id(last("attach")), "seq" to 0L, "first" to 0L, "more" to false, "reset" to false)
        assertTrue(st.transcript(a).value.attached)
        assertEquals(0, st.retrying.value)
        now += 60_000; st.retryDue()
        assertEquals(1, sent.count { it["op"] == "attach" })
    }

    @Test fun brokerRetryGivesUp() {
        connect()
        attachOk(a)
        ev(a, "detached", "why" to "broker")
        repeat(Sessions.RETRY_MAX + 2) { now += 40_000; st.retryDue() }
        assertEquals(Sessions.RETRY_MAX, sent.count { it["op"] == "attach" } - 1)
        assertEquals(0, st.retrying.value)
    }

    @Test fun agentAsksComeGoAndAreAnswered() {
        connect()
        attachOk(a)
        fun ask(key: String, at: Double) = ev(a, "ask", "ask" to mapOf("key" to key, "what" to "Q $key", "at" to at))
        ask("k2", 2.0); ask("k1", 1.0); ask("k2", 2.0)  // a repeat (every attach resends) is one row
        assertEquals(listOf("k1", "k2"), st.transcript(a).value.asks.map { it.key })
        ev(a, "askGone", "key" to "k1", "why" to "answered")
        assertEquals(listOf("k2"), st.transcript(a).value.asks.map { it.key })
        // Answering sends the word; the row leaves on the ok.
        var got: SessProtocol.Reply? = null
        st.answerAsk(a, "k2", "later") { got = it }
        val m = last("answerAsk")
        assertEquals(mapOf("key" to "k2", "answer" to "later", "b" to a.b, "s" to a.s), m.filterKeys { it in setOf("key", "answer", "b", "s") })
        assertEquals(1, st.transcript(a).value.asks.size)
        reply(id(m))
        assertTrue(got!!.ok)
        assertTrue(st.transcript(a).value.asks.isEmpty())
        // A refused answer keeps the row and hands back the desk's sentence.
        ask("k3", 3.0)
        st.answerAsk(a, "k3", "yes") { got = it }
        st.onFrame(mapOf("t" to "sessr", "id" to id(last("answerAsk")), "ok" to false, "err" to "busy", "msg" to "That question is no longer waiting."))
        assertEquals("That question is no longer waiting.", got!!.msg)
        assertEquals(listOf("k3"), st.transcript(a).value.asks.map { it.key })
        // A re-attach starts the set over: the relay resends what is still pending.
        st.onDisconnected(); connect()
        reply(id(last("attach")), "seq" to 0L, "first" to 0L, "more" to false, "reset" to false)
        assertTrue(st.transcript(a).value.asks.isEmpty())
    }

    // ---- transcript -----------------------------------------------------------

    @Test fun itemsInsertReplaceAndDelta() {
        item(a, 2); item(a, 1); item(a, 3)
        assertEquals(listOf(1L, 2L, 3L), seqs(a))
        item(a, 2, text = "two")
        assertEquals("two", st.transcript(a).value.items[1].second.text)
        ev(a, "delta", "seq" to 3L, "text" to "+more")
        assertEquals("t3+more", st.transcript(a).value.items[2].second.text)
        // a delta for an item we never saw makes a provisional agent item
        ev(a, "delta", "seq" to 9L, "text" to "hello")
        val p = st.transcript(a).value.items.last()
        assertEquals(9L, p.first); assertEquals("hello", p.second.text); assertEquals(SessProtocol.Kind.Agent, p.second.kind)
        item(a, 9, text = "hello world")
        assertEquals(4, seqs(a).size)
        assertEquals("hello world", st.transcript(a).value.items.last().second.text)
    }

    @Test fun replacementByIdKeepsItsPlace() {
        item(a, 1, kind = "tool", id = "tc1", text = "")
        item(a, 2)
        item(a, 3, kind = "tool", id = "tc1", text = "done")
        assertEquals(listOf(3L, 2L), seqs(a))
        assertEquals("done", st.transcript(a).value.items[0].second.text)
    }

    @Test fun rewoundAndInfo() {
        (1L..5L).forEach { item(a, it) }
        ev(a, "rewound", "item" to 3L)
        assertEquals(listOf(1L, 2L, 3L), seqs(a))
        ev(a, "rewound")
        assertTrue(seqs(a).isEmpty())
        ev(a, "info", "info" to mapOf("model" to "opus"))
        ev(a, "info", "info" to mapOf("acpMode" to "plan"))
        assertEquals(mapOf("model" to "opus", "acpMode" to "plan"), st.transcript(a).value.info)
    }

    @Test fun capsAtSixHundredDroppingOldest() {
        (1L..605L).forEach { item(a, it) }
        val t = st.transcript(a).value
        assertEquals(600, t.items.size)
        assertEquals(6L, t.items.first().first)
        assertTrue(t.hasMore)
    }

    @Test fun toolRunsFold() {
        item(a, 1, kind = "user")
        item(a, 2, kind = "tool"); item(a, 3, kind = "tool"); item(a, 4, kind = "tool")
        item(a, 5, kind = "agent")
        item(a, 6, kind = "tool")
        item(a, 7, kind = "agent")
        val rows = st.transcript(a).value.rows
        assertEquals(5, rows.size)
        val run = rows[1] as Row.ToolRun
        assertEquals(3, run.count); assertEquals(2L, run.firstSeq)
        assertTrue(rows[3] is Row.One)
        assertEquals(6L, (rows[3] as Row.One).seq)
    }

    @Test fun morePaging() {
        connect()
        attachOk(a, more = true)
        item(a, 100); item(a, 101)
        st.loadMore(a)
        val m = last("more")
        assertEquals(100L, m["before"])
        assertTrue(st.transcript(a).value.loading)
        st.loadMore(a) // ignored while loading
        assertEquals(1, sent.count { it["op"] == "more" })
        reply(id(m), "items" to listOf(
            mapOf("seq" to 98L, "item" to mapOf("kind" to "user", "text" to "q")),
            mapOf("seq" to 99L, "item" to mapOf("kind" to "agent", "text" to "a")),
        ), "more" to false)
        val t = st.transcript(a).value
        assertEquals(listOf(98L, 99L, 100L, 101L), t.items.map { it.first })
        assertFalse(t.loading); assertFalse(t.hasMore)
        st.loadMore(a) // nothing older
        assertEquals(1, sent.count { it["op"] == "more" })
    }

    @Test fun moreFailureClearsLoading() {
        connect()
        attachOk(a, more = true)
        item(a, 100)
        st.loadMore(a)
        now += 15_000; st.tick()
        assertFalse(st.transcript(a).value.loading)
        assertTrue(st.transcript(a).value.hasMore)
    }

    @Test fun drafts() {
        assertEquals("", st.draft(a))
        st.setDraft(a, "half a thought")
        assertEquals("half a thought", st.draft(a))
        st.setDraft(a, "")
        assertEquals("", st.draft(a))
    }

    @Test fun otherFramesAreNotOurs() {
        assertFalse(st.onFrame(mapOf("t" to "desk")))
    }

    @Test fun aPictureIsAskedForByItemAndPlaceNeverByPath() {
        connect()
        var got: SessProtocol.PictureReply? = null
        st.picture(a, 7, 1, 196608) { _, p -> got = p }
        val m = last("picture")
        assertEquals(setOf("t", "id", "op", "b", "s", "item", "index", "offset"), m.keys)
        assertEquals(7L, m["item"]); assertEquals(1L, m["index"]); assertEquals(196608L, m["offset"])
        st.onFrame(mapOf("t" to "sessr", "id" to m["id"], "ok" to true, "size" to 200000L, "offset" to 196608L, "eof" to true, "data" to ByteArray(3)))
        assertEquals(true, got!!.eof); assertEquals(200000L, got!!.size); assertEquals(null, got!!.mime)
        st.image(a, 7, 0) { _, _ -> }
        assertFalse("edge" in last("image"))   // an old desk gets the frame it always got
    }
}
