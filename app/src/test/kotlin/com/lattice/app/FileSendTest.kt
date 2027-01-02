package com.lattice.app

import com.lattice.app.FileSend.Out
import com.lattice.app.SessProtocol.Key
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FileSendTest {
    private val k = Key("", "desk")
    private val got = ByteArrayOutputStream()
    private val frames = ArrayList<Map<String, Any?>>()

    /** A desk that takes pieces as the relay does; [refuseAt] = the piece it says no to. */
    private fun desk(refuseAt: Int = -1): Sessions {
        val st = Sessions(clock = { 1_000L })
        st.onConnected { f ->
            if (f["op"] == "file") {
                frames.add(f)
                val id = f["id"] as Long
                if (frames.size - 1 == refuseAt) st.onFrame(mapOf("t" to "sessr", "id" to id, "ok" to false, "err" to "arg", "msg" to "no"))
                else {
                    assertEquals(got.size().toLong(), f["offset"])
                    got.write(f["data"] as ByteArray)
                    st.onFrame(mapOf("t" to "sessr", "id" to id, "ok" to true, "ref" to "r1", "got" to got.size().toLong()))
                }
            }
            true
        }
        return st
    }

    private fun send(st: Sessions, bytes: ByteArray, size: Long? = bytes.size.toLong(), seen: MutableList<Int> = ArrayList()) =
        runBlocking { FileSend.send(st, k, "return label.pdf", size, { ByteArrayInputStream(bytes) }) { seen.add(it) } }

    @Test fun goesWholeInPieces() {
        val bytes = ByteArray(SessProtocol.PUT_MAX * 2 + 7) { (it * 31).toByte() }
        val seen = ArrayList<Int>()
        assertEquals(Out.Sent("r1"), send(desk(), bytes, seen = seen))
        assertArrayEquals(bytes, got.toByteArray())
        assertEquals(3, frames.size)
        assertEquals(listOf(null, "r1", "r1"), frames.map { it["ref"] })
        assertTrue(frames.all { it["name"] == "return label.pdf" && it["size"] == bytes.size.toLong() })
        assertEquals(100, seen.last())
    }

    @Test fun aSizeThePhoneDoesNotKnowIsCounted() {
        assertEquals(Out.Sent("r1"), send(desk(), ByteArray(300_000) { 1 }, size = null))
        assertEquals(300_000L, frames.first()["size"])
    }

    @Test fun whatCannotGoSaysWhy() {
        assertEquals(Out.Empty, send(desk(), ByteArray(0), size = 0))
        assertEquals(Out.Big, send(desk(), ByteArray(1), size = SessProtocol.FILE_MAX + 1))
        assertTrue(frames.isEmpty())
        assertEquals(Out.Unreadable, send(desk(), ByteArray(10), size = 20))
        assertEquals(Out.Unreadable, runBlocking { FileSend.send(desk(), k, "x", 5, { throw IOException("gone") }) })
        assertEquals(Out.Unreadable, runBlocking { FileSend.send(desk(), k, "x", 5, { null }) })
    }

    @Test fun aRefusalStopsIt() {
        val o = send(desk(refuseAt = 1), ByteArray(SessProtocol.PUT_MAX * 3))
        assertEquals("no", (o as Out.Failed).reply.msg)
        assertEquals(2, frames.size)
    }

    @Test fun aLongNameKeepsItsType() {
        assertEquals("label.pdf", FileSend.shortName("label.pdf"))
        val s = FileSend.shortName("a very long name of a return shipping label.pdf")
        assertTrue(s, s.length <= 32 && s.endsWith("label.pdf"))
    }
}
