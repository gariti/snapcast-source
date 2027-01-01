package com.lattice.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.outlined.Checklist
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Keyboard
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.TextFields
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.text.AnnotatedString
import com.lattice.app.lx.LxDoorRow
import com.lattice.app.lx.LxField
import com.lattice.app.lx.LxIconButton
import com.lattice.app.lx.LxSect
import com.lattice.app.lx.LxStatus
import com.lattice.app.lx.LxTheme
import com.lattice.app.lx.StatusTone
import org.json.JSONObject

/**
 * The compositor app-id every dispatched agent's terminal carries. The Wrangler
 * opens a `foot` whose app-id is this plus the tmux session name
 * (`scripts/wrangler-dispatch.sh`), which is the whole of how the phone knows
 * an agent session when it sees one.
 */
const val AGENT_APP_PREFIX = "tmux-attach-"

/** How many window rows show before "N more windows". */
private const val WINDOWS_SHOWN = 4

/**
 * The Desk page (frame G): the first dial detent, everything the app did
 * before sessions except the mirror. Three sections of rows, each a title
 * and a line saying what it does: control the desk, the windows on it, this
 * phone. A window the phone can show (a terminal agent, a web page) opens
 * here, filling the body; Back returns to the rows.
 */
@Composable
fun DeskPage(
    app: AppState,
    ready: Boolean,
    actions: List<CustomAccessibilityAction>,
    onTurn: (Int) -> Unit,
    onSheet: (Sheet, Long?) -> Unit,
    onTodo: () -> Unit = {},
) {
    val lx = LxTheme.current
    val ctx = LocalContext.current
    val desk by Link.desk.collectAsState()
    val todos by com.lattice.app.todo.TodoStore.state.collectAsState()
    val listening by ListenService.active.collectAsState()
    val sending by AudioCaptureService.state.collectAsState()
    var hereId by rememberSaveable { mutableStateOf<Long?>(null) }
    var allWindows by rememberSaveable { mutableStateOf(false) }
    val here = desk.windows.firstOrNull { it.id == hereId }
    LaunchedEffect(hereId, here) { if (hereId != null && here == null && desk.windows.isNotEmpty()) hereId = null }
    // Back leaves the view (the stage's chain, BackNav); a web page with history goes back a page first.
    val webBack = remember { mutableStateOf<(() -> Boolean)?>(null) }
    val slots = LocalBackSlots.current
    DisposableEffect(here != null, slots) {
        val leave: () -> Unit = { if (webBack.value?.invoke() != true) hereId = null }
        if (here != null) slots.deskView = leave
        onDispose { if (slots.deskView === leave) slots.deskView = null }
    }

    val term = here?.takeIf { it.app.startsWith(AGENT_APP_PREFIX) }
    val web = if (term == null) webPageFor(here) else null
    DisposableEffect(term?.app) {
        DeskState.termSession = term?.app
        onDispose { DeskState.termSession = null }
    }

    val host = Names.host(app.host)
    val caption = linkCaption(app)
    if (here != null && (term != null || web != null)) {
        HereView(app, ready, here, term != null, web, actions, onTurn, webBack)
        return
    }

    PageFrame(
        title = stringResource(R.string.desk_title),
        caption = AnnotatedString(caption),
        paneName = stringResource(R.string.desk_title),
        actions = actions, onTurn = onTurn,
    ) {
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())) {
            LxSect(stringResource(R.string.sect_control))
            LxDoorRow(
                stringResource(R.string.keys_title), stringResource(R.string.keys_caption),
                icon = Icons.Outlined.Keyboard, enabled = ready,
            ) { onSheet(Sheet.Keyboard, null) }
            val front = desk.focused?.let { Names.windowTitle(it) }
            LxDoorRow(
                stringResource(R.string.say_title),
                if (front != null) stringResource(R.string.say_caption, front) else stringResource(R.string.say_caption_front),
                icon = Icons.Outlined.TextFields, enabled = ready,
            ) { onSheet(Sheet.SendText, null) }
            LxDoorRow(
                stringResource(R.string.ears_title),
                when {
                    listening && sending is ConnectionState.Connected -> stringResource(R.string.sound_both)
                    listening -> stringResource(R.string.sound_listening)
                    sending is ConnectionState.Connected -> stringResource(R.string.sound_sending)
                    else -> stringResource(R.string.ears_caption)
                },
                icon = Icons.AutoMirrored.Outlined.VolumeUp,
            ) { onSheet(Sheet.Sound, null) }

            Spacer(Modifier.height(lx.u(0.8f)))
            val wins = desk.windows.sortedWith(compareByDescending<Link.Win> { it.focused }.thenByDescending { it.visible })
            LxSect(stringResource(R.string.sect_windows, wins.size), dim = !ready)
            val shown = if (allWindows || wins.size <= WINDOWS_SHOWN + 1) wins else wins.take(WINDOWS_SHOWN)
            for (w in shown) {
                val canHere = w.app.startsWith(AGENT_APP_PREFIX) || webPageFor(w) != null
                LxDoorRow(
                    title = Names.windowTitle(w),
                    caption = Names.windowKind(w) + if (!w.visible) " · " + ctx.getString(R.string.hidden) else "",
                    trailing = when {
                        w.focused -> stringResource(R.string.in_front)
                        canHere -> stringResource(R.string.open_here)
                        else -> null
                    },
                    trailingColor = if (canHere) lx.roles.accent else null,
                    current = w.focused, dim = !w.visible, enabled = ready,
                    longClickLabel = stringResource(R.string.window_verbs),
                    onLongClick = { onSheet(Sheet.Window, w.id) },
                ) {
                    if (!w.visible) Link.act("ShowWindow", "id" to w.id)
                    Link.act("FocusWindow", "id" to w.id)
                    if (canHere) hereId = w.id
                }
            }
            if (shown.size < wins.size) LxDoorRow(
                stringResource(R.string.more_windows, wins.size - shown.size), trailing = "▸",
            ) { allWindows = true }
            if (wins.isEmpty()) LxStatus(stringResource(if (ready) R.string.no_windows else R.string.not_linked))

            Spacer(Modifier.height(lx.u(0.8f)))
            LxSect(stringResource(R.string.sect_phone))
            // The door to the Todo page (one detent left of here; lattice-phone-todo T1).
            val openTodos = todos.rows(java.time.LocalDate.now()).count { !it.done }
            LxDoorRow(
                stringResource(R.string.todo_page),
                if (todos.loaded) stringResource(R.string.todo_door_caption, openTodos) else stringResource(R.string.todo_door_caption_none),
                icon = Icons.Outlined.Checklist,
            ) { onTodo() }
            LxDoorRow(
                stringResource(R.string.files_title), stringResource(R.string.files_caption),
                icon = Icons.Outlined.Folder,
            ) { onSheet(Sheet.Files, null) }
            LxDoorRow(
                stringResource(R.string.pairing_title),
                if (ready) stringResource(R.string.linked_to, host) else stringResource(R.string.not_linked),
                icon = Icons.Outlined.Link,
            ) { onSheet(Sheet.Pairing, null) }
            LxDoorRow(
                stringResource(R.string.settings_title), stringResource(R.string.settings_caption),
                icon = Icons.Outlined.Settings,
            ) { onSheet(Sheet.Settings, null) }
            Spacer(Modifier.height(lx.u(1f)))
        }
    }
}

/** A desk window shown here: the agent's terminal as text, or the web page itself. Back returns. */
@Composable
private fun HereView(
    app: AppState,
    ready: Boolean,
    w: Link.Win,
    isTerm: Boolean,
    webPage: WebPage?,
    actions: List<CustomAccessibilityAction>,
    onTurn: (Int) -> Unit,
    webBack: androidx.compose.runtime.MutableState<(() -> Boolean)?>,
) {
    val lx = LxTheme.current
    val web = rememberWebController()
    DisposableEffect(web) {
        webBack.value = { web.goBack() }
        onDispose { webBack.value = null }
    }
    var webTitle by remember { mutableStateOf<String?>(null) }
    val termScreen by Link.term.collectAsState()
    val termError by Link.termError.collectAsState()
    var termKeyboard by remember { mutableStateOf(false) }
    var refused by remember { mutableStateOf(false) }

    // The terminal follows the window while it is open here; a lost "open"
    // (a link or bridge restart) is asked again when no first screen came.
    LaunchedEffect(w.app, ready, isTerm) { if (isTerm && ready) Link.term(w.app) else Link.termClose() }
    DisposableEffect(Unit) { onDispose { Link.termClose() } }
    LaunchedEffect(w.app, ready, isTerm) {
        while (isTerm && ready) {
            kotlinx.coroutines.delay(3000)
            val now = System.currentTimeMillis()
            if (Link.lastTermAt == 0L && now - Link.termAskedAt > 6000) Link.termReopen()
        }
    }
    // The terminal's text size survives the app being killed; written when the pinch settles.
    LaunchedEffect(app.termZoom) {
        kotlinx.coroutines.delay(600)
        app.onTermZoomChange(app.termZoom)
    }

    val title = if (!isTerm && webTitle != null) webTitle!! else Names.windowTitle(w)
    val kind = Names.windowKind(w)
    PageFrame(
        title = title,
        caption = AnnotatedString(if (isTerm) "$kind · ${(app.termZoom * 100).toInt()} %" else kind),
        paneName = title, actions = actions, onTurn = onTurn,
        trailing = if (!isTerm && webPage != null) {
            {
                LxIconButton(Icons.Outlined.Refresh, stringResource(R.string.reload)) { web.reload() }
                LxIconButton(Icons.Outlined.OpenInNew, stringResource(R.string.open_on_desktop)) {
                    // The WebView's address is wherever a page sent it: only a plain http(s) URL reaches xdg-open.
                    val u = deskOpenable(web.current.ifBlank { webPage.url })
                    if (u == null) refused = true
                    else { refused = false; Link.act("Spawn", "command" to org.json.JSONArray(listOf("xdg-open", u))) }
                }
            }
        } else null,
        bottom = if (isTerm) {
            {
                TerminalKeyStrips(
                    enabled = ready && termScreen != null,
                    onInput = { Link.termInput(it) },
                    keyboardOpen = termKeyboard,
                    onKeyboard = { termKeyboard = !termKeyboard },
                )
            }
        } else null,
    ) {
        if (!isTerm && webPage != null) {
            var editing by remember { mutableStateOf<String?>(null) }
            LxField(
                stringResource(R.string.page_label), editing ?: prettyUrl(web.current.ifBlank { webPage.url }),
                { editing = it }, enabled = ready,
                keyboardType = androidx.compose.ui.text.input.KeyboardType.Uri,
                onDone = { editing?.let { web.load(it) }; editing = null },
            )
            Spacer(Modifier.height(lx.u(0.5f)))
            Box(Modifier.weight(1f).fillMaxWidth()) {
                WebSurface(url = webPage.url, enabled = ready, controller = web, onTitle = { webTitle = it }, modifier = Modifier.fillMaxSize())
            }
            if (refused) LxStatus(stringResource(R.string.not_desk_openable), StatusTone.Error)
            web.failure?.let { LxStatus(stringResource(R.string.page_did_not_load), StatusTone.Error) }
        } else {
            Box(Modifier.weight(1f).fillMaxWidth()) {
                TerminalView(
                    screen = termScreen,
                    enabled = ready,
                    waiting = if (!ready) stringResource(R.string.not_linked) else null,
                    zoom = app.termZoom,
                    onZoom = { app.termZoom = it },
                    onScroll = { Link.termScroll(it) },
                    onSwipe = { dir ->
                        Link.act(JSONObject().put(if (dir < 0) "FocusWindowDownOrColumnRight" else "FocusWindowUpOrColumnLeft", JSONObject()))
                    },
                    modifier = Modifier.fillMaxSize(),
                )
            }
            termError?.let { LxStatus(it, StatusTone.Error) }
        }
    }
}
