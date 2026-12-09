package com.lattice.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The shared `sess` test vectors (bridge `docs/sess-vectors.json`, copied into
 * test resources): every `hex` decodes to its `json` (a `"hex:…"` string is
 * bytes), and re-encoding the decoded value decodes to the same value again.
 */
class SessVectorsTest {
    private fun hex(s: String): ByteArray = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    /** Byte arrays become lists so `==` compares contents. */
    private fun norm(v: Any?): Any? = when (v) {
        is ByteArray -> v.toList()
        is Map<*, *> -> v.entries.associate { it.key to norm(it.value) }
        is List<*> -> v.map { norm(it) }
        is String -> if (v.startsWith("hex:")) hex(v.removePrefix("hex:")).toList() else v
        is Int -> v.toLong()
        else -> v
    }

    @Suppress("UNCHECKED_CAST")
    private fun vectors(): List<Map<String, Any?>> {
        val text = javaClass.classLoader!!.getResourceAsStream("sess-vectors.json")!!.readBytes().toString(Charsets.UTF_8)
        return MiniJson.parse(text) as List<Map<String, Any?>>
    }

    @Test fun everyVectorDecodesToItsJson() {
        val vs = vectors()
        assertTrue("vectors present", vs.size >= 11)
        for (v in vs) {
            val name = v["name"]
            val decoded = CborLite.decode(hex(v["hex"] as String))
            assertEquals("decode $name", norm(v["json"]), norm(decoded))
        }
    }

    @Test fun everyVectorReEncodesStably() {
        for (v in vectors()) {
            val decoded = CborLite.decode(hex(v["hex"] as String))
            val again = CborLite.decode(CborLite.encode(decoded))
            assertEquals("re-encode ${v["name"]}", norm(decoded), norm(again))
        }
    }

    @Test fun requestBuildersMatchTheirVectors() {
        val vs = vectors().associateBy { it["name"] as String }
        fun json(n: String) = norm(vs.getValue(n)["json"])
        val k = SessProtocol.Key("", "claude-nixos-phone-overhaul-1796782830")
        assertEquals(json("list-request"), norm(SessProtocol.list(1)))
        assertEquals(json("attach-request"), norm(SessProtocol.attach(2, k, from = 4096, limit = 60)))
        val data = ByteArray(40) { it.toByte() }
        assertEquals(json("put-request"), norm(SessProtocol.put(3, SessProtocol.Key("", "nightly"), "shot.jpg", "image/jpeg", data)))
        assertEquals(json("answerAsk-request"), norm(SessProtocol.answerAsk(21, SessProtocol.Key("", "claude-nixos-x-1"), "aee2e8362387c764", "yes")))
        assertEquals(json("new-request"), norm(SessProtocol.new(5, "nixos", "", "claude", "opus", "why is the bar clock a minute slow")))
        // And what we build encodes to a frame that decodes to the same map.
        for (m in listOf(SessProtocol.list(1), SessProtocol.attach(2, k, 4096, 60))) {
            assertEquals(norm(m), norm(CborLite.decode(CborLite.encode(m))))
        }
    }

    @Test fun parsersReadTheVectors() {
        val vs = vectors().associateBy { it["name"] as String }
        @Suppress("UNCHECKED_CAST")
        fun dec(n: String) = CborLite.decode(hex(vs.getValue(n)["hex"] as String)) as Map<String, Any?>

        val list = SessProtocol.parseReply(dec("list-reply"))!!
        assertTrue(list.ok)
        val l = SessProtocol.parseList(list.raw)
        assertEquals(2, l.brokers.size)
        val s = l.brokers[0].sessions.single()
        assertEquals("claude-nixos-phone-overhaul-1796782830", s.name)
        assertEquals("writing", s.state)
        assertEquals(1796783000L, s.at)
        assertEquals(12.5, s.usage!!.cpuPct, 0.0)
        assertEquals(1_000_000L, s.usage!!.contextSize)
        assertEquals(false, l.brokers[1].ok)
        assertEquals("broker", l.brokers[1].err)

        val a = SessProtocol.parseAttach(dec("attach-reply"))
        assertEquals(SessProtocol.AttachReply(70000, 69941, more = true, reset = false), a)

        val item = SessProtocol.parseEvent(dec("item-event")) as SessProtocol.Event.ItemEv
        assertEquals(SessProtocol.Key("v3", "nightly"), item.key)
        assertEquals(300L, item.seq)
        assertEquals("Voilà — the plan is up. 🚀", item.item.text)
        assertTrue(item.item.cut)

        val d = SessProtocol.parseEvent(dec("delta-event")) as SessProtocol.Event.Delta
        assertEquals(" and the relay", d.text)

        val err = SessProtocol.parseReply(dec("error-reply"))!!
        assertEquals(SessProtocol.Err.Auth, err.err)
        assertEquals("The fingerprint was not given.", err.msg)

        val r = SessProtocol.parseEvent(dec("rewound-event")) as SessProtocol.Event.Rewound
        assertEquals(null, r.item)

        val info = SessProtocol.parseEvent(dec("negative-and-float")) as SessProtocol.Event.Info
        assertEquals(-25L, info.info["delta"])
        assertEquals(4294967296L, info.info["big"])
        assertEquals(0.181, info.info["ratio"])

        val ask = SessProtocol.parseEvent(dec("ask-event")) as SessProtocol.Event.AskEv
        assertEquals(SessProtocol.Key("", "claude-nixos-x-1"), ask.key)
        assertEquals("aee2e8362387c764", ask.ask.key)
        assertEquals("Restart Home Assistant on home-services (~1 min offline)", ask.ask.what)
        assertEquals("Yes", ask.ask.yes)
        assertEquals(1796848509.5, ask.ask.at, 0.0)
        val gone = SessProtocol.parseEvent(dec("askGone-event")) as SessProtocol.Event.AskGone
        assertEquals(SessProtocol.Event.AskGone(SessProtocol.Key("", "claude-nixos-x-1"), "aee2e8362387c764", "answered"), gone)
    }
}

/** Just enough JSON for the vectors file (org.json is a stub in JVM unit tests). */
object MiniJson {
    fun parse(s: String): Any? = P(s).run { val v = value(); ws(); require(i == s.length) { "trailing" }; v }

    private class P(val s: String) {
        var i = 0
        fun ws() { while (i < s.length && s[i].isWhitespace()) i++ }
        fun value(): Any? {
            ws()
            return when (val c = s[i]) {
                '{' -> { i++; val m = LinkedHashMap<String, Any?>(); ws()
                    if (s[i] == '}') { i++; return m }
                    while (true) { ws(); val k = str(); ws(); require(s[i++] == ':'); m[k] = value(); ws()
                        if (s[i] == ',') { i++; continue }; require(s[i++] == '}'); return m } }
                '[' -> { i++; val l = ArrayList<Any?>(); ws()
                    if (s[i] == ']') { i++; return l }
                    while (true) { l.add(value()); ws(); if (s[i] == ',') { i++; continue }; require(s[i++] == ']'); return l } }
                '"' -> str()
                't' -> { i += 4; true }
                'f' -> { i += 5; false }
                'n' -> { i += 4; null }
                else -> {
                    val st = i
                    while (i < s.length && (s[i].isDigit() || s[i] in "+-.eE")) i++
                    val t = s.substring(st, i)
                    require(t.isNotEmpty()) { "bad char $c at $st" }
                    if (t.any { it in ".eE" }) t.toDouble() else t.toLong()
                }
            }
        }
        fun str(): String {
            require(s[i++] == '"')
            val b = StringBuilder()
            while (true) {
                val c = s[i++]
                when (c) {
                    '"' -> return b.toString()
                    '\\' -> when (val e = s[i++]) {
                        'n' -> b.append('\n'); 't' -> b.append('\t'); 'r' -> b.append('\r')
                        'b' -> b.append('\b'); 'f' -> b.append('\u000c')
                        'u' -> { b.append(s.substring(i, i + 4).toInt(16).toChar()); i += 4 }
                        else -> b.append(e)
                    }
                    else -> b.append(c)
                }
            }
        }
    }
}
