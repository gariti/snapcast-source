package com.lattice.app

import com.lattice.app.Markdown.Block
import com.lattice.app.Markdown.Span
import org.junit.Assert.assertEquals
import org.junit.Test

class MarkdownTest {
    @Test fun paragraphsSplitOnBlankLinesAndJoinSoftBreaks() {
        val b = Markdown.parse("one\ntwo\n\nthree")
        assertEquals(listOf(Block.Para(listOf(Span.Text("one two"))), Block.Para(listOf(Span.Text("three")))), b)
    }

    @Test fun inlineBoldCodeAndLinks() {
        val s = Markdown.inline("run **now** with `nrs` see [docs](https://x.y/z) or https://a.b/c.")
        assertEquals(
            listOf(
                Span.Text("run "), Span.Bold("now"), Span.Text(" with "), Span.Code("nrs"), Span.Text(" see "),
                Span.Link("docs", "https://x.y/z"), Span.Text(" or "), Span.Link("https://a.b/c", "https://a.b/c"), Span.Text("."),
            ),
            s,
        )
    }

    @Test fun unclosedMarksStayText() {
        assertEquals(listOf(Span.Text("a ** b ` c [d](no)")), Markdown.inline("a ** b ` c [d](no)"))
    }

    @Test fun fencedCodeKeepsItsLinesVerbatim() {
        val b = Markdown.parse("before\n```kotlin\nval x = 1\n  **not bold**\n```\nafter")
        assertEquals(Block.Code("kotlin", "val x = 1\n  **not bold**"), b[1])
        assertEquals(3, b.size)
    }

    @Test fun anUnclosedFenceRunsToTheEnd() {
        assertEquals(listOf(Block.Code("", "a\nb")), Markdown.parse("```\na\nb"))
    }

    @Test fun bulletsAndNumbers() {
        val b = Markdown.parse("- one\n* two\n  more\n\n1. first\n2) second")
        assertEquals(
            Block.Items(listOf("•" to listOf(Span.Text("one")), "•" to listOf(Span.Text("two more")))),
            b[0],
        )
        assertEquals(Block.Items(listOf("1." to listOf(Span.Text("first")), "2." to listOf(Span.Text("second")))), b[1])
    }

    @Test fun headingsAreTheirOwnBlock() {
        assertEquals(listOf(Block.Heading(listOf(Span.Text("Plan"))), Block.Para(listOf(Span.Text("text")))), Markdown.parse("## Plan ##\ntext"))
    }

    @Test fun plainWords() {
        assertEquals("a b c d", Markdown.plain(Markdown.inline("a **b** `c` [d](https://e.f)")))
    }
}
