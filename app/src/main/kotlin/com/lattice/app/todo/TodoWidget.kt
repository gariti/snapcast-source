package com.lattice.app.todo

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalSize
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionParametersOf
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.appWidgetBackground
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.lazy.LazyColumn
import androidx.glance.appwidget.lazy.items
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxHeight
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.semantics.contentDescription
import androidx.glance.semantics.semantics
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextDecoration
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import com.lattice.app.MainActivity
import com.lattice.app.R
import com.lattice.app.lx.ThemeStore
import kotlinx.coroutines.launch
import java.time.LocalDate

/**
 * Wiring shared by every way into the todo code (the app, the widget, its
 * actions, the worker, the add sheet): load the cache and the theme, and
 * redraw the widget whenever either changes.
 */
object Todos {
    fun init(context: Context) {
        val app = context.applicationContext
        ThemeStore.init(app)
        TodoStore.init(app)
        if (TodoStore.onChange == null) TodoStore.onChange = { ctx -> redraw(ctx) }
        if (ThemeStore.onChange == null) ThemeStore.onChange = { ctx -> redraw(ctx) }
    }

    fun redraw(ctx: Context) {
        TodoStore.scope.launch { runCatching { TodoWidget().updateAll(ctx) } }
    }

    /** MainActivity opened on the Todo page: [id] scrolled to, [DONE] = on its done fold, "" = the top. */
    const val EXTRA = "com.lattice.app.todo"
    const val DONE = "#done"

    fun openIntent(ctx: Context, id: String): Intent =
        Intent(ctx, MainActivity::class.java)
            .setAction("com.lattice.app.OPEN_TODO")
            // A distinct data URI per row: each row's PendingIntent is its own.
            .setData(Uri.parse("lattice-todo://open/" + Uri.encode(id.ifEmpty { "top" })))
            .putExtra(EXTRA, id)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
}

/**
 * The home-screen widget (W1–W5): the open todos grouped under their lists'
 * names (biggest list first, no list last), the API's order inside each, a
 * circle that finishes one (and takes it back), `+` for the add sheet, a row
 * tap for the Todo page. Drawn from the store's cache, so offline it shows
 * the last copy and says once how many changes wait. Glance's own pieces in
 * the system face (it cannot load Geist), in the desk's colours.
 */
class TodoWidget : GlanceAppWidget() {
    override val sizeMode: SizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        Todos.init(context)
        provideContent {
            val s by TodoStore.state.collectAsState()
            Content(context, s, ThemeStore.spec)
        }
    }

    private class Ink(spec: com.lattice.app.lx.ThemeSpec) {
        val ground = Color(spec.color("ground"))
        val ink = Color(spec.color("ink"))
        val accent = Color(spec.color("accent"))
        val caution = Color(spec.color("caution"))
        val ink2 = ink.copy(alpha = spec.ink2)
        val ink3 = ink.copy(alpha = spec.ink3)
    }

    @Composable
    private fun Content(ctx: Context, s: TodoStore.Snapshot, spec: com.lattice.app.lx.ThemeSpec) {
        val c = Ink(spec)
        val today = LocalDate.now()
        val rows = s.rows(today)
        val open = rows.count { !it.done }
        val size = LocalSize.current
        val tiny = size.height < 110.dp
        val twoLines = size.height >= 220.dp
        val (doneToday, _) = TodoText.doneBuckets(s.doneRows(), today)

        val header = when {
            s.offline ->
                if (s.ops.isEmpty()) ctx.getString(R.string.todo_offline) else ctx.getString(R.string.todo_offline_waiting, s.ops.size)
            !s.loaded || rows.isEmpty() -> ""
            else -> ctx.getString(R.string.todo_n_open, open)
        }
        val spokenHeader = when {
            s.offline && s.ops.isNotEmpty() -> ctx.getString(R.string.todo_a11y_offline_waiting, s.ops.size)
            s.offline -> ctx.getString(R.string.todo_a11y_offline)
            else -> listOf(ctx.getString(R.string.todo_title_word), header).filter { it.isNotEmpty() }.joinToString(", ")
        }

        Column(
            GlanceModifier.fillMaxSize().appWidgetBackground().cornerRadius(18.dp)
                .background(c.ground.copy(alpha = 0.84f))
                .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 6.dp),
        ) {
            // ── header: "todo  8 open" … + ──
            Row(GlanceModifier.fillMaxWidth().height(48.dp), verticalAlignment = Alignment.CenterVertically) {
                Row(
                    GlanceModifier.defaultWeight().fillMaxHeight()
                        .clickable(actionStartActivity(Todos.openIntent(ctx, "")))
                        .semantics { contentDescription = spokenHeader },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        ctx.getString(R.string.todo_title_word),
                        style = TextStyle(color = ColorProvider(c.accent), fontSize = 13.sp, fontWeight = FontWeight.Medium),
                    )
                    if (header.isNotEmpty()) {
                        Spacer(GlanceModifier.width(8.dp))
                        Text(header, style = TextStyle(color = ColorProvider(if (s.offline) c.caution else c.ink3), fontSize = 13.sp), maxLines = 1)
                    }
                }
                // + : 48 dp target, a 40 dp disc.
                Box(
                    GlanceModifier.size(48.dp)
                        .clickable(actionStartActivity(android.content.ComponentName(ctx, AddTodoActivity::class.java)))
                        .semantics { contentDescription = ctx.getString(R.string.todo_new) },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        GlanceModifier.size(40.dp).cornerRadius(20.dp).background(c.accent.copy(alpha = 0.22f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Image(ImageProvider(R.drawable.ic_todo_add), null, GlanceModifier.size(22.dp), colorFilter = ColorFilter.tint(ColorProvider(c.ink)))
                    }
                }
            }

            when {
                rows.isEmpty() -> Column(
                    GlanceModifier.fillMaxSize().padding(end = 8.dp)
                        .clickable(actionStartActivity(Todos.openIntent(ctx, Todos.DONE))),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    val (line1, line2) = if (!s.loaded) ctx.getString(R.string.todo_not_loaded) to ctx.getString(R.string.todo_not_loaded_body)
                    else ctx.getString(R.string.todo_nothing_open) to (if (doneToday.isNotEmpty()) ctx.getString(R.string.todo_n_done_today, doneToday.size) else "")
                    Text(line1, style = TextStyle(color = ColorProvider(c.ink2), fontSize = 14.sp))
                    if (line2.isNotEmpty()) Text(line2, style = TextStyle(color = ColorProvider(c.ink3), fontSize = 12.sp))
                }
                tiny -> LazyColumn(GlanceModifier.fillMaxSize()) {
                    items(rows.take(1), itemId = { it.todo.id.hashCode().toLong() }) { r -> TodoRow(ctx, r, today, c, twoLines) }
                }
                // Grouped by list (2026-12-12: "all todos are shown together"), biggest list first, no list last.
                else -> LazyColumn(GlanceModifier.fillMaxSize()) {
                    val sections = TodoText.sections(rows) { it.todo }
                    sections.forEach { (name, rs) ->
                        item(itemId = ("h:" + (name ?: "")).hashCode().toLong()) {
                            SectionHeader(ctx, name, rs.count { !it.done }, c)
                        }
                        items(rs, itemId = { it.todo.id.hashCode().toLong() }) { r -> TodoRow(ctx, r, today, c, twoLines, inList = name) }
                    }
                }
            }
        }
    }

    /** A list's name over its todos, the way the page's chips name it; spoken as "books, 10 open". */
    @Composable
    private fun SectionHeader(ctx: Context, name: String?, open: Int, c: Ink) {
        val label = name ?: ctx.getString(R.string.todo_no_list)
        Row(
            GlanceModifier.fillMaxWidth().padding(start = 4.dp, top = 8.dp, bottom = 2.dp)
                .semantics { contentDescription = label + ", " + ctx.getString(R.string.todo_n_open, open) },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(label, style = TextStyle(color = ColorProvider(c.accent), fontSize = 12.sp, fontWeight = FontWeight.Medium), maxLines = 1)
            Spacer(GlanceModifier.width(6.dp))
            Text(open.toString(), style = TextStyle(color = ColorProvider(c.ink3), fontSize = 12.sp), maxLines = 1)
        }
    }

    @Composable
    private fun TodoRow(ctx: Context, r: Row, today: LocalDate, c: Ink, twoLines: Boolean, inList: String? = null) {
        val t = r.todo
        val parts = TodoText.parts(t.text)
        // Under its list's header the caption doesn't say the list again.
        val cap = TodoText.caption(if (inList != null) t.copy(projects = t.projects.filter { it != inList }) else t, today)
        val caption = when {
            r.waiting && r.done -> ctx.getString(R.string.todo_done_waiting)
            r.waiting -> listOf(cap.text, ctx.getString(R.string.todo_waiting)).filter { it.isNotEmpty() }.joinToString(" · ")
            r.done -> ctx.getString(R.string.todo_done_now)
            else -> cap.text
        }
        val title = parts.title.ifEmpty { t.text }
        Row(GlanceModifier.fillMaxWidth().padding(vertical = 1.dp), verticalAlignment = Alignment.CenterVertically) {
            // The circle: 48 dp target, drawn 18 dp. Done → filled with a check.
            Box(
                GlanceModifier.size(48.dp)
                    .clickable(actionRunCallback<ToggleTodo>(actionParametersOf(ToggleTodo.ID to t.id, ToggleTodo.DONE to r.done)))
                    .semantics { contentDescription = ctx.getString(if (r.done) R.string.todo_a11y_undo else R.string.todo_a11y_mark_done, title) },
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    ImageProvider(if (r.done) R.drawable.ic_todo_checked else R.drawable.ic_todo_ring), null,
                    GlanceModifier.size(18.dp),
                    colorFilter = ColorFilter.tint(ColorProvider(if (r.done) c.accent else c.ink2)),
                )
            }
            Column(
                GlanceModifier.defaultWeight().padding(vertical = 5.dp)
                    .clickable(actionStartActivity(Todos.openIntent(ctx, t.id)))
                    .semantics { contentDescription = TodoText.spoken(t, today) },
            ) {
                Text(
                    title,
                    style = TextStyle(
                        color = ColorProvider(if (r.done) c.ink3 else c.ink), fontSize = 14.sp,
                        textDecoration = if (r.done) TextDecoration.LineThrough else TextDecoration.None,
                    ),
                    maxLines = if (twoLines) 2 else 1,
                )
                if (caption.isNotEmpty()) Text(
                    caption,
                    style = TextStyle(color = ColorProvider(if (cap.overdue && !r.done && !r.waiting) c.caution else c.ink3), fontSize = 12.sp),
                    maxLines = 1,
                )
            }
            if (t.priority.isNotEmpty()) Text(
                t.priority,
                style = TextStyle(color = ColorProvider(if (t.priority == "A") c.accent else c.ink3), fontSize = 13.sp, fontWeight = FontWeight.Medium),
                modifier = GlanceModifier.padding(start = 6.dp, end = 10.dp),
            ) else Spacer(GlanceModifier.width(10.dp))
        }
    }
}

/** The circle's tap: done, or (filled) undone. */
class ToggleTodo : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        Todos.init(context)
        val id = parameters[ID] ?: return
        if (parameters[DONE] == true) TodoStore.undo(id) else TodoStore.done(id)
    }

    companion object {
        val ID = ActionParameters.Key<String>("id")
        val DONE = ActionParameters.Key<Boolean>("done")
    }
}

class TodoWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = TodoWidget()

    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        TodoWork.schedulePeriodic(context)
    }

    override fun onUpdate(context: Context, appWidgetManager: android.appwidget.AppWidgetManager, appWidgetIds: IntArray) {
        super.onUpdate(context, appWidgetManager, appWidgetIds)
        Todos.init(context)
        TodoWork.schedulePeriodic(context)
        TodoStore.syncSoon(clearStruck = false)
    }

    override fun onDisabled(context: Context) {
        super.onDisabled(context)
        TodoWork.cancelPeriodic(context)
    }
}

/** Whether any todo widget is on the home screen. */
suspend fun hasTodoWidget(ctx: Context): Boolean =
    runCatching { GlanceAppWidgetManager(ctx).getGlanceIds(TodoWidget::class.java).isNotEmpty() }.getOrDefault(false)
