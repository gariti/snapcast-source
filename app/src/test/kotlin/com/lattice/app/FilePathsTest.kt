package com.lattice.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FilePathsTest {
    @Test fun aChatsMockupLinkNamesAPathInTheMockupsFolder() {
        assertEquals("a-b/index.html", FilePaths.mockup("file:///home/u/Mockups/a-b/index.html"))
        assertEquals("page.html", FilePaths.mockup("file:///home/u/Mockups/page.html"))
        for (bad in listOf(
            "file:///home/u/Notes/a.html", "file:///etc/passwd", "file:///home/u/Mockups/a/x.png",
            "file:///home/u/Mockups/../.ssh/a.html", "file:///home/u/Mockups/a/%2e%2e/b.html",
            "file:///home/u/Mockups//a.html", "file:///home/u/Mockups/.hidden/a.html",
            "file:///home/u/Mockups/a.html?x", "https://x/home/u/Mockups/a.html",
        )) assertNull(bad, FilePaths.mockup(bad))
    }

    @Test fun markdownDrawsAMockupLinkAndNoOtherFileLink() {
        val url = "file:///home/u/Mockups/a/index.html"
        assertEquals(listOf(Markdown.Span.Link("Round 2", url)), Markdown.inline("[Round 2]($url)"))
        val other = "[k](file:///home/u/.ssh/id)"
        assertEquals(listOf(Markdown.Span.Text(other)), Markdown.inline(other))
    }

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
