package com.lattice.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FilePathsTest {
    private fun ask(vararg s: String, page: String = "a/index.html", scheme: String = "https", host: String = "x.invalid") =
        FilePaths.requested(page, "Mockups", "x.invalid", scheme, host, s.toList())

    @Test fun aPageReachesOnlyItsOwnFolder() {
        assertEquals("a/index.html", ask("Mockups", "a", "index.html"))
        assertEquals("a/shots/1.png", ask("Mockups", "a", "shots", "1.png"))
        assertNull(ask("Mockups", "b", "index.html"))
        assertNull(ask("Mockups", "ab", "x"))
        assertNull(ask("Notes", "a", "x.md"))
        assertNull(ask("Mockups"))
        assertNull(ask("Mockups", "a", "..", "x"))
        assertNull(ask("Mockups", "a/b"))
        assertNull(ask("Mockups", "a", "x", host = "example.com"))
        assertNull(ask("Mockups", "a", "x", scheme = "http"))
        assertEquals("top.html", ask("Mockups", "top.html", page = "top.html"))
        assertNull(ask("Mockups", "other.md", page = "top.html"))
    }

    @Test fun namesFromTheWireAreOneStep() {
        val raw = listOf(mapOf("name" to "ok", "dir" to true), mapOf("name" to ".."), mapOf("name" to "a/b"), "junk")
        assertEquals(listOf("ok"), FileLink.parseEntries(raw).map { it.name })
    }
}
