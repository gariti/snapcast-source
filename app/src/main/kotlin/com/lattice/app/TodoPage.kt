package com.lattice.app

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.lattice.app.lx.LxChip
import com.lattice.app.lx.LxDoorRow
import com.lattice.app.lx.LxEmptyState
import com.lattice.app.lx.LxIconButton
import com.lattice.app.lx.LxSect
import com.lattice.app.lx.LxStatus
import com.lattice.app.lx.LxText
import com.lattice.app.lx.LxTheme
import com.lattice.app.lx.StatusTone
import com.lattice.app.lx.Type
import com.lattice.app.lx.symbol
import com.lattice.app.todo.Row as TodoRow
import com.lattice.app.todo.Todo
import com.lattice.app.todo.TodoStore
import com.lattice.app.todo.TodoText
import com.lattice.app.todo.Todos
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.time.LocalDate
import java.util.Date

/** One entry of the page's list, so a widget row's todo can be scrolled to by index. */
private sealed class Entry(val key: String) {
    class Open(val row: TodoRow) : Entry("o:" + row.todo.id)
    class Fold(val label: String) : Entry("fold")
    class Sect(val label: String) : Entry("s:$label")
    class Done(val todo: Todo) : Entry("d:" + todo.id)
    class More(val n: Int) : Entry("more")
}

/**
 * The Todo page (lattice-phone-todo T1–T7): one detent left of the Desk.
 * The open todos in the API's order, project chips that filter, a fold for
 * what was done this week, and the session list's field at the bottom for a
 * new one. The circle is done and undo; a row finished here stays struck in
 * place until you leave the page. Offline it draws from the store's cache
 * and the header says once how many changes wait.
 *
 * Not drawn from the mock: tap-to-edit and the long-press verbs (priority,
 * due, move, delete). The notes API has add / done / undo only.
 */
@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun TodoPage(app: AppState, actions: List<CustomAccessibilityAction>, onTurn: (Int) -> Unit) {
    val lx = LxTheme.current
    val ctx = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val s by TodoStore.state.collectAsState()
    val today = LocalDate.now()

    // Entering refreshes (a change made on the desk shows); leaving moves the struck rows to the done fold (T3).
    LaunchedEffect(Unit) { Todos.init(ctx); TodoStore.sync(clearStruck = false) }
    DisposableEffect(Unit) { onDispose { TodoStore.clearStruck() } }

    val prefs = remember { Prefs.of(ctx) }
    var filter by rememberSaveable { mutableStateOf(prefs.getString(KEY_FILTER, null)) }
    fun setFilter(p: String?) { filter = p; prefs.edit().putString(KEY_FILTER, p).apply() }

    val rows = s.rows(today)
    val openRows = rows.filter { !it.done }
    val projects = TodoText.projectCounts(openRows.map { it.todo })
    // A remembered filter whose project has nothing left (open or struck here) clears itself.
    val f = filter?.takeIf { p -> rows.any { p in it.todo.projects } }
    val shown = if (f == null) rows else rows.filter { f in it.todo.projects }
    val (doneToday0, week0) = TodoText.doneBuckets(s.doneRows(), today)
    val doneToday = if (f == null) doneToday0 else doneToday0.filter { f in it.projects }
    val week = if (f == null) week0 else week0.filter { f in it.projects }

    var foldOpen by rememberSaveable { mutableStateOf(false) }
    var weekAll by rememberSaveable { mutableStateOf(false) }
    var highlight by remember { mutableStateOf<String?>(null) }
    var refreshing by remember { mutableStateOf(false) }

    val entries = buildList {
        shown.forEach { add(Entry.Open(it)) }
        val n = doneToday.size
        val fold = when {
            n > 0 && f != null -> ctx.getString(R.string.todo_n_done_today_in, n, f)
            n > 0 -> ctx.getString(R.string.todo_n_done_today, n)
            week.isNotEmpty() -> ctx.getString(R.string.todo_n_done_week, week.size)
            else -> null
        }
        if (fold != null && !foldOpen) add(Entry.Fold(fold))
        if (foldOpen) {
            if (doneToday.isNotEmpty()) { add(Entry.Sect(ctx.getString(R.string.todo_done_today_sect, doneToday.size))); doneToday.forEach { add(Entry.Done(it)) } }
            if (week.isNotEmpty()) {
                add(Entry.Sect(ctx.getString(R.string.todo_this_week_sect, week.size)))
                val w = if (weekAll) week else week.take(1)
                w.forEach { add(Entry.Done(it)) }
                if (w.size < week.size) add(Entry.More(week.size - w.size))
            }
        }
    }

    // A widget row opened the page: scroll to that todo and outline it once; the empty widget opens the done fold.
    val list = rememberLazyListState()
    LaunchedEffect(app.todoFocus, s.loaded) {
        val want = app.todoFocus ?: return@LaunchedEffect
        if (want == Todos.DONE) { foldOpen = true; app.todoFocus = null; return@LaunchedEffect }
        if (want.isEmpty()) { app.todoFocus = null; return@LaunchedEffect }
        if (!s.loaded && rows.none { it.todo.id == want }) return@LaunchedEffect
        if (f != null && shown.none { it.todo.id == want }) setFilter(null)
        app.todoFocus = null
        delay(50)
        val i = entries.indexOfFirst { it.key == "o:$want" }
        if (i >= 0) { list.animateScrollToItem(i); highlight = want }
    }

    // ── the field ───────────────────────────────────────────────────────────
    var text by rememberSaveable { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    val intoView = remember { BringIntoViewRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val dict = rememberDictation { t -> text = if (text.isBlank()) t else "$text $t" }
    val dictating by DictationService.active.collectAsState()
    fun field() {
        focus.requestFocus()
        keyboard?.show()
        scope.launch { delay(250); intoView.bringIntoView() }
    }
    fun submit() {
        val typed = text.trim()
        if (typed.isEmpty()) return
        // Inside a filter what you add lands in that project (T4).
        val full = if (f != null && TodoText.listIn(typed) == null) "$typed +$f" else typed
        val id = TodoStore.add(full, "")
        view.announceForAccessibility(
            ctx.getString(R.string.todo_a11y_added, TodoText.spoken(TodoText.local("", TodoText.normalize(full, today), "", today), today)),
        )
        text = ""
        if (id != null) scope.launch {
            delay(50)
            list.animateScrollToItem(0)  // adds sit at the top until sent (W5)
            highlight = id
        }
    }

    val time = remember(s.fetchedAt) { if (s.fetchedAt > 0) DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(s.fetchedAt)) else "" }
    val open = openRows.size
    val caption = when {
        s.offline && time.isNotEmpty() -> if (s.ops.isNotEmpty()) stringResource(R.string.todo_offline_from, s.ops.size, time) else stringResource(R.string.todo_offline_since, time)
        s.offline -> if (s.ops.isNotEmpty()) stringResource(R.string.todo_offline_waiting, s.ops.size) else stringResource(R.string.todo_offline)
        f != null -> stringResource(R.string.todo_n_in_on, shown.count { !it.done }, f)
        !s.loaded || open == 0 -> stringResource(R.string.todo_on)
        else -> stringResource(R.string.todo_n_open_on, open)
    }
    val pane = if (s.offline) stringResource(R.string.todo_a11y_pane_offline, s.ops.size, time) else stringResource(R.string.todo_a11y_pane, open)
    val placeholder = if (f != null) stringResource(R.string.todo_new_in, f) else stringResource(R.string.todo_new)
    val tokens = remember(lx.roles.accent) { TodoTokens(lx.roles.accent) }

    PageFrame(
        title = stringResource(R.string.todo_title_word),
        caption = AnnotatedString(caption),
        paneName = pane,
        actions = actions, onTurn = onTurn,
        bottom = {
            dict.failure?.let { LxStatus(it, StatusTone.Error) }
            if (text.isNotBlank()) TodoComposeChips(text, today, projects.map { it.first }) { text = it }
            PromptField(
                text, { text = it }, placeholder,
                leading = { SmallIcon("add", placeholder) { field() } },
                modifier = Modifier.bringIntoViewRequester(intoView), focus = focus,
                visualTransformation = tokens,
                onEnter = { submit() },
            )
            BandRow(if (dictating && dict.mine) stringResource(R.string.hearing_you) else null) {
                if (text.isNotBlank()) LxIconButton(symbol("arrow_upward")!!, stringResource(R.string.todo_add), primary = true) { submit() }
                else LxIconButton(
                    symbol("mic")!!, SessionLogic.Btn.Dictate.description, primary = true, live = dictating && dict.mine,
                    gesture = Modifier.dictateGesture(dict, true),
                ) { if (dictating) dict.stop() else { dict.latched = true; dict.start() } }
            }
        },
    ) {
        // Project chips (T4): your projects by how many open todos each holds; none when nothing is open.
        if (projects.isNotEmpty()) {
            LazyRow(Modifier.fillMaxWidth().padding(bottom = lx.u(0.4f)), horizontalArrangement = Arrangement.spacedBy(lx.u(0.4f))) {
                item(key = "all") {
                    LxChip(
                        "${stringResource(R.string.todo_all)} $open", on = f == null,
                        state = stringResource(R.string.todo_chip_state, open, stringResource(if (f == null) R.string.todo_on_word else R.string.todo_off_word)),
                    ) { setFilter(null) }
                }
                items(projects, key = { "p:" + it.first }) { (p, n) ->
                    LxChip(
                        "$p $n", on = f == p,
                        state = stringResource(R.string.todo_chip_state, n, stringResource(if (f == p) R.string.todo_on_word else R.string.todo_off_word)),
                    ) { setFilter(if (f == p) null else p) }
                }
            }
        }
        PullToRefreshBox(
            isRefreshing = refreshing,
            onRefresh = { scope.launch { refreshing = true; TodoStore.sync(clearStruck = true); refreshing = false } },
            modifier = Modifier.weight(1f).fillMaxWidth(),
        ) {
            when {
                !s.loaded && rows.isEmpty() -> Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center) {
                    LxEmptyState(headline = stringResource(R.string.todo_not_loaded), footnote = stringResource(R.string.todo_not_loaded_body))
                }
                else -> LazyColumn(Modifier.fillMaxSize(), state = list) {
                    if (shown.isEmpty()) item(key = "empty") {
                        // T6: one sentence where the list would be, the done fold under it.
                        Box(Modifier.fillMaxWidth().heightIn(min = lx.u(10f)), contentAlignment = Alignment.Center) {
                            LxStatus(stringResource(R.string.todo_nothing_open))
                        }
                    }
                    items(entries, key = { it.key }) { e ->
                        when (e) {
                            is Entry.Open -> TodoRowView(
                                todo = e.row.todo, done = e.row.done, waiting = e.row.waiting, today = today, hideProject = f,
                                outline = highlight == e.row.todo.id, onOutlined = { if (highlight == e.row.todo.id) highlight = null },
                            ) { if (e.row.done) TodoStore.undo(e.row.todo.id) else TodoStore.done(e.row.todo.id) }
                            is Entry.Fold -> LxDoorRow(e.label, trailing = "▸", dim = true) { foldOpen = true }
                            is Entry.Sect -> LxSect(e.label, modifier = Modifier.padding(top = lx.u(0.5f)))
                            is Entry.Done -> TodoRowView(
                                todo = e.todo, done = true, waiting = false, today = today, hideProject = f, fromFold = true,
                            ) { TodoStore.undo(e.todo.id) }
                            is Entry.More -> LxDoorRow(stringResource(R.string.todo_more_week, e.n), trailing = "▸", dim = true) { weekAll = true }
                        }
                    }
                }
            }
        }
    }
}

private const val KEY_FILTER = "todo_filter"

/**
 * One todo: the circle (48 dp target, drawn 18 dp; done = filled with a
 * check, tap again = undo), the words, the caption (due · project ·
 * context · note; "overdue · Wed" in the caution colour), the priority
 * letter on the right. [outline] draws a rim once (a todo just added or
 * opened from the widget), then [onOutlined].
 */
@Composable
private fun TodoRowView(
    todo: Todo,
    done: Boolean,
    waiting: Boolean,
    today: LocalDate,
    hideProject: String?,
    fromFold: Boolean = false,
    outline: Boolean = false,
    onOutlined: () -> Unit = {},
    onToggle: () -> Unit,
) {
    val lx = LxTheme.current
    val ctx = LocalContext.current
    val parts = TodoText.parts(todo.text)
    val title = parts.title.ifEmpty { todo.text }
    val cap = TodoText.caption(todo, today, hideProject)
    val captionText: AnnotatedString = when {
        fromFold -> AnnotatedString(TodoText.doneCaption(todo, today, hideProject))
        waiting && done -> AnnotatedString(stringResource(R.string.todo_done_waiting))
        done -> AnnotatedString(stringResource(R.string.todo_done_now))
        else -> buildAnnotatedString {
            if (cap.due.isNotEmpty()) withStyle(SpanStyle(color = if (cap.overdue) lx.cautionText else lx.ink3)) { append(cap.due) }
            if (cap.rest.isNotEmpty()) { if (cap.due.isNotEmpty()) append(" · "); append(cap.rest) }
            if (waiting) { if (length > 0) append(" · "); append(stringResource(R.string.todo_waiting)) }
        }
    }
    val rim by animateFloatAsState(if (outline) 0.8f else 0f, tween(if (lx.reduceMotion) 0 else 300), label = "todoRim")
    LaunchedEffect(outline) { if (outline) { delay(1600); onOutlined() } }
    val toggleLabel = ctx.getString(if (done) R.string.todo_a11y_undo else R.string.todo_a11y_mark_done, title)
    val spoken = if (done && !fromFold) ctx.getString(R.string.todo_a11y_done, title) else TodoText.spoken(todo, today)
    Row(
        Modifier.fillMaxWidth().heightIn(min = lx.rowHeight)
            .clip(RoundedCornerShape(lx.radiusRow))
            .border(1.dp, lx.roles.accent.copy(alpha = rim), RoundedCornerShape(lx.radiusRow))
            .semantics { customActions = listOf(CustomAccessibilityAction(toggleLabel) { onToggle(); true }) },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TodoCircle(done, toggleLabel, onToggle)
        Column(
            Modifier.weight(1f).padding(vertical = lx.u(0.45f))
                .semantics(mergeDescendants = true) { contentDescription = spoken },
        ) {
            val body = Type.body
            androidx.compose.material3.Text(
                title,
                color = if (done) lx.ink3 else lx.roles.ink,
                fontFamily = lx.face, fontSize = lx.sp(body), fontWeight = FontWeight.Medium,
                lineHeight = lx.sp(body) * 1.3f,
                textDecoration = if (done) TextDecoration.LineThrough else null,
            )
            if (captionText.isNotEmpty()) androidx.compose.material3.Text(
                captionText,
                color = lx.ink3, fontFamily = lx.face, fontSize = lx.sp(Type.caption), lineHeight = lx.sp(Type.caption) * Type.caption.lineHeight,
                maxLines = 2,
            )
        }
        if (todo.priority.isNotEmpty()) LxText(
            todo.priority, Type.caption.copy(weight = FontWeight.Medium),
            if (todo.priority == "A" && !done) lx.roles.accent else lx.ink3,
            modifier = Modifier.padding(start = lx.u(0.4f), end = lx.u(0.6f)),
        )
    }
}

/** The done / undo circle: a 48 dp target, drawn 18 dp. */
@Composable
fun TodoCircle(done: Boolean, label: String, onClick: () -> Unit) {
    val lx = LxTheme.current
    val ring = lx.ink2
    val fill = lx.roles.accent
    Box(
        Modifier.size(lx.tap).clip(RoundedCornerShape(lx.radiusButton))
            .clickable(role = Role.Checkbox, onClickLabel = label, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(18.dp)) {
            if (done) drawCircle(fill) else drawCircle(ring, style = Stroke(width = 1.5.dp.toPx()))
        }
        if (done) Icon(Icons.Outlined.Check, null, Modifier.size(13.dp), tint = lx.roles.onAccent)
    }
}

/**
 * Under a field with text in it (T2, W6): what the tokens mean ("in
 * health", "due Mon Dec 14"), then a chip per list, by name: tap one to
 * file the draft there, the lit one again to take it out (2026-12-12: the
 * A / B / C priority chips read as nonsense, and no todo had a priority).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TodoComposeChips(text: String, today: LocalDate, lists: List<String>, onText: (String) -> Unit) {
    val lx = LxTheme.current
    val cur = TodoText.listIn(text)
    FlowRow(
        Modifier.fillMaxWidth().padding(bottom = lx.u(0.4f)),
        horizontalArrangement = Arrangement.spacedBy(lx.u(0.4f)),
        verticalArrangement = Arrangement.spacedBy(lx.u(0.3f)),
    ) {
        // The list is drawn once, as its lit chip; the readback says the rest.
        TodoText.readback(text, today).filter { cur == null || cur !in lists || it != "in $cur" }.forEach { w ->
            Box(Modifier.heightIn(min = lx.tap).padding(horizontal = lx.u(0.3f)), contentAlignment = Alignment.Center) {
                LxText(w, Type.caption, lx.roles.accent, maxLines = 1)
            }
        }
        Spacer(Modifier.weight(1f))
        lists.forEach { p ->
            LxChip(
                p, on = cur == p,
                state = stringResource(R.string.todo_list_chip, p) + ", " + stringResource(if (cur == p) R.string.todo_on_word else R.string.todo_off_word),
            ) { onText(TodoText.withList(text, if (cur == p) null else p)) }
        }
    }
}

/** todo.txt tokens (`+project`, `@context`, `due:…`) in the accent as you type (T2). */
class TodoTokens(private val accent: Color) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        val out = buildAnnotatedString {
            append(text.text)
            Regex("(?<!\\S)\\S+").findAll(text.text).forEach { m ->
                if (TodoText.isToken(m.value)) addStyle(SpanStyle(color = accent), m.range.first, m.range.last + 1)
            }
        }
        return TransformedText(out, OffsetMapping.Identity)
    }

    override fun equals(other: Any?) = other is TodoTokens && other.accent == accent
    override fun hashCode() = accent.hashCode()
}
