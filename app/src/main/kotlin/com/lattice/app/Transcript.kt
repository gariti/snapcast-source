package com.lattice.app

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.lattice.app.SessProtocol.Item
import com.lattice.app.SessProtocol.Key
import com.lattice.app.SessProtocol.Kind
import com.lattice.app.lx.Lx
import com.lattice.app.lx.LxText
import com.lattice.app.lx.LxTheme
import com.lattice.app.lx.Type

/** A stable LazyColumn key for a transcript row: the item's id, else its seq. */
fun rowKey(r: Sessions.Row): String = when (r) {
    is Sessions.Row.One -> r.item.id?.let { "i:$it" } ?: "q:${r.seq}"
    is Sessions.Row.ToolRun -> "run:" + (r.items.first().second.id ?: r.firstSeq.toString())
}

/** One transcript row, as frame A1 draws it. */
@Composable
fun TranscriptRow(key: Key, row: Sessions.Row) {
    when (row) {
        is Sessions.Row.ToolRun -> ToolRunRow(key, row)
        is Sessions.Row.One -> {
            val it = row.item
            when (it.kind) {
                Kind.User -> UserBubble(key, row.seq, it)
                Kind.Agent -> AgentText(key, row.seq, it)
                Kind.Tool -> ToolRow(key, row.seq, it)
                Kind.Plan -> PlanRow(it)
                Kind.Question, Kind.Form -> OneLine(
                    if (it.answered != null) stringResource(R.string.row_answered, it.title.ifBlank { it.text })
                    else stringResource(R.string.row_asks, it.title.ifBlank { it.text }),
                )
                Kind.Thought -> OneLine(stringResource(R.string.row_thought, it.text.lineSequence().firstOrNull().orEmpty()))
                Kind.Subagent -> OneLine(listOfNotNull(it.agent ?: it.title.ifBlank { null }, it.status, it.activity).joinToString(" · "))
                Kind.Job -> OneLine(listOfNotNull(it.title.ifBlank { it.text }, it.status, it.exitCode?.let { c -> "exit $c" }).joinToString(" · "))
                Kind.Brief, Kind.Notice -> OneLine(it.title.ifBlank { it.text })
                Kind.Unknown -> {}
            }
        }
    }
}

@Composable
private fun OneLine(text: String) {
    val lx = LxTheme.current
    LxText(text, Type.caption, lx.ink3, maxLines = 1, modifier = Modifier.fillMaxWidth().padding(vertical = lx.u(0.25f)))
}

@Composable
private fun UserBubble(key: Key, seq: Long, it: Item) {
    val lx = LxTheme.current
    Box(Modifier.fillMaxWidth().padding(vertical = lx.u(0.35f)), contentAlignment = Alignment.CenterEnd) {
        Column(
            Modifier.widthIn(max = 320.dp)
                .clip(RoundedCornerShape(lx.u(0.9f)))
                .background(lx.accent(0.16f))
                .border(lx.hairline, lx.accent(0.35f), RoundedCornerShape(lx.u(0.9f)))
                .padding(horizontal = lx.u(0.8f), vertical = lx.u(0.5f)),
            horizontalAlignment = Alignment.End,
        ) {
            if (it.images > 0) Thumbs(key, seq, it.images)
            if (it.text.isNotBlank()) LxText(it.text, Type.body)
        }
    }
}

@Composable
private fun AgentText(key: Key, seq: Long, it: Item) {
    val lx = LxTheme.current
    Column(Modifier.fillMaxWidth().padding(vertical = lx.u(0.35f)), verticalArrangement = Arrangement.spacedBy(lx.u(0.45f))) {
        MarkdownText(it.text)
        if (it.images > 0) Thumbs(key, seq, it.images)
    }
}

/** Markdown as drawn: paragraphs, headings, bullets, bold, inline code, fenced code boxes that scroll sideways. Links open only on a tap. */
@Composable
fun MarkdownText(src: String) {
    val lx = LxTheme.current
    val blocks = remember(src) { com.lattice.app.Markdown.parse(src) }
    for (b in blocks) when (b) {
        is com.lattice.app.Markdown.Block.Para -> Prose(b.spans, Type.body)
        is com.lattice.app.Markdown.Block.Heading -> Prose(b.spans, Type.heading)
        is com.lattice.app.Markdown.Block.Code -> Box(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(lx.radiusRow))
                .background(lx.ink(0.06f)).border(lx.hairline, lx.ink(0.14f), RoundedCornerShape(lx.radiusRow))
                .horizontalScroll(rememberScrollState())
                .padding(lx.u(0.6f)),
        ) { LxText(b.text, Type.data) }
        is com.lattice.app.Markdown.Block.Items -> Column(verticalArrangement = Arrangement.spacedBy(lx.u(0.2f))) {
            for ((marker, spans) in b.items) Row(horizontalArrangement = Arrangement.spacedBy(lx.u(0.5f))) {
                LxText(marker, Type.body, lx.ink3)
                Box(Modifier.weight(1f)) { Prose(spans, Type.body) }
            }
        }
    }
}

@Composable
private fun Prose(spans: List<com.lattice.app.Markdown.Span>, role: com.lattice.app.lx.TypeRole) {
    val lx = LxTheme.current
    val text = annotated(lx, spans)
    BasicText(
        text,
        style = TextStyle(
            color = lx.roles.ink, fontFamily = lx.face, fontSize = lx.sp(role), fontWeight = role.weight,
            lineHeight = lx.sp(role) * role.lineHeight,
        ),
    )
}

private fun annotated(lx: Lx, spans: List<com.lattice.app.Markdown.Span>): AnnotatedString = buildAnnotatedString {
    for (s in spans) when (s) {
        is com.lattice.app.Markdown.Span.Text -> append(s.text)
        is com.lattice.app.Markdown.Span.Bold -> withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(s.text) }
        is com.lattice.app.Markdown.Span.Code -> withStyle(SpanStyle(fontFamily = lx.mono, background = lx.ink(0.08f))) { append(s.text) }
        is com.lattice.app.Markdown.Span.Link -> withLink(
            LinkAnnotation.Url(s.url, TextLinkStyles(SpanStyle(color = lx.roles.accent, textDecoration = TextDecoration.Underline))),
        ) { append(s.text) }
    }
}

/** A run of tool calls folded to one line; it opens in place. */
@Composable
private fun ToolRunRow(key: Key, run: Sessions.Row.ToolRun) {
    val lx = LxTheme.current
    var open by rememberSaveable(run.firstSeq) { mutableStateOf(false) }
    val label = stringResource(R.string.tool_calls, run.count)
    Column(Modifier.fillMaxWidth()) {
        LxText(
            (if (open) "▾ " else "▸ ") + label, Type.caption, lx.ink2, maxLines = 1,
            modifier = Modifier.fillMaxWidth().heightIn(min = lx.tap)
                .clickable(role = Role.Button, onClickLabel = label) { open = !open }
                .padding(vertical = lx.u(0.8f)),
        )
        if (open) Column(Modifier.padding(start = lx.u(0.8f))) {
            for ((seq, it) in run.items) ToolRow(key, seq, it)
        }
    }
}

/** One tool call: its title and status; a tap fetches its whole text (or diff) and shows it here. */
@Composable
private fun ToolRow(key: Key, seq: Long, it: Item) {
    val lx = LxTheme.current
    var open by rememberSaveable(seq) { mutableStateOf(false) }
    var body by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(open) {
        if (open && body == null) Link.sessions.body(key, seq) { _, r ->
            body = r?.item?.let { full -> bodyText(full) + if (r.cut) "\n…" else "" } ?: bodyText(it)
        }
    }
    val line = listOfNotNull(it.title.ifBlank { it.toolKind ?: "tool" }, it.status?.takeIf { s -> s != "completed" }).joinToString(" · ")
    Column(Modifier.fillMaxWidth()) {
        LxText(
            (if (open) "▾ " else "▸ ") + line, Type.caption, lx.ink3, maxLines = 1,
            modifier = Modifier.fillMaxWidth().heightIn(min = lx.tap)
                .clickable(role = Role.Button, onClickLabel = line) { open = !open }
                .padding(vertical = lx.u(0.8f)),
        )
        if (open) Box(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(lx.radiusRow)).background(lx.ink(0.05f))
                .horizontalScroll(rememberScrollState()).padding(lx.u(0.6f)),
        ) { LxText(body ?: stringResource(R.string.loading), Type.data, lx.ink2) }
    }
}

/** The text a tool item carries: its own text, else its detail entries (content, diffs) as plain lines. */
private fun bodyText(it: Item): String {
    if (it.text.isNotBlank()) return it.text
    return it.detail.joinToString("\n") { d ->
        when {
            d["newText"] != null -> buildString {
                (d["path"] as? String)?.let { p -> append(p).append('\n') }
                (d["oldText"] as? String)?.lines()?.forEach { l -> append("- ").append(l).append('\n') }
                (d["newText"] as? String)?.lines()?.forEach { l -> append("+ ").append(l).append('\n') }
            }
            else -> (d["text"] as? String) ?: (d["content"] as? String) ?: d.toString()
        }
    }
}

@Composable
private fun PlanRow(it: Item) {
    val lx = LxTheme.current
    Column(Modifier.fillMaxWidth().padding(vertical = lx.u(0.3f))) {
        for (e in it.entries) {
            val mark = when (e.status) { "completed" -> "✓"; "in_progress" -> "›"; else -> "·" }
            LxText("$mark ${e.text}", Type.caption, if (e.status == "completed") lx.ink3 else lx.ink2, maxLines = 2)
        }
    }
}

/** The pictures on an item, as thumbnails fetched with `image`. */
@Composable
private fun Thumbs(key: Key, seq: Long, count: Int) {
    val lx = LxTheme.current
    Row(horizontalArrangement = Arrangement.spacedBy(lx.u(0.3f)), modifier = Modifier.padding(bottom = lx.u(0.3f))) {
        for (i in 0 until count.coerceAtMost(4)) {
            var bmp by remember(seq, i) { mutableStateOf<ImageBitmap?>(null) }
            LaunchedEffect(seq, i) {
                Link.sessions.image(key, seq, i) { _, r ->
                    r?.data?.let { d -> runCatching { BitmapFactory.decodeByteArray(d, 0, d.size)?.asImageBitmap() }.getOrNull()?.let { bmp = it } }
                }
            }
            val desc = stringResource(R.string.picture_n, i + 1)
            Box(Modifier.size(96.dp).clip(RoundedCornerShape(lx.radiusRow)).background(lx.ink(0.08f)).semantics { contentDescription = desc }) {
                bmp?.let { Image(it, null, contentScale = ContentScale.Crop, modifier = Modifier.size(96.dp)) }
            }
        }
    }
}
