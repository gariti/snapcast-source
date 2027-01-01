package com.lattice.app

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.CompositionLocalProvider
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import com.lattice.app.lx.symbol
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.lattice.app.Convo.Pic
import com.lattice.app.SessProtocol.Item
import com.lattice.app.SessProtocol.Key
import com.lattice.app.SessProtocol.Kind
import com.lattice.app.lx.ButtonKind
import com.lattice.app.lx.Lx
import com.lattice.app.lx.LxButton
import com.lattice.app.lx.LxMenu
import com.lattice.app.lx.LxText
import com.lattice.app.lx.LxTheme
import com.lattice.app.lx.MenuItem
import com.lattice.app.lx.Type
import kotlinx.coroutines.delay

/**
 * A stable LazyColumn key for a transcript row. A step keeps its key when the
 * next one makes a run of it, and an item when a newer copy replaces it.
 */
fun rowKey(r: Sessions.Row): String = when (r) {
    is Sessions.Row.One -> (if (r.item.kind == Kind.Tool) "run:" else "i:") + (r.item.id ?: r.seq)
    is Sessions.Row.ToolRun -> "run:" + (r.items.first().second.id ?: r.firstSeq)
}

/** What every row of a view needs to know about it. */
class RowScene(
    val key: Key,
    /** The session's own directory, dropped from paths and commands. */
    val cwd: String,
    val harness: String,
    /** The helper whose view this is; null = the conversation. */
    val helper: String?,
    val state: String,
    /** The key of the newest row. */
    val newest: String?,
    val onHelper: (String) -> Unit,
    /** A message was held: Copy, Share. */
    val onHold: (Item) -> Unit,
    val onRestart: () -> Unit,
)

/** One transcript row, worded and folded as the desk's card has it ([Convo]). */
@Composable
fun TranscriptRow(sc: RowScene, row: Sessions.Row) {
    // A mockup's path means this desk's folder: another host's chat gets no link to it.
    val open = LocalOpenMockup.current.takeIf { sc.key.b.isEmpty() }
    CompositionLocalProvider(LocalOpenMockup provides open) { RowBody(sc, row) }
}

/** Opens a mockup (its path below the Mockups folder) in the Files card; null = not here. */
val LocalOpenMockup = staticCompositionLocalOf<((String) -> Unit)?> { null }

@Composable
private fun RowBody(sc: RowScene, row: Sessions.Row) {
    when (row) {
        is Sessions.Row.ToolRun -> ToolRunRow(sc, row)
        is Sessions.Row.One -> {
            val it = row.item
            when (it.kind) {
                Kind.User -> UserBubble(sc, row.seq, it)
                Kind.Agent -> if (it.openUrl != null) PageLink(it) else AgentText(sc, row.seq, it)
                Kind.Tool -> ToolRow(sc, row.seq, it)
                Kind.Plan -> PlanRow(it)
                Kind.Question, Kind.Form -> AnsweredRow(sc, it)
                Kind.Thought -> ThoughtRow(sc, row.seq, it)
                Kind.Subagent -> HelperRow(sc, it)
                Kind.Job -> JobRow(it)
                Kind.Brief -> BriefRow(sc, it)
                Kind.Notice -> NoticeRow(sc, it, Convo.restartable(it, rowKey(row) == sc.newest, sc.state))
                Kind.Unknown -> {}
            }
        }
    }
}

// ── messages ──────────────────────────────────────────────────────────────

fun copyMessage(ctx: Context, it: Item) {
    ctx.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("message", Convo.copyText(it)))
}

/** Hold a message for Copy and Share; TalkBack has both as actions on each part of it. */
@Composable
private fun holdable(sc: RowScene, it: Item): Pair<Modifier, Modifier> {
    val ctx = LocalContext.current
    val copy = stringResource(R.string.copy_message); val share = stringResource(R.string.share_message)
    val hold = Modifier.pointerInput(it.id, it.text) { detectTapGestures(onLongPress = { _ -> sc.onHold(it) }) }
    val spoken = Modifier.semantics {
        customActions = listOf(
            CustomAccessibilityAction(copy) { copyMessage(ctx, it); true },
            CustomAccessibilityAction(share) { PictureOut.shareText(ctx, Convo.copyText(it)); true },
        )
    }
    return hold to spoken
}

@Composable
private fun UserBubble(sc: RowScene, seq: Long, it: Item) {
    val lx = LxTheme.current
    val (hold, spoken) = holdable(sc, it)
    Box(Modifier.fillMaxWidth().padding(vertical = lx.u(0.35f)), contentAlignment = Alignment.CenterEnd) {
        Column(
            Modifier.widthIn(max = 320.dp)
                .clip(RoundedCornerShape(lx.u(0.9f)))
                .background(lx.accent(0.16f))
                .border(lx.hairline, lx.accent(0.35f), RoundedCornerShape(lx.u(0.9f)))
                .then(hold)
                .padding(horizontal = lx.u(0.8f), vertical = lx.u(0.5f)),
            verticalArrangement = Arrangement.spacedBy(lx.u(0.4f)),
        ) {
            if (it.images > 0) MessagePictures(sc, seq, it)
            if (it.text.isNotBlank()) MarkdownText(it.text, spoken)
        }
    }
}

@Composable
private fun AgentText(sc: RowScene, seq: Long, it: Item) {
    val lx = LxTheme.current
    val (hold, spoken) = holdable(sc, it)
    Column(Modifier.fillMaxWidth().then(hold).padding(vertical = lx.u(0.35f)), verticalArrangement = Arrangement.spacedBy(lx.u(0.45f))) {
        if (it.text.isNotBlank()) MarkdownText(it.text, spoken)
        if (it.images > 0) MessagePictures(sc, seq, it)
    }
}

/** A helper's instructions, first in its own view. */
@Composable
private fun BriefRow(sc: RowScene, it: Item) {
    val lx = LxTheme.current
    val (hold, spoken) = holdable(sc, it)
    Column(
        Modifier.fillMaxWidth().padding(vertical = lx.u(0.35f)).clip(RoundedCornerShape(lx.radiusRow)).background(lx.ink(0.05f)).then(hold).padding(lx.u(0.7f)),
        verticalArrangement = Arrangement.spacedBy(lx.u(0.4f)),
    ) {
        LxText(stringResource(R.string.brief_from), Type.caption, lx.ink2, maxLines = 1)
        MarkdownText(it.text, spoken)
    }
}

/** A page the agent opened on the desk: tap opens a web page in this phone's browser, a mockup in Files. */
@Composable
private fun PageLink(it: Item) {
    val lx = LxTheme.current
    val ctx = LocalContext.current
    val url = it.openUrl ?: return
    val web = url.startsWith("http://") || url.startsWith("https://")
    val openMockup = LocalOpenMockup.current
    val mockup = FilePaths.mockup(url)?.takeIf { openMockup != null }
    LineRow(
        title = it.openTitle?.ifBlank { null } ?: url, under = url.takeIf { _ -> !it.openTitle.isNullOrBlank() }, color = lx.roles.accent,
        onClickLabel = stringResource(if (mockup != null) R.string.open_here else R.string.open_in_browser),
        onClick = if (web) ({
            runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE)) }
                .onFailure { e -> Log.w("Transcript", "open page: $e") }
        }) else if (mockup != null) ({ openMockup?.invoke(mockup) }) else null,
    )
}

/** Markdown as drawn. Links open only on a tap. [each] is put on every block (its spoken actions). */
@Composable
fun MarkdownText(src: String, each: Modifier = Modifier) {
    val lx = LxTheme.current
    val blocks = remember(src) { Markdown.parse(src) }
    val box = RoundedCornerShape(lx.radiusRow)
    Column(verticalArrangement = Arrangement.spacedBy(lx.u(0.45f))) {
        for (b in blocks) when (b) {
            is Markdown.Block.Para -> Prose(b.spans, Type.body, each)
            is Markdown.Block.Heading -> Prose(b.spans, Type.heading, each.semantics { heading() })
            is Markdown.Block.Code -> Box(
                each.fillMaxWidth().clip(box).background(lx.ink(0.06f)).border(lx.hairline, lx.ink(0.14f), box)
                    .horizontalScroll(rememberScrollState()).padding(lx.u(0.6f)),
            ) { LxText(b.text, Type.data) }
            is Markdown.Block.Items -> Column(verticalArrangement = Arrangement.spacedBy(lx.u(0.2f))) {
                for ((marker, spans) in b.items) Row(each.semantics(mergeDescendants = true) {}, horizontalArrangement = Arrangement.spacedBy(lx.u(0.5f))) {
                    LxText(marker, Type.body, lx.ink3)
                    Box(Modifier.weight(1f)) { Prose(spans, Type.body) }
                }
            }
            is Markdown.Block.Table -> MdTable(b, each)
        }
    }
}

/** A table keeps its columns and scrolls sideways; TalkBack hears a row at a time, each cell after its column's name. */
@Composable
private fun MdTable(t: Markdown.Block.Table, each: Modifier) {
    val lx = LxTheme.current
    val n = maxOf(t.head.size, t.rows.maxOfOrNull { it.size } ?: 0)
    // A column is as wide as its longest cell, between limits: long words wrap, short ones stay narrow.
    val wide = remember(t) {
        (0 until n).map { c -> (listOf(t.head) + t.rows).maxOf { r -> r.getOrNull(c)?.let { Markdown.plain(it).length } ?: 0 }.coerceIn(3, 26) }
    }
    Column(each.horizontalScroll(rememberScrollState()).width(IntrinsicSize.Max)) {
        fun spoken(r: List<List<Markdown.Span>>) = r.mapIndexed { i, c ->
            listOfNotNull(t.head.getOrNull(i)?.let { Markdown.plain(it) }?.ifBlank { null }, Markdown.plain(c)).joinToString(": ")
        }.joinToString(", ")
        @Composable fun line(r: List<List<Markdown.Span>>, head: Boolean) {
            val say = if (head) r.joinToString(", ") { Markdown.plain(it) } else spoken(r)
            Row(Modifier.semantics(mergeDescendants = true) { contentDescription = say }) {
                for (c in 0 until n) Box(Modifier.width(lx.u(wide[c] * 0.62f + 1.1f)).padding(vertical = lx.u(0.35f)).padding(end = lx.u(0.8f))) {
                    r.getOrNull(c)?.let { Prose(it, if (head) Type.caption.copy(weight = FontWeight.SemiBold) else Type.caption) }
                }
            }
            Box(Modifier.fillMaxWidth().height(lx.hairline).background(lx.ink(if (head) 0.3f else 0.12f)))
        }
        line(t.head, true)
        t.rows.forEach { line(it, false) }
    }
}

@Composable
private fun Prose(spans: List<Markdown.Span>, role: com.lattice.app.lx.TypeRole, modifier: Modifier = Modifier) {
    val lx = LxTheme.current
    val text = annotated(lx, spans, LocalOpenMockup.current)
    BasicText(
        text, modifier,
        style = TextStyle(
            color = lx.roles.ink, fontFamily = lx.face, fontSize = lx.sp(role), fontWeight = role.weight,
            lineHeight = lx.sp(role) * role.lineHeight,
        ),
    )
}

private fun annotated(lx: Lx, spans: List<Markdown.Span>, openMockup: ((String) -> Unit)?): AnnotatedString = buildAnnotatedString {
    val link = TextLinkStyles(SpanStyle(color = lx.roles.accent, textDecoration = TextDecoration.Underline))
    for (s in spans) when (s) {
        is Markdown.Span.Text -> append(s.text)
        is Markdown.Span.Bold -> withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(s.text) }
        is Markdown.Span.Italic -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { append(s.text) }
        is Markdown.Span.Code -> withStyle(SpanStyle(fontFamily = lx.mono, background = lx.ink(0.08f))) { append(s.text) }
        is Markdown.Span.Link -> {
            val mockup = FilePaths.mockup(s.url)
            when {
                mockup == null -> withLink(LinkAnnotation.Url(s.url, link)) { append(s.text) }
                openMockup != null -> withLink(LinkAnnotation.Clickable("mockup", link) { openMockup(mockup) }) { append(s.text) }
                else -> append(s.text)
            }
        }
    }
}

// ── lines that open ───────────────────────────────────────────────────────

/** A line of the conversation that is not a message: words, and a mark when it opens. */
@Composable
private fun LineRow(
    title: String, under: String? = null, open: Boolean? = null, color: androidx.compose.ui.graphics.Color = LxTheme.current.ink3,
    lines: Int = 1, onClickLabel: String? = null, onClick: (() -> Unit)?,
) {
    val lx = LxTheme.current
    val opened = stringResource(R.string.opened); val shut = stringResource(R.string.shut)
    Row(
        Modifier.fillMaxWidth().heightIn(min = lx.tap)
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClickLabel = onClickLabel, onClick = onClick) else Modifier)
            .semantics(mergeDescendants = true) { if (open != null) stateDescription = if (open) opened else shut }
            .padding(vertical = lx.u(0.4f)),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(lx.u(0.4f)),
    ) {
        if (open != null) Icon(symbol(if (open) "expand_more" else "chevron_right")!!, null, Modifier.size(lx.u(1.3f)), tint = lx.ink2)
        Column(Modifier.weight(1f)) {
            LxText(title, Type.caption, color, maxLines = lines)
            if (under != null) LxText(under, Type.caption, lx.ink3, maxLines = 1)
        }
    }
}

/** Steps next to each other: what they came to, and under it the edits and the newest one. It opens in place. */
@Composable
private fun ToolRunRow(sc: RowScene, run: Sessions.Row.ToolRun) {
    val lx = LxTheme.current
    var open by rememberSaveable(run.items.first().second.id ?: run.firstSeq) { mutableStateOf(false) }
    val steps = run.steps.map { it.second }
    Column(Modifier.fillMaxWidth().animateContentSize(tween(lx.fast))) {
        LineRow(Convo.runSummary(steps), open = open, color = lx.ink2, lines = 2) { open = !open }
        Column(Modifier.padding(start = lx.u(0.8f))) {
            for ((seq, it) in Convo.shown(run, open)) androidx.compose.runtime.key(it.id ?: seq) {
                if (it.kind == Kind.Thought) ThoughtRow(sc, seq, it) else ToolRow(sc, seq, it)
            }
        }
    }
}

/** The whole item, fetched once when first asked for. */
@Composable
private fun whole(key: Key, seq: Long, it: Item, wanted: Boolean): Item? {
    var full by remember(it.id ?: seq, it.done, it.status) { mutableStateOf<Item?>(null) }
    LaunchedEffect(wanted, it.done, it.status) {
        if (wanted && full == null) Link.sessions.body(key, seq) { _, r -> full = r?.item ?: it }
    }
    return full
}

/** One step: its title, what it came to; an edit shows its first changed lines. A tap opens all of it. */
@Composable
private fun ToolRow(sc: RowScene, seq: Long, it: Item) {
    val lx = LxTheme.current
    var open by rememberSaveable(it.id ?: seq) { mutableStateOf(false) }
    val full = whole(sc.key, seq, it, open)
    val edit = Convo.isEdit(it)
    val diffs = remember(it) { if (edit) Convo.diffs(it) else emptyList() }
    val title = remember(it.title, sc.cwd) { Convo.drawnTitle(it, sc.cwd) }
    val state = when {
        it.status == "failed" -> stringResource(R.string.step_failed)
        Convo.stepRunning(it) -> stringResource(R.string.step_running)
        // Counts only of a whole diff: the desk cuts a long one short until it is opened.
        diffs.isNotEmpty() && !it.cut -> "+${diffs.sumOf { d -> d.added }} −${diffs.sumOf { d -> d.removed }}"
        else -> null
    }
    Column(Modifier.fillMaxWidth()) {
        LineRow(listOfNotNull(title, state).joinToString(" · "), open = open, color = if (it.status == "failed") lx.warnText else lx.ink3, lines = 2) { open = !open }
        when {
            open && full == null -> LxText(stringResource(R.string.loading), Type.caption, lx.ink3)
            open -> OpenStep(full!!)
            else -> for (d in diffs.take(2)) {
                val (lines, more) = Convo.preview(d)
                if (lines.isNotEmpty()) DiffBox(lines, more || it.cut)
            }
        }
    }
}

/** An open step: the whole command, its output, or the whole diff. */
@Composable
private fun OpenStep(it: Item) {
    val lx = LxTheme.current
    val text = remember(it) {
        listOfNotNull(
            it.title.takeIf { t -> it.toolKind == "execute" && t.length > 60 },
            it.text.ifBlank { null },
        ) + it.detail.filter { d -> d["newText"] == null }.mapNotNull { d -> (d["text"] ?: d["content"] ?: d["command"]) as? String }
    }.joinToString("\n\n")
    val diffs = remember(it) { Convo.diffs(it) }
    Column(verticalArrangement = Arrangement.spacedBy(lx.u(0.4f))) {
        if (text.isNotBlank()) Box(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(lx.radiusRow)).background(lx.ink(0.05f))
                .horizontalScroll(rememberScrollState()).padding(lx.u(0.6f)),
        ) { LxText(text, Type.data, lx.ink2) }
        for (d in diffs) { if (diffs.size > 1 && d.path != null) LxText(d.path, Type.caption, lx.ink2, maxLines = 2); DiffBox(d.lines.take(400), d.lines.size > 400 || it.cut) }
        if (text.isBlank() && diffs.isEmpty()) LxText(stringResource(R.string.step_nothing), Type.caption, lx.ink3)
    }
}

/** Changed lines: taken out with −, put in with +; the mark says it, the tint only helps. [whole]: long lines wrap and all are spoken, for what you are asked to allow. */
@Composable
internal fun DiffBox(lines: List<Convo.DiffLine>, more: Boolean, whole: Boolean = false) {
    val lx = LxTheme.current
    val out = stringResource(R.string.diff_out); val put = stringResource(R.string.diff_in)
    val said = remember(lines, more, whole) {
        lines.take(if (whole) lines.size else 12).joinToString("\n") { l -> when (l.mark) { '-' -> "$out ${l.text.trim()}"; '+' -> "$put ${l.text.trim()}"; else -> l.text.trim() } } + if (more) " …" else ""
    }
    Box(
        Modifier.fillMaxWidth().padding(bottom = lx.u(0.4f)).clip(RoundedCornerShape(lx.radiusRow)).background(lx.ink(0.05f))
            .semantics(mergeDescendants = true) { contentDescription = said }
            .then(if (whole) Modifier else Modifier.horizontalScroll(rememberScrollState())),
    ) {
        Column((if (whole) Modifier.fillMaxWidth() else Modifier.width(IntrinsicSize.Max)).padding(vertical = lx.u(0.4f))) {
            for (l in lines) LxText(
                (when (l.mark) { '-' -> "− "; '+' -> "+ "; else -> "  " }) + l.text.replace("\t", "    "),
                Type.data, if (l.mark == ' ') lx.ink3 else lx.roles.ink, maxLines = if (whole) Int.MAX_VALUE else 1,
                modifier = Modifier.fillMaxWidth()
                    .background(when (l.mark) { '-' -> lx.roles.warn.copy(alpha = 0.14f); '+' -> lx.roles.ok.copy(alpha = 0.14f); else -> androidx.compose.ui.graphics.Color.Transparent })
                    .padding(horizontal = lx.u(0.6f)),
            )
            if (more) LxText("…", Type.data, lx.ink3, modifier = Modifier.padding(horizontal = lx.u(0.6f)))
        }
    }
}

@Composable
private fun ThoughtRow(sc: RowScene, seq: Long, it: Item) {
    val lx = LxTheme.current
    var open by rememberSaveable(it.id ?: seq) { mutableStateOf(false) }
    val full = whole(sc.key, seq, it, open && it.cut)
    Column(Modifier.fillMaxWidth()) {
        LineRow(Convo.thought(it), open = if (it.text.isBlank()) null else open, onClick = if (it.text.isBlank()) null else ({ open = !open }))
        if (open) LxText((full ?: it).text.trim(), Type.caption, lx.ink2, modifier = Modifier.padding(start = lx.u(0.8f), bottom = lx.u(0.5f)))
    }
}

/** A helper the agent started; a tap opens its own view. */
@Composable
private fun HelperRow(sc: RowScene, it: Item) {
    val lx = LxTheme.current
    val id = it.agent
    LineRow(
        title = listOfNotNull(it.title.ifBlank { stringResource(R.string.helper) }, it.text.ifBlank { null }).joinToString(" · "),
        under = Convo.helper(it), color = if (it.status == "failed") lx.warnText else lx.ink2,
        onClickLabel = stringResource(R.string.open_helper), onClick = id?.let { a -> ({ sc.onHelper(a) }) },
    )
}

/** A long command the agent ran beside its work; a tap shows the command. */
@Composable
private fun JobRow(it: Item) {
    val lx = LxTheme.current
    var open by rememberSaveable(it.id ?: it.title) { mutableStateOf(false) }
    val has = it.text.isNotBlank()
    Column(Modifier.fillMaxWidth()) {
        LineRow(
            title = it.title.ifBlank { stringResource(R.string.long_command) }, under = Convo.job(it), open = if (has) open else null,
            color = if (it.status == "failed") lx.warnText else lx.ink2, onClick = if (has) ({ open = !open }) else null,
        )
        if (open) Box(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(lx.radiusRow)).background(lx.ink(0.05f)).horizontalScroll(rememberScrollState()).padding(lx.u(0.6f)),
        ) { LxText(it.text.trim(), Type.data, lx.ink2) }
    }
}

/** A question: open, that it waits (its answers are below); answered, what was said. */
@Composable
private fun AnsweredRow(sc: RowScene, it: Item) {
    val lx = LxTheme.current
    val lines = remember(it, sc.harness) { Convo.answers(it, sc.harness) }
    Column(
        Modifier.fillMaxWidth().padding(vertical = lx.u(0.35f)).clip(RoundedCornerShape(lx.radiusRow)).background(lx.ink(0.05f))
            .semantics(mergeDescendants = true) {}.padding(lx.u(0.7f)),
        verticalArrangement = Arrangement.spacedBy(lx.u(0.25f)),
    ) {
        LxText(it.title.ifBlank { it.text }.trim(), Type.caption, lx.ink2, maxLines = 4)
        val cmd = Convo.questionCommand(it)
        if (cmd.isNotEmpty()) LxText(Convo.stepLine(cmd, sc.cwd), Type.data, lx.ink2, maxLines = 3)
        if (lines.isEmpty()) LxText(stringResource(R.string.row_waits), Type.caption, lx.roles.accent)
        else for (l in lines) LxText(l, Type.body)
    }
}

/** Centred between hairlines; the newest one of a stopped agent carries Restart. */
@Composable
private fun NoticeRow(sc: RowScene, it: Item, restart: Boolean) {
    val lx = LxTheme.current
    val warn = restart || Convo.interrupted(it)
    Column(Modifier.fillMaxWidth().padding(vertical = lx.u(0.5f)), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(lx.u(0.6f))) {
            val rule = if (warn) lx.roles.warn.copy(alpha = 0.5f) else lx.ink(0.16f)
            Box(Modifier.weight(1f).height(lx.hairline).background(rule))
            LxText(
                Convo.notice(it, sc.harness), Type.caption, if (warn) lx.warnText else lx.ink3, align = TextAlign.Center,
                modifier = Modifier.weight(6f, fill = false),
            )
            Box(Modifier.weight(1f).height(lx.hairline).background(rule))
        }
        if (restart) LxButton(stringResource(R.string.restart_agent), modifier = Modifier.padding(top = lx.u(0.4f)), onClick = sc.onRestart)
    }
}

@Composable
private fun PlanRow(it: Item) {
    val lx = LxTheme.current
    val done = stringResource(R.string.plan_done); val now = stringResource(R.string.plan_now); val todo = stringResource(R.string.plan_todo)
    Column(Modifier.fillMaxWidth().padding(vertical = lx.u(0.3f))) {
        for (e in it.entries) {
            val mark = when (e.status) { "completed" -> "✓"; "in_progress" -> "›"; else -> "·" }
            val said = when (e.status) { "completed" -> done; "in_progress" -> now; else -> todo }
            LxText("$mark ${e.text}", Type.caption, if (e.status == "completed") lx.ink3 else lx.ink2, maxLines = 3, modifier = Modifier.semantics { contentDescription = "$said: ${e.text}" })
        }
    }
}

// ── pictures ──────────────────────────────────────────────────────────────

/** Pictures drawn on a message; the rest are a tap away, full screen. */
private const val DRAWN = 6

/** A message's pictures, each at its own shape and as wide as the message. A tap opens it full screen. */
@Composable
private fun MessagePictures(sc: RowScene, seq: Long, it: Item) {
    val lx = LxTheme.current
    val n = it.images
    val pics = remember(it) { Convo.pictures(listOf(seq to it), it.parent) }
    Column(verticalArrangement = Arrangement.spacedBy(lx.u(0.4f))) {
        for (p in pics.take(DRAWN)) MessagePicture(sc, p, n)
        if (n > DRAWN) LxButton(stringResource(R.string.more_pictures, n - DRAWN)) { PictureView.show(sc.key, sc.helper, pics[DRAWN]) }
    }
}

/** The preview of [p], fetched when it is not here yet, and whether that failed. */
@Composable
fun rememberPreview(key: SessProtocol.Key, p: Pic): Pair<ImageBitmap?, Boolean> {
    val ctx = LocalContext.current
    val linked by Link.sessions.connected.collectAsState()
    var bmp by remember(key, p.key) { mutableStateOf<ImageBitmap?>(Pictures.cached(key, p)) }
    var failed by remember(key, p.key) { mutableStateOf(false) }
    // Again when the link is back, and after a look full screen (which may have fetched it).
    LaunchedEffect(key, p.key, linked, PictureView.open == null) {
        if (bmp != null || !linked) return@LaunchedEffect
        failed = false
        for (wait in Pictures.AGAIN) {
            bmp = Pictures.preview(ctx, key, p)
            failed = bmp == null
            if (!failed) break
            delay(wait)
        }
    }
    return bmp to failed
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MessagePicture(sc: RowScene, p: Pic, n: Int) {
    val lx = LxTheme.current
    val (bmp, failed) = rememberPreview(sc.key, p)
    val desc = if (n > 1) stringResource(R.string.picture_of_n, p.index + 1, n) else stringResource(R.string.picture)
    // Its own shape, known or not yet; a tall one stops at about half a screen, a tiny one is not blown up.
    val shape = bmp?.let { it.width.toFloat() / it.height } ?: Pictures.shape(sc.key, p) ?: (4f / 3f)
    val tallest = lx.u(26f)
    val widest = minOf(tallest * shape, bmp?.takeIf { it.width < 160 }?.let { it.width.dp } ?: 2000.dp)
    Box(
        Modifier.widthIn(max = widest).fillMaxWidth().aspectRatio(shape)
            .clip(RoundedCornerShape(lx.radiusRow)).background(lx.ink(0.08f))
            .combinedClickable(
                role = Role.Image, onClickLabel = stringResource(R.string.open_full_screen),
                onLongClickLabel = stringResource(R.string.picture_hold), onLongClick = { PictureHold.held = sc.key to p },
            ) { PictureView.show(sc.key, sc.helper, p) }
            .semantics { contentDescription = desc },
        contentAlignment = Alignment.Center,
    ) {
        val b = bmp
        if (b != null) Image(b, null, contentScale = ContentScale.Fit, modifier = Modifier.matchParentSize())
        else LxText(stringResource(if (failed) R.string.picture_not_here else R.string.loading), Type.caption, lx.ink2, align = TextAlign.Center)
    }
}

/** What holding a message offers. */
@Composable
fun MessageMenu(item: Item?, onDismiss: () -> Unit, onCopied: () -> Unit) {
    val ctx = LocalContext.current
    var last by remember { mutableStateOf(item) }
    if (item != null) last = item
    LxMenu(
        shown = item != null, title = stringResource(R.string.message),
        items = last?.let {
            listOf(
                MenuItem(stringResource(R.string.copy)) { copyMessage(ctx, it); if (Build.VERSION.SDK_INT < 33) onCopied() },   // newer ones say so themselves
                MenuItem(stringResource(R.string.share)) { PictureOut.shareText(ctx, Convo.copyText(it)) },
            )
        }.orEmpty(),
        onDismiss = onDismiss,
    )
}
