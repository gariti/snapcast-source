package com.lattice.app

import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DesktopWindows
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import kotlinx.coroutines.launch
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.text.AnnotatedString
import com.lattice.app.SessProtocol.Err
import com.lattice.app.SessProtocol.Key
import com.lattice.app.SessProtocol.Session
import com.lattice.app.SessionLogic.ListRow
import com.lattice.app.lx.LxAsk
import com.lattice.app.lx.LxChip
import com.lattice.app.lx.LxDoorRow
import com.lattice.app.lx.LxMenu
import com.lattice.app.lx.LxSect
import com.lattice.app.lx.LxStatus
import com.lattice.app.lx.LxTheme
import com.lattice.app.lx.MenuItem
import com.lattice.app.lx.StatusTone
import kotlinx.coroutines.delay

/**
 * The session list (C1–C3), in the Agents drawer's lists (2026-12-18):
 * Needs you · Open (a column is up on the desk: the monitor icon) · Not open
 * (running in the background) · Stopped · Recent (ended, older ones folded);
 * a broker that does not answer is a line at the end. Each session a row
 * with its state word, age, repo and (another host's) host; stopped and
 * ended ones dim. Tap = go there (waking it first). Long-press = Stop · End
 * · Forget, the last two asking in red. The bottom band starts a session.
 */
@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
fun ListPage(app: AppState, actions: List<CustomAccessibilityAction>, onTurn: (Int) -> Unit, onGo: (Key) -> Unit) {
    val lx = LxTheme.current
    val ctx = LocalContext.current
    val store = Link.sessions
    val brokers by store.brokers.collectAsState()
    val voice by store.voice.collectAsState()
    var olderOpen by rememberSaveable { mutableStateOf(false) }
    var menuFor by remember { mutableStateOf<Session?>(null) }
    var asking by remember { mutableStateOf<Pair<String, Session>?>(null) }
    var status by remember { mutableStateOf<Pair<String, StatusTone>?>(null) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis() / 1000) }
    LaunchedEffect(Unit) { while (true) { delay(30_000); now = System.currentTimeMillis() / 1000 } }
    LaunchedEffect(Unit) { store.refresh() }

    fun say(r: SessProtocol.Reply) {
        status = if (r.ok) null else when (r.err) {
            Err.Auth -> (r.msg?.takeIf { it.isNotBlank() } ?: ctx.getString(R.string.auth_not_given)) to StatusTone.Warn
            else -> (r.msg ?: r.errCode ?: ctx.getString(R.string.sess_failed)) to StatusTone.Error
        }
    }
    fun open(s: Session) {
        if (s.awake) onGo(s.key)
        else store.wake(s.key) { r -> say(r); if (r.ok) onGo(s.key) }
    }

    // ── new session ─────────────────────────────────────────────────────
    var text by rememberSaveable { mutableStateOf("") }
    var pills by remember { mutableStateOf<SessProtocol.Pills?>(null) }
    var repo by rememberSaveable { mutableStateOf<String?>(null) }
    var host by rememberSaveable { mutableStateOf<String?>(null) }
    var harness by rememberSaveable { mutableStateOf<String?>(null) }
    var model by rememberSaveable { mutableStateOf<String?>(null) }
    var picking by remember { mutableStateOf<String?>(null) }
    var starting by remember { mutableStateOf(false) }
    LaunchedEffect(text.isNotEmpty()) {
        if (text.isNotEmpty() && pills == null) store.pills { r, p ->
            if (p != null) {
                pills = p
                repo = repo ?: p.last["repo"] ?: p.repos.firstOrNull()
                host = host ?: p.last["host"] ?: p.hosts.firstOrNull { it.ok }?.id
                harness = harness ?: p.last["harness"] ?: p.harnesses.firstOrNull()?.id
                model = model ?: p.last["model"] ?: p.harnesses.firstOrNull { it.id == harness }?.model
            } else say(r)
        }
    }
    val dict = rememberDictation { t -> text = if (text.isBlank()) t else "$text $t" }
    val dictating by DictationService.active.collectAsState()
    val band = SessionLogic.listBand(text.isBlank(), voice, dictating && dict.mine)
    fun start() {
        val p = pills ?: return
        val r0 = repo ?: return; val h = host ?: return; val hn = harness ?: return
        starting = true
        store.new(r0, h, hn, model ?: p.harnesses.firstOrNull { it.id == hn }?.model.orEmpty(), text.trim()) { r, k ->
            starting = false
            say(r)
            if (r.ok && k != null) { text = ""; onGo(k) }
        }
    }

    // The "+" at the left end of the New session field (C1, C2; one place, the
    // user 2026-12-08): the field takes the caret, the keyboard comes up, and
    // the field is brought into view.
    val newFocus = remember { FocusRequester() }
    val newIntoView = remember { BringIntoViewRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val scope = rememberCoroutineScope()
    fun newSession() {
        newFocus.requestFocus()
        keyboard?.show()
        scope.launch { delay(250); newIntoView.bringIntoView() }   // after the keyboard has risen
    }

    val linked = linkCaption(app)
    val newLabel = stringResource(R.string.new_session)
    PageFrame(
        title = stringResource(R.string.app_name_lower),
        caption = AnnotatedString(linked),
        paneName = stringResource(R.string.all_sessions),
        actions = actions, onTurn = onTurn,
        bottom = {
            status?.let { (t, tone) -> LxStatus(t, tone) }
            dict.failure?.let { LxStatus(it, StatusTone.Error) }
            if (text.isNotBlank() && pills != null) {
                val p = pills!!
                FlowRow(Modifier.fillMaxWidth().padding(bottom = lx.u(0.4f)), horizontalArrangement = Arrangement.spacedBy(lx.u(0.4f))) {
                    LxChip(stringResource(R.string.pill_in, repo ?: "?"), on = picking == "repo") { picking = if (picking == "repo") null else "repo" }
                    LxChip(stringResource(R.string.pill_on, p.hosts.firstOrNull { it.id == host }?.label ?: host ?: "?"), on = picking == "host") { picking = if (picking == "host") null else "host" }
                    LxChip(stringResource(R.string.pill_with, listOfNotNull(harness, model).joinToString(" · ")), on = picking == "with") { picking = if (picking == "with") null else "with" }
                }
                when (picking) {
                    "repo" -> FlowRow(horizontalArrangement = Arrangement.spacedBy(lx.u(0.4f))) {
                        p.repos.forEach { x -> LxChip(x, on = x == repo) { repo = x; picking = null } }
                    }
                    "host" -> FlowRow(horizontalArrangement = Arrangement.spacedBy(lx.u(0.4f))) {
                        p.hosts.forEach { x -> LxChip(x.label, on = x.id == host, enabled = x.ok) { host = x.id; picking = null } }
                    }
                    "with" -> FlowRow(horizontalArrangement = Arrangement.spacedBy(lx.u(0.4f))) {
                        p.harnesses.forEach { hh ->
                            hh.models.ifEmpty { listOf(hh.model) }.forEach { m ->
                                LxChip("${hh.id} · $m", on = hh.id == harness && m == model) { harness = hh.id; model = m; picking = null }
                            }
                        }
                    }
                }
            }
            PromptField(
                text, { text = it }, newLabel,
                leading = { SmallIcon("add", newLabel) { newSession() } },
                modifier = Modifier.bringIntoViewRequester(newIntoView), focus = newFocus,
            )
            BandRow(if (dictating && dict.mine) stringResource(R.string.hearing_you) else null) {
                band.right?.let { b ->
                    when (b) {
                        SessionLogic.Btn.Start -> BandButton(b, primary = true, live = false, enabled = !starting && pills != null) { start() }
                        SessionLogic.Btn.Dictate -> BandButton(b, primary = true, live = band.rightLive, gesture = Modifier.dictateGesture(dict, true)) {
                            if (dictating) dict.stop() else { dict.latched = true; dict.start() }
                        }
                        else -> BandButton(b, primary = true, live = false, enabled = false) {}
                    }
                }
            }
        },
    ) {
        val rows = SessionLogic.listRows(brokers, olderOpen)
        if (rows.none { it is ListRow.Row } && rows.none { it is ListRow.Down }) {
            Spacer(Modifier.weight(1f))
            LxStatus(stringResource(R.string.no_sessions))
            Spacer(Modifier.weight(1f))
        } else LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
            items(rows, key = { r ->
                when (r) {
                    is ListRow.Heading -> "h:${r.sect}"
                    // A session under Needs you is in its own list too: the section is part of the key.
                    is ListRow.Row -> "s:${r.sect}:${r.session.b}/${r.session.name}"
                    is ListRow.Empty -> "e:${r.sect}"
                    is ListRow.Folded -> "older"
                    is ListRow.Down -> "d:${r.b}"
                }
            }) { r ->
                when (r) {
                    is ListRow.Heading -> {
                        val label = stringResource(when (r.sect) {
                            SessionLogic.Sect.Needs -> R.string.sect_needs
                            SessionLogic.Sect.Open -> R.string.sect_open
                            SessionLogic.Sect.NotOpen -> R.string.sect_not_open
                            SessionLogic.Sect.Stopped -> R.string.sect_stopped
                            SessionLogic.Sect.Recent -> R.string.sect_recent
                        })
                        LxSect(
                            if (r.count > 0) stringResource(R.string.sect_count, label, r.count) else label,
                            modifier = Modifier.padding(top = lx.u(0.5f)),
                        )
                    }
                    is ListRow.Row -> {
                        val s = r.session
                        val word = SessionLogic.stateWord(s.state)
                        val age = SessionLogic.age(now, s.at)
                        LxDoorRow(
                            title = s.title.ifBlank { s.name },
                            caption = listOf(word, age, s.repo, r.host.orEmpty()).filter { it.isNotBlank() }.joinToString(" · "),
                            trailing = when {
                                s.asks > 0 -> stringResource(R.string.asks_you)
                                s.state == "needs-you" -> word
                                else -> null
                            },
                            trailingColor = lx.roles.caution,
                            // The monitor: a column is up for it on the desk.
                            icon = if (r.windowed) Icons.Outlined.DesktopWindows else null,
                            iconLabel = if (r.windowed) stringResource(R.string.open_on_desk) else null,
                            dim = r.dim,
                            longClickLabel = stringResource(R.string.session_verbs),
                            onLongClick = { menuFor = s },
                        ) { open(s) }
                    }
                    is ListRow.Empty -> LxDoorRow(
                        stringResource(if (r.nothingRunning) R.string.none_running else R.string.none_open), dim = true,
                    )
                    is ListRow.Folded -> LxDoorRow(
                        if (r.open) stringResource(R.string.fewer_sessions) else stringResource(R.string.older_sessions, r.count),
                        trailing = if (r.open) "▾" else "▸", dim = true,
                    ) { olderOpen = !olderOpen }
                    is ListRow.Down -> LxSect(stringResource(R.string.broker_down, r.host), dim = true, modifier = Modifier.padding(top = lx.u(0.5f)))
                }
            }
        }
    }

    // Long-press: the session's verbs; End and Forget ask in red.
    val m = menuFor
    LxMenu(
        shown = m != null,
        title = m?.let { it.title.ifBlank { it.name } } ?: "",
        items = if (m == null) emptyList() else listOfNotNull(
            if (m.awake) MenuItem(stringResource(R.string.stop_session), stringResource(R.string.stop_caption)) { store.stop(m.key) { say(it) } } else null,
            if (m.awake) MenuItem(stringResource(R.string.end_session), stringResource(R.string.end_caption), danger = true) { asking = "end" to m } else null,
            MenuItem(stringResource(R.string.forget_session), stringResource(R.string.forget_caption), danger = true) { asking = "forget" to m },
        ),
        onDismiss = { menuFor = null },
    )
    val a = asking
    Box(Modifier.fillMaxSize()) {
        LxAsk(
            shown = a != null,
            title = if (a?.first == "forget") stringResource(R.string.forget_ask, a.second.title.ifBlank { a.second.name })
            else stringResource(R.string.end_ask, a?.second?.let { it.title.ifBlank { it.name } } ?: ""),
            body = stringResource(if (a?.first == "forget") R.string.forget_ask_body else R.string.end_ask_body),
            keep = stringResource(R.string.keep),
            confirm = stringResource(if (a?.first == "forget") R.string.forget else R.string.end),
            onKeep = { asking = null },
            onConfirm = {
                val (op, s) = a ?: return@LxAsk
                asking = null
                if (op == "forget") store.forget(s.key) { say(it) } else store.end(s.key) { say(it) }
            },
        )
    }
}
