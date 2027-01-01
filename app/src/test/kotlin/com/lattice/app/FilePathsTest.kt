package com.lattice.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FilePathsTest {
    private fun ask(vararg s: String, scheme: String = "https", host: String = FilePaths.HOST) =
        FilePaths.requested("Mockups", scheme, host, s.toList())

    @Test fun aPageReachesOnlyItsOwnFolder() {
        assertEquals("a/index.html", ask("Mockups", "a", "index.html"))
        assertNull(ask("Notes", "x.md"))
        assertNull(ask("Mockups"))
        assertNull(ask("Mockups", "..", "x"))
        assertNull(ask("Mockups", "a/b"))
        assertNull(ask("Mockups", "a", host = "example.com"))
        assertNull(ask("Mockups", "a", scheme = "http"))
    }

    @Test fun namesFromTheWireAreOneStep() {
        val raw = listOf(mapOf("name" to "ok", "dir" to true), mapOf("name" to ".."), mapOf("name" to "a/b"), "junk")
        assertEquals(listOf("ok"), FileLink.parseEntries(raw).map { it.name })
    }
}
