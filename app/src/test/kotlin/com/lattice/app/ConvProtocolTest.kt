package com.lattice.app

import com.lattice.app.ConvProtocol.Event
import com.lattice.app.ConvProtocol.Gate
import com.lattice.app.ConvProtocol.State
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConvProtocolTest {
    private fun win(app: String, focused: Boolean, tag: String = "") =
        Link.Win(1, "t", app, 1, "DP-1", focused, false, true, null, tag)

    private fun begin(id: Long) = mapOf("t" to "say", "op" to "begin", "id" to id)
    private fun end(id: Long) = mapOf("t" to "say", "op" to "end", "id" to id)
    private fun saya(id: Long, n: Int = 4800) = mapOf("t" to "saya", "id" to id, "d" to ByteArray(n) { 1 })
    private fun state(s: String, text: String? = null) =
        if (text == null) mapOf("t" to "conv", "op" to "state", "state" to s)
        else mapOf("t" to "conv", "op" to "state", "state" to s, "text" to text)

    // ---- the Wi-Fi lock's quiet timeout ----------------------------------------

    @Test fun wifiLockLetsGoAfterTwoQuietMinutes() {
        assertEquals(120_000L, ConvProtocol.WIFI_QUIET_MS)
        assertEquals(120_000L, ConvProtocol.wifiQuietLeft(1_000L, 1_000L))
        assertEquals(1L, ConvProtocol.wifiQuietLeft(1_000L, 120_999L))
        assertTrue(ConvProtocol.wifiQuietLeft(1_000L, 121_000L) <= 0)
        // a frame resets the clock
        assertEquals(120_000L, ConvProtocol.wifiQuietLeft(121_000L, 121_000L))
    }

    // ---- the caps gate -------------------------------------------------------

    @Test fun gateNeedsProto2BridgeAndTheCap() {
        val caps = setOf("dict", "conv")
        assertEquals(Gate.Ready, ConvProtocol.gate(true, 2, true, caps))
        assertEquals(Gate.NotLinked, ConvProtocol.gate(false, 2, true, caps))
        assertEquals(Gate.NotLinked, ConvProtocol.gate(true, 1, true, caps))
        assertEquals(Gate.NotLinked, ConvProtocol.gate(true, 2, false, caps))
        assertEquals(Gate.DesktopTooOld, ConvProtocol.gate(true, 2, true, setOf("dict", "listen")))
    }

    // ---- conv start and its session hint --------------------------------------

    @Test fun startCarriesTheFocusedAgentSessionTag() {
        val ws = listOf(win("foot", false), win("agent-session", true, "fix-the-thing"))
        val hint = ConvProtocol.sessionHint(ws)
        assertEquals("fix-the-thing", hint)
        assertEquals(mapOf("t" to "conv", "op" to "start", "session" to "fix-the-thing"), ConvProtocol.startFrame(hint))
    }

    @Test fun startOmitsSessionWhenNoAgentSessionIsFocused() {
        // Unfocused agent session, a focused other app, an untagged agent window, nothing focused.
        assertNull(ConvProtocol.sessionHint(listOf(win("agent-session", false, "x"), win("foot", true, "x"))))
        assertNull(ConvProtocol.sessionHint(listOf(win("agent-session", true, ""))))
        assertNull(ConvProtocol.sessionHint(emptyList()))
        val f = ConvProtocol.startFrame(null)
        assertEquals(mapOf("t" to "conv", "op" to "start"), f)
        assertTrue("session" !in f)
    }

    @Test fun agentSessionMatchIsAPrefix() {
        assertEquals("s", ConvProtocol.sessionHint(listOf(win("agent-session-dev-1a2b", true, "s"))))
    }

    @Test fun opAndAudioFrames() {
        assertEquals(mapOf("t" to "conv", "op" to "hush"), ConvProtocol.opFrame("hush"))
        val pcm = ByteArray(3200)
        val f = ConvProtocol.audioFrame(pcm)
        assertEquals("dicta", f["t"])
        assertArrayEquals(pcm, f["d"] as ByteArray)
    }

    // ---- conv state -----------------------------------------------------------

    @Test fun parsesStates() {
        assertEquals(State.Listening, ConvProtocol.parseState(state("listening")))
        assertEquals(State.Thinking("open the pod bay doors"), ConvProtocol.parseState(state("thinking", "open the pod bay doors")))
        assertEquals(State.Speaking, ConvProtocol.parseState(state("speaking")))
        assertEquals(State.Idle, ConvProtocol.parseState(state("idle")))
        assertEquals(State.Error("no Agent Session focused"), ConvProtocol.parseState(state("error", "no Agent Session focused")))
        assertEquals(State.Error("error"), ConvProtocol.parseState(state("error")))
        assertEquals(State.Idle, ConvProtocol.parseState(state("something-new")))
        assertNull(ConvProtocol.parseState(mapOf("t" to "dictr", "state" to "done")))
        assertNull(ConvProtocol.parseState(mapOf("t" to "conv", "op" to "start")))
    }

    // ---- say / saya -------------------------------------------------------------

    @Test fun playsOnlyTheCurrentUtterance() {
        val u = ConvProtocol.Utterances()
        assertEquals(emptyList<Event>(), u.handle(saya(7)))          // no begin yet: dropped
        assertEquals(listOf<Event>(Event.Begin(7)), u.handle(begin(7)))
        val a = u.handle(saya(7))
        assertEquals(1, a.size)
        assertEquals(7L, (a[0] as Event.Audio).id)
        assertEquals(4800, (a[0] as Event.Audio).pcm.size)
        assertEquals(emptyList<Event>(), u.handle(saya(8)))          // unknown id: dropped
        assertEquals(emptyList<Event>(), u.handle(end(8)))           // not current: ignored
        assertEquals(listOf<Event>(Event.End(7)), u.handle(end(7)))
        assertEquals(emptyList<Event>(), u.handle(saya(7)))          // after its end: dropped
    }

    @Test fun severalUtterancesInOneTurn() {
        val u = ConvProtocol.Utterances()
        u.handle(begin(1)); u.handle(end(1))                         // the earcon
        assertEquals(listOf<Event>(Event.Begin(2)), u.handle(begin(2)))  // the summary
        assertEquals(1, u.handle(saya(2)).size)
        // A begin with no end before it closes the old one.
        assertEquals(listOf(Event.End(2), Event.Begin(3)), u.handle(begin(3)))
    }

    @Test fun hushDropsTheCurrentAndInFlightBegins() {
        val u = ConvProtocol.Utterances()
        u.handle(begin(4))
        u.hush()
        assertEquals(emptyList<Event>(), u.handle(saya(4)))          // hushed id
        assertEquals(emptyList<Event>(), u.handle(begin(5)))         // begin already on its way
        assertEquals(emptyList<Event>(), u.handle(saya(5)))
        assertEquals(1, u.handle(state("speaking")).size)            // still the old turn
        assertEquals(emptyList<Event>(), u.handle(begin(6)))
        u.handle(state("listening"))                                  // the new take is up
        assertEquals(listOf<Event>(Event.Begin(9)), u.handle(begin(9)))
        assertEquals(1, u.handle(saya(9)).size)
    }

    @Test fun ignoresMalformedAndForeignFrames() {
        val u = ConvProtocol.Utterances()
        assertEquals(emptyList<Event>(), u.handle(mapOf("t" to "say", "op" to "begin")))
        u.handle(begin(1))
        assertEquals(emptyList<Event>(), u.handle(mapOf("t" to "saya", "id" to 1L)))
        assertEquals(emptyList<Event>(), u.handle(saya(1, 0)))
        assertEquals(emptyList<Event>(), u.handle(mapOf("t" to "pcm", "d" to ByteArray(10))))
    }
}
