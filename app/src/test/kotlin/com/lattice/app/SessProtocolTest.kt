package com.lattice.app

import com.lattice.app.SessProtocol.Err
import com.lattice.app.SessProtocol.Event
import com.lattice.app.SessProtocol.Key
import com.lattice.app.SessProtocol.Kind
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SessProtocolTest {
    private val k = Key("v3", "nightly")
    private fun base(id: Long, op: String) = mapOf("t" to "sess", "id" to id, "op" to op, "b" to "v3", "s" to "nightly")

    // ---- requests -------------------------------------------------------------

    @Test fun requestShapes() {
        assertEquals(mapOf("t" to "sess", "id" to 1L, "op" to "list"), SessProtocol.list(1))
        assertEquals(mapOf("t" to "sess", "id" to 2L, "op" to "pills"), SessProtocol.pills(2))
        assertEquals(base(3, "attach"), SessProtocol.attach(3, k))
        assertEquals(base(3, "attach") + mapOf("from" to 9L, "limit" to 20L), SessProtocol.attach(3, k, 9, 20))
        assertEquals(base(4, "more") + ("before" to 100L), SessProtocol.more(4, k, 100))
        assertEquals(base(4, "more") + mapOf("before" to 100L, "limit" to 200L), SessProtocol.more(4, k, 100, 200))
        assertEquals(base(5, "detach"), SessProtocol.detach(5, k))
        assertEquals(base(6, "prompt") + ("text" to "hi"), SessProtocol.prompt(6, k, "hi"))
        assertEquals(base(6, "prompt") + mapOf("text" to "hi", "images" to listOf("r1", "r2")), SessProtocol.prompt(6, k, "hi", listOf("r1", "r2")))
        assertEquals(base(6, "prompt") + mapOf("text" to "", "files" to listOf("f1")), SessProtocol.prompt(6, k, "", files = listOf("f1")))
        val put = SessProtocol.put(7, k, "a.png", "image/png", byteArrayOf(1, 2))
        assertEquals(base(7, "put") + mapOf("name" to "a.png", "mime" to "image/png"), put - "data")
        assertArrayEquals(byteArrayOf(1, 2), put["data"] as ByteArray)
        assertEquals(base(8, "answer") + mapOf("request" to "q1", "option" to "allow"), SessProtocol.answer(8, k, "q1", "allow"))
        assertEquals(
            base(9, "submit") + mapOf("request" to "f1", "action" to "accept", "content" to mapOf("question_0" to "Yes")),
            SessProtocol.submit(9, k, "f1", "accept", mapOf("question_0" to "Yes")),
        )
        assertEquals(base(10, "interrupt"), SessProtocol.interrupt(10, k))
        assertEquals(base(11, "set") + mapOf("key" to "model", "value" to "opus"), SessProtocol.set(11, k, "model", "opus"))
        assertEquals(base(12, "wake"), SessProtocol.wake(12, k))
        assertEquals(base(13, "stop"), SessProtocol.stop(13, k))
        assertEquals(base(14, "end"), SessProtocol.end(14, k))
        assertEquals(base(15, "forget"), SessProtocol.forget(15, k))
        assertEquals(
            mapOf("t" to "sess", "id" to 16L, "op" to "new", "repo" to "nixos", "host" to "", "harness" to "claude", "model" to "opus", "text" to "go"),
            SessProtocol.new(16, "nixos", "", "claude", "opus", "go"),
        )
        assertEquals(base(17, "body") + ("item" to 42L), SessProtocol.body(17, k, 42))
        assertEquals(base(18, "image") + mapOf("item" to 42L, "index" to 1L), SessProtocol.image(18, k, 42, 1))
        assertEquals(base(19, "answerAsk") + mapOf("key" to "aee2", "answer" to "yes"), SessProtocol.answerAsk(19, k, "aee2", "yes"))
        assertEquals(base(20, "answerAsk") + mapOf("key" to "aee2", "answer" to "later"), SessProtocol.answerAsk(20, k, "aee2", "later"))
        assertTrue(runCatching { SessProtocol.answerAsk(21, k, "aee2", "no") }.isFailure)
    }

    @Test fun everyRequestEncodes() {
        val all = listOf(
            SessProtocol.list(1), SessProtocol.attach(2, k, 1, 2), SessProtocol.put(3, k, "n", "m", ByteArray(3)),
            SessProtocol.submit(4, k, "r", "accept", mapOf("a" to listOf("x", "y"), "n" to 2L, "b" to true)),
        )
        for (m in all) assertTrue(CborLite.encode(m).isNotEmpty())
    }

    // ---- replies --------------------------------------------------------------

    @Test fun errorCodes() {
        for (e in listOf("op", "arg", "broker", "session", "auth", "busy", "big", "time")) assertEquals(e, Err.of(e).code)
        assertEquals(Err.Unknown, Err.of("weird"))
        assertEquals(Err.Unknown, Err.of(null))
        assertEquals(Err.Unknown, Err.of(""))
        val r = SessProtocol.parseReply(mapOf("t" to "sessr", "id" to 3L, "ok" to false, "err" to "new-code"))!!
        assertEquals(Err.Unknown, r.err)
        assertEquals("new-code", r.errCode)
        assertNull(SessProtocol.parseReply(mapOf("t" to "sesse", "id" to 1L)))
        assertNull(SessProtocol.parseReply(mapOf("t" to "sessr")))
    }

    @Test fun pillsMoreBodyImageNewPut() {
        val p = SessProtocol.parsePills(mapOf(
            "repos" to listOf("nixos", "lattice"),
            "hosts" to listOf(mapOf("id" to "", "label" to "framework", "ok" to true), mapOf("id" to "v3", "label" to "v3", "ok" to false)),
            "harnesses" to listOf(mapOf("id" to "claude", "models" to listOf("opus", "sonnet"), "model" to "opus")),
            "last" to mapOf("repo" to "nixos", "host" to "", "harness" to "claude", "model" to "opus"),
        ))
        assertEquals(listOf("nixos", "lattice"), p.repos)
        assertEquals(SessProtocol.Host("", "framework", true), p.hosts[0])
        assertEquals(listOf("opus", "sonnet"), p.harnesses[0].models)
        assertEquals("nixos", p.last["repo"])

        val m = SessProtocol.parseMore(mapOf(
            "items" to listOf(mapOf("seq" to 1L, "item" to mapOf("kind" to "user", "text" to "a")), mapOf("bad" to 1L)),
            "more" to true,
        ))
        assertEquals(1, m.items.size)
        assertEquals(Kind.User, m.items[0].item.kind)
        assertTrue(m.more)

        val b = SessProtocol.parseBody(mapOf("item" to mapOf("kind" to "tool", "title" to "Run"), "cut" to true))!!
        assertEquals("Run", b.item.title); assertTrue(b.cut)
        val img = SessProtocol.parseImage(mapOf("mime" to "image/jpeg", "data" to byteArrayOf(9)))!!
        assertArrayEquals(byteArrayOf(9), img.data)
        assertEquals(Key("", "new-one"), SessProtocol.parseNew(mapOf("b" to "", "s" to "new-one")))
        assertEquals("ref-1", SessProtocol.parsePut(mapOf("ref" to "ref-1")))
    }

    // ---- events ---------------------------------------------------------------

    private fun ev(name: String, vararg kv: Pair<String, Any?>) = mapOf("t" to "sesse", "ev" to name, "b" to "v3", "s" to "nightly") + kv

    @Test fun everyEvent() {
        val s = SessProtocol.parseEvent(mapOf("t" to "sesse", "ev" to "sessions", "voice" to true,
            "brokers" to listOf(mapOf("b" to "", "host" to "fw", "ok" to true, "sessions" to listOf(mapOf("session" to "a", "state" to "ready", "at" to 5L))))))
        s as Event.Sessions
        assertTrue(s.voice)
        assertEquals("a", s.brokers[0].sessions[0].name)
        assertEquals(Key("", "a"), s.brokers[0].sessions[0].key)
        assertEquals(Event.State(k, "needs-you"), SessProtocol.parseEvent(ev("state", "state" to "needs-you")))
        assertEquals(Event.Info(k, mapOf("model" to "opus")), SessProtocol.parseEvent(ev("info", "info" to mapOf("model" to "opus"))))
        val it = SessProtocol.parseEvent(ev("item", "seq" to 3L, "fresh" to true, "item" to mapOf("kind" to "agent", "text" to "x"))) as Event.ItemEv
        assertTrue(it.fresh); assertEquals(3L, it.seq)
        assertEquals(Event.Delta(k, 3, "y"), SessProtocol.parseEvent(ev("delta", "seq" to 3L, "text" to "y")))
        assertEquals(Event.Rewound(k, 7), SessProtocol.parseEvent(ev("rewound", "item" to 7L)))
        assertEquals(Event.Rewound(k, null), SessProtocol.parseEvent(ev("rewound")))
        assertEquals(Event.Detached(k, "limit"), SessProtocol.parseEvent(ev("detached", "why" to "limit")))
        val ask = SessProtocol.parseEvent(ev("ask", "ask" to mapOf(
            "key" to "aee2", "what" to "Restart Home Assistant", "why" to "Loads the automation.",
            "title" to "An agent asks permission", "yes" to "Restart", "at" to 1796848509.5, "extra" to 1L,
        ))) as Event.AskEv
        assertEquals(k, ask.key)
        assertEquals(SessProtocol.Ask("aee2", "Restart Home Assistant", "Loads the automation.", "An agent asks permission", "Restart", 1796848509.5), ask.ask)
        // Optional members absent or blank are null; an integer `at` reads as seconds.
        val bare = SessProtocol.parseEvent(ev("ask", "ask" to mapOf("key" to "k", "what" to "Go?", "why" to "", "at" to 7L))) as Event.AskEv
        assertEquals(SessProtocol.Ask("k", "Go?", null, null, null, 7.0), bare.ask)
        // No key or no question: kept as unknown, never thrown.
        assertTrue(SessProtocol.parseEvent(ev("ask", "ask" to mapOf("what" to "x"))) is Event.Unknown)
        assertTrue(SessProtocol.parseEvent(ev("ask", "ask" to mapOf("key" to "k"))) is Event.Unknown)
        assertTrue(SessProtocol.parseEvent(ev("ask")) is Event.Unknown)
        assertEquals(Event.AskGone(k, "aee2", "answered"), SessProtocol.parseEvent(ev("askGone", "key" to "aee2", "why" to "answered")))
        assertTrue(SessProtocol.parseEvent(ev("askGone")) is Event.Unknown)
        assertTrue(SessProtocol.parseEvent(ev("brand-new", "x" to 1L)) is Event.Unknown)
        // An item event missing its item is kept as unknown, not thrown.
        assertTrue(SessProtocol.parseEvent(ev("item", "seq" to 3L)) is Event.Unknown)
        assertNull(SessProtocol.parseEvent(mapOf("t" to "conv")))
    }

    // ---- items ----------------------------------------------------------------

    @Test fun everyKindAndUnknownsSurvive() {
        for (w in listOf("user", "agent", "thought", "tool", "plan", "question", "form", "subagent", "brief", "job", "notice")) {
            assertEquals(w, SessProtocol.Item(mapOf("kind" to w)).kind.wire)
        }
        val odd = SessProtocol.Item(mapOf("kind" to "hologram", "zap" to listOf(1L), "text" to 5L))
        assertEquals(Kind.Unknown, odd.kind)
        assertEquals("hologram", odd.kindName)
        assertEquals("", odd.text) // wrong type tolerated
        assertEquals(listOf(1L), odd.raw["zap"])
        assertEquals(Kind.Unknown, SessProtocol.Item(emptyMap()).kind)
    }

    @Test fun typedItemFields() {
        val q = SessProtocol.Item(mapOf("kind" to "question", "id" to "q1", "title" to "Run it?",
            "options" to listOf(mapOf("id" to "a", "name" to "Allow", "kind" to "allow_once"))))
        assertEquals(SessProtocol.QuestionOption("a", "Allow", "allow_once"), q.options.single())
        val plan = SessProtocol.Item(mapOf("kind" to "plan", "entries" to listOf(mapOf("text" to "x", "status" to "completed"))))
        assertEquals("completed", plan.entries.single().status)
        val form = SessProtocol.Item(mapOf("kind" to "form", "fields" to listOf(mapOf("key" to "question_0", "type" to "choice", "required" to true,
            "options" to listOf(mapOf("value" to "y", "label" to "Yes")), "otherKey" to "question_0_custom"))))
        val f = form.fields.single()
        assertTrue(f.required); assertEquals("question_0_custom", f.otherKey); assertEquals("Yes", f.options.single().label)
        assertEquals(3, SessProtocol.Item(mapOf("kind" to "agent", "images" to 3L)).images)
        assertEquals(1, SessProtocol.Item(mapOf("kind" to "user", "images" to listOf(mapOf("path" to "p")))).images)
        val open = SessProtocol.Item(mapOf("kind" to "agent", "open" to mapOf("url" to "https://x", "title" to "X")))
        assertEquals("https://x", open.openUrl); assertEquals("X", open.openTitle)
        val job = SessProtocol.Item(mapOf("kind" to "job", "exitCode" to 1L, "seconds" to 2.5, "done" to true))
        assertEquals(1L, job.exitCode); assertEquals(2.5, job.seconds!!, 0.0); assertTrue(job.done)
        assertFalse(SessProtocol.Item(mapOf("kind" to "agent")).cut)
    }

    @Test fun sessionTolerance() {
        val s = SessProtocol.parseSession("", mapOf("session" to "x", "mode" to "plan", "usage" to mapOf("jobs" to listOf(mapOf("id" to "1"), mapOf("id" to "2"))), "future" to 1L))
        assertEquals("plan", s.acpMode)
        assertEquals(2, s.usage!!.jobs)
        assertEquals(1L, s.raw["future"])
        assertTrue(s.awake)
        for (st in listOf("stopped", "ended", "failed")) assertFalse(SessProtocol.awake(st))
    }

    @Test fun convStartNamesTheSession() {
        assertEquals(mapOf("t" to "conv", "op" to "start"), ConvProtocol.startFrame(null))
        assertEquals(mapOf("t" to "conv", "op" to "start", "b" to "v3", "s" to "nightly"), ConvProtocol.startFrame(null, b = "v3", s = "nightly"))
        assertEquals(mapOf("t" to "conv", "op" to "start", "mode" to "handsfree", "b" to "", "s" to "x"), ConvProtocol.startFrame(null, true, s = "x"))
    }

    @Test
    fun aPictureChoiceIsAQuestionWithAPicturePerOption() {
        fun opt(id: String, kind: String) = mapOf("id" to id, "name" to id, "kind" to kind)
        val opts = listOf(opt("1", "picture"), opt("2", "picture"), opt("none", "picture_none"))
        fun q(images: Any?, options: List<Any?>) = SessProtocol.Item(mapOf("kind" to "question", "images" to images, "options" to options))
        assertEquals(true, q(2L, opts).isPick)
        assertEquals(false, q(null, opts).isPick)
        assertEquals(false, q(1L, opts).isPick)
        assertEquals(false, q(1L, listOf(opt("a", "allow_once"), opt("r", "reject_once"))).isPick)
    }

    @Test
    fun theGalleryHoldsOnlyWhatWasChosen() {
        fun opt(id: String, kind: String) = mapOf("id" to id, "name" to id, "kind" to kind)
        val opts = listOf(opt("1", "picture"), opt("2", "picture"), opt("none", "picture_none"))
        fun q(id: String, answered: String?) = SessProtocol.Item(mapOf("kind" to "question", "id" to id, "title" to "Which $id?", "images" to 2L, "options" to opts, "answered" to answered))
        val shown = SessProtocol.Item(mapOf("kind" to "agent", "id" to "a", "text" to "Look", "images" to 1L))
        val got = Convo.chosen(listOf(1L to q("x", "2"), 2L to shown, 3L to q("y", "none"), 4L to q("z", null), 5L to q("w", "cancelled"), 6L to q("v", "1")))
        assertEquals(listOf("x#1", "v#0"), got.map { it.key })
        assertEquals("Which x?", got[0].caption)
    }
}
