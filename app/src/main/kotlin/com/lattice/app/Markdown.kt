package com.lattice.app

/**
 * The little markdown an agent writes, parsed into blocks and inline spans
 * with no Android in it (unit-tested in `MarkdownTest`). Paragraphs, bold,
 * inline code, fenced code, bullet and numbered lists, headings (drawn as a
 * bold paragraph), italics, tables, links. No HTML, no web view.
 */
object Markdown {
    sealed class Block {
        data class Para(val spans: List<Span>) : Block()
        data class Heading(val spans: List<Span>) : Block()
        data class Code(val lang: String, val text: String) : Block()
        /** [marker] is "•" for a bullet or "3." for a numbered item. */
        data class Items(val items: List<Pair<String, List<Span>>>) : Block()
        data class Table(val head: List<List<Span>>, val rows: List<List<List<Span>>>) : Block()
    }

    sealed class Span {
        data class Text(val text: String) : Span()
        data class Bold(val text: String) : Span()
        data class Italic(val text: String) : Span()
        data class Code(val text: String) : Span()
        /** A link is followed only on a tap, never on its own. */
        data class Link(val text: String, val url: String) : Span()
    }

    private val BULLET = Regex("^\\s{0,3}[-*+]\\s+(.*)$")
    private val NUMBER = Regex("^\\s{0,3}(\\d{1,3})[.)]\\s+(.*)$")
    private val HEADING = Regex("^\\s{0,3}#{1,6}\\s+(.*?)\\s*#*\\s*$")
    private val FENCE = Regex("^\\s{0,3}(```+|~~~+)\\s*([\\w+.-]*).*$")

    private val RULE = Regex("^\\s*\\|?\\s*:?-+:?\\s*(\\|\\s*:?-+:?\\s*)*\\|?\\s*$")

    /** A table row's cells; a `|` inside `code` or after a backslash is text. */
    private fun cells(line: String): List<List<Span>> {
        val out = ArrayList<List<Span>>()
        val cur = StringBuilder()
        var code = false
        val t = line.trim().removePrefix("|")
        var i = 0
        while (i < t.length) {
            val c = t[i]
            when {
                c == '\\' && i + 1 < t.length && t[i + 1] == '|' -> { cur.append('|'); i++ }
                c == '|' && !code -> { out.add(inline(cur.toString().trim())); cur.setLength(0) }
                else -> { if (c == '`') code = !code; cur.append(c) }
            }
            i++
        }
        if (cur.isNotBlank()) out.add(inline(cur.toString().trim()))
        return out
    }

    fun parse(src: String): List<Block> {
        val lines = src.replace("\r\n", "\n").split('\n')
        val out = ArrayList<Block>()
        val para = StringBuilder()
        var items = ArrayList<Pair<String, List<Span>>>()

        fun flushPara() {
            if (para.isNotBlank()) out.add(Block.Para(inline(para.toString().trim())))
            para.setLength(0)
        }
        fun flushItems() {
            if (items.isNotEmpty()) out.add(Block.Items(items))
            items = ArrayList()
        }

        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            val fence = FENCE.matchEntire(line)
            if (fence != null) {
                flushPara(); flushItems()
                val mark = fence.groupValues[1]
                val body = ArrayList<String>()
                i++
                while (i < lines.size && !lines[i].trimStart().startsWith(mark.take(3))) { body.add(lines[i]); i++ }
                out.add(Block.Code(fence.groupValues[2], body.joinToString("\n")))
                i++ // the closing fence (or the end)
                continue
            }
            if ('|' in line && i + 1 < lines.size && '|' in lines[i + 1] && RULE.matches(lines[i + 1])) {
                flushPara(); flushItems()
                val head = cells(line)
                val rows = ArrayList<List<List<Span>>>()
                i += 2
                while (i < lines.size && '|' in lines[i] && lines[i].isNotBlank()) { rows.add(cells(lines[i])); i++ }
                out.add(Block.Table(head, rows))
                continue
            }
            val h = HEADING.matchEntire(line)
            val b = BULLET.matchEntire(line)
            val n = NUMBER.matchEntire(line)
            when {
                line.isBlank() -> { flushPara(); flushItems() }
                h != null -> { flushPara(); flushItems(); out.add(Block.Heading(inline(h.groupValues[1]))) }
                b != null -> { flushPara(); items.add("•" to inline(b.groupValues[1].trim())) }
                n != null -> { flushPara(); items.add("${n.groupValues[1]}." to inline(n.groupValues[2].trim())) }
                items.isNotEmpty() && line.startsWith("  ") -> {
                    // A continuation line of the last item.
                    val (m, s) = items.removeAt(items.size - 1)
                    items.add(m to merge(s + Span.Text(" ") + inline(line.trim())))
                }
                else -> { flushItems(); if (para.isNotEmpty()) para.append(' '); para.append(line.trim()) }
            }
            i++
        }
        flushPara(); flushItems()
        return out
    }

    private val URL = Regex("https?://[^\\s<>()\\[\\]]+[^\\s<>()\\[\\].,;:!?'\"]")

    /** Inline spans: `code`, **bold** (or __bold__), [text](url) for http(s) and mockup pages, and bare http(s) URLs. */
    fun inline(s: String): List<Span> {
        val out = ArrayList<Span>()
        val text = StringBuilder()
        fun flush() { if (text.isNotEmpty()) { out.addAll(bareLinks(text.toString())); text.setLength(0) } }
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '`') {
                val end = s.indexOf('`', i + 1)
                if (end > i) { flush(); out.add(Span.Code(s.substring(i + 1, end))); i = end + 1; continue }
            }
            if ((c == '*' || c == '_') && s.startsWith("$c$c", i)) {
                val end = s.indexOf("$c$c", i + 2)
                if (end > i + 2) { flush(); out.add(Span.Bold(s.substring(i + 2, end))); i = end + 2; continue }
            }
            // *one* or _one_: not beside a space, and an underscore inside a word (a_file_name) is text.
            if ((c == '*' || c == '_') && i + 1 < s.length && !s[i + 1].isWhitespace() && s[i + 1] != c &&
                (i == 0 || !s[i - 1].isLetterOrDigit())
            ) {
                var end = s.indexOf(c, i + 1)
                while (end > 0 && (s[end - 1].isWhitespace() || (end + 1 < s.length && s[end + 1].isLetterOrDigit()))) end = s.indexOf(c, end + 1)
                if (end > i + 1 && '`' !in s.substring(i, end)) { flush(); out.add(Span.Italic(s.substring(i + 1, end))); i = end + 1; continue }
            }
            if (c == '[') {
                val close = s.indexOf("](", i + 1)
                val paren = if (close > 0) s.indexOf(')', close + 2) else -1
                if (close > i && paren > close) {
                    val url = s.substring(close + 2, paren).trim()
                    if (url.startsWith("http://") || url.startsWith("https://") || FilePaths.mockup(url) != null) {
                        flush(); out.add(Span.Link(s.substring(i + 1, close), url)); i = paren + 1; continue
                    }
                }
            }
            text.append(c)
            i++
        }
        flush()
        return merge(out)
    }

    private fun bareLinks(s: String): List<Span> {
        val out = ArrayList<Span>()
        var last = 0
        for (m in URL.findAll(s)) {
            if (m.range.first > last) out.add(Span.Text(s.substring(last, m.range.first)))
            out.add(Span.Link(m.value, m.value))
            last = m.range.last + 1
        }
        if (last < s.length) out.add(Span.Text(s.substring(last)))
        return out
    }

    private fun merge(spans: List<Span>): List<Span> {
        val out = ArrayList<Span>()
        for (sp in spans) {
            val prev = out.lastOrNull()
            if (sp is Span.Text && prev is Span.Text) out[out.size - 1] = Span.Text(prev.text + sp.text) else out.add(sp)
        }
        return out
    }

    /** The plain words of a text, for TalkBack and for one-line previews. */
    fun plain(spans: List<Span>): String = spans.joinToString("") {
        when (it) { is Span.Text -> it.text; is Span.Bold -> it.text; is Span.Italic -> it.text; is Span.Code -> it.text; is Span.Link -> it.text }
    }
}
