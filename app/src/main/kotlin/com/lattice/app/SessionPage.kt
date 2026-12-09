package com.lattice.app

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import com.lattice.app.SessProtocol.Err
import com.lattice.app.SessProtocol.Item
import com.lattice.app.SessProtocol.Key
import com.lattice.app.SessProtocol.Session
import com.lattice.app.SessionLogic.Btn
import com.lattice.app.lx.ButtonKind
import com.lattice.app.lx.LxButton
import com.lattice.app.lx.LxChip
import com.lattice.app.lx.LxDoorRow
import com.lattice.app.lx.LxField
import com.lattice.app.lx.LxMenu
import com.lattice.app.lx.LxAsk
import com.lattice.app.lx.LxIconButton
import com.lattice.app.lx.LxStatus
import com.lattice.app.lx.LxText
import com.lattice.app.lx.LxTheme
import com.lattice.app.lx.MenuItem
import com.lattice.app.lx.StatusTone
import com.lattice.app.lx.Type
import com.lattice.app.lx.symbol
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import androidx.compose.ui.unit.dp

/**
 * One Agent Session (frames A1, A2, D, E1, E2, F1, F2): its title and state
 * above, the transcript, and the bottom band (the prompt; or the open
 * question / form; or the conversation strip).
 */
@Composable
fun SessionPage(
    key: Key,
    session: Session,
    brokers: List<SessProtocol.Broker>,
    actions: List<CustomAccessibilityAction>,
    onTurn: (Int) -> Unit,
    converse: Boolean,
    onConverseTaken: () -> Unit,
    onGone: () -> Unit,
) {
    val lx = LxTheme.current
    val ctx = LocalContext.current
    val store = Link.sessions
    val t by remember(key) { store.transcript(key) }.collectAsState()
    val voice by store.voice.collectAsState()
    val state = t.state ?: session.state
    val host = brokers.firstOrNull { it.b == key.b }?.host?.let { Names.host(it) } ?: key.b
    val title = session.title.ifBlank { session.name }
    val word = SessionLogic.stateWord(state)

    var status by remember { mutableStateOf<Pair<String, StatusTone>?>(null) }
    fun say(r: SessProtocol.Reply) {
        status = if (r.ok) null else when (r.err) {
            Err.Auth -> (r.msg?.takeIf { it.isNotBlank() } ?: ctx.getString(R.string.auth_not_given)) to StatusTone.Warn
            else -> (r.msg ?: r.errCode ?: ctx.getString(R.string.sess_failed)) to StatusTone.Error
        }
    }

    // ── conversation ────────────────────────────────────────────────────
    val gate by Conversation.gate.collectAsState()
    val convState by Conversation.state.collectAsState()
    val convActive by ConversationService.active.collectAsState()
    val hfAvailable by Conversation.handsFreeAvailable.collectAsState()
    var conversing by remember { mutableStateOf(false) }
    fun startConv() {
        if (gate != ConvProtocol.Gate.Ready) { status = ctx.getString(R.string.conv_unavailable) to StatusTone.Warn; return }
        conversing = true
        if (hfAvailable) Conversation.setHandsFree(ctx, true)
        if (hfAvailable) Conversation.talkTo(ctx, key) else Conversation.target = key
    }
    fun endConv() {
        if (!conversing) return
        conversing = false
        if (ConversationService.handsFree.value) Conversation.end(ctx)
        else if (ConversationService.active.value) Conversation.release(ctx, cancel = true)
        if (Conversation.target == key) Conversation.target = null
    }
    LaunchedEffect(converse) { if (converse) { onConverseTaken(); startConv() } }
    // Turning the page ends it.
    DisposableEffect(key) { onDispose { endConv() } }
    // Back leaves it (the stage's chain, BackNav).
    val slots = LocalBackSlots.current
    DisposableEffect(conversing, slots) {
        val leave: () -> Unit = { endConv() }
        if (conversing) slots.conversation = leave
        onDispose { if (slots.conversation === leave) slots.conversation = null }
    }
    LaunchedEffect(convState) {
        (convState as? ConvProtocol.State.Error)?.let { status = it.text.ifBlank { ctx.getString(R.string.conv_state_error) } to StatusTone.Error }
    }

    // ── the prompt ──────────────────────────────────────────────────────
    var text by remember(key) { mutableStateOf(store.draft(key)) }
    fun setText(v: String) { text = v; Drafts.save(ctx, store, key, v) }
    val dict = rememberDictation { s -> setText(if (text.isBlank()) s else "$text $s") }
    val dictating by DictationService.active.collectAsState()
    val dictLive = dictating && dict.mine
    LaunchedEffect(Unit) { if (!voice) store.refresh() }
    val scope = rememberCoroutineScope()
    var pictures by remember(key) { mutableStateOf(listOf<String>()) }
    var putting by remember { mutableStateOf(false) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        putting = true
        scope.launch {
            val bytes = withContext(Dispatchers.IO) { runCatching { downscale(ctx, uri) }.getOrNull() }
            if (bytes == null) { putting = false; status = ctx.getString(R.string.picture_failed) to StatusTone.Error; return@launch }
            store.put(key, "phone-${System.currentTimeMillis()}.jpg", "image/jpeg", bytes) { r, ref ->
                putting = false
                say(r)
                if (ref != null) pictures = pictures + ref
            }
        }
    }
    fun send() {
        val v = text.trim()
        if (v.isEmpty() && pictures.isEmpty()) return
        val imgs = pictures
        store.prompt(key, v, imgs) { r -> say(r); if (!r.ok) setText(v) }
        setText(""); pictures = emptyList()
    }

    // ── what needs you ──────────────────────────────────────────────────
    val ask = SessionLogic.pendingAsk(t.items)

    // ── session menu ────────────────────────────────────────────────────
    var menu by remember { mutableStateOf(false) }
    var modelMenu by remember { mutableStateOf(false) }
    var modeMenu by remember { mutableStateOf(false) }
    var asking by remember { mutableStateOf(false) }
    var models by remember { mutableStateOf<List<String>>(emptyList()) }
    LaunchedEffect(menu) {
        if (menu && models.isEmpty()) store.pills { _, p -> models = p?.harnesses?.firstOrNull { it.id == session.harness }?.models.orEmpty() }
    }
    val model = (t.info["model"] as? String) ?: session.model
    val mode = (t.info["acpMode"] as? String) ?: session.acpMode
    val modes: List<Pair<String, String>> = (t.info["modes"] as? List<*>).orEmpty().mapNotNull { m ->
        when (m) {
            is String -> m to m
            is Map<*, *> -> (m["id"] as? String)?.let { id -> id to ((m["name"] as? String) ?: id) }
            else -> null
        }
    }

    val listState = rememberLazyListState()
    val rows = t.rows
    // Opens on the tail; follows it while you are at the bottom.
    var opened by remember(key) { mutableStateOf(false) }
    val atEnd by remember { derivedStateOf { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index?.let { it >= listState.layoutInfo.totalItemsCount - 2 } ?: true } }
    LaunchedEffect(rows.size, t.items.lastOrNull()?.second?.text?.length) {
        if (rows.isEmpty()) return@LaunchedEffect
        if (!opened) { listState.scrollToItem(rows.size - 1); opened = true }
        else if (atEnd) listState.animateScrollToItem(rows.size - 1)
    }
    // Scrolled to the top: older items.
    val atTop by remember { derivedStateOf { listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset == 0 } }
    LaunchedEffect(atTop, t.hasMore, t.loading, opened) { if (opened && atTop && t.hasMore && !t.loading) store.loadMore(key) }
    // New agent text, once per turn, politely.
    val lastAgent = t.items.lastOrNull { it.second.kind == SessProtocol.Kind.Agent && it.second.done }?.second?.text
    var announced by remember(key) { mutableStateOf<String?>(null) }
    LaunchedEffect(lastAgent, state) { if (state != "writing" && lastAgent != null) announced = lastAgent.take(400) }

    PageFrame(
        title = title,
        caption = AnnotatedString("$word · $host"),
        paneName = "$title, $word",
        actions = actions, onTurn = onTurn,
        onTitle = { menu = true }, titleAction = stringResource(R.string.session_verbs),
        bottom = {
            status?.let { (s, tone) -> LxStatus(s, tone) }
            dict.failure?.let { LxStatus(it, StatusTone.Error) }
            AgentAsks(key, t.asks, ::say)
            when {
                ask != null -> AskPanel(key, ask.first, ask.second, ::say)
                conversing -> ConvStrip(convState, hfAvailable, convActive, onEnd = { endConv() })
                else -> {
                    if (pictures.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(lx.u(0.4f)), modifier = Modifier.padding(bottom = lx.u(0.4f))) {
                        pictures.forEachIndexed { i, ref ->
                            LxChip(stringResource(R.string.picture_n, i + 1) + " ×", on = true) { pictures = pictures - ref }
                        }
                    }
                    PromptField(
                        text, ::setText, stringResource(R.string.prompt_hint, title),
                        leading = {
                            SmallIcon("add_photo_alternate", Btn.AddPicture.description) {
                                if (!putting) pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                            }
                        },
                    )
                    val band = SessionLogic.band(text.isBlank() && pictures.isEmpty(), state, voice, dictLive)
                    BandRow(if (dictLive) stringResource(R.string.hearing_you) else if (putting) stringResource(R.string.sending_picture) else null) {
                        band.left?.let { b -> BandBtn(b, false, false, dict) { act(b) { a -> when (a) {
                            Btn.Stop -> store.interrupt(key) { say(it) }
                            Btn.Converse -> startConv()
                            else -> {}
                        } } } }
                        band.right?.let { b -> BandBtn(b, true, band.rightLive, dict) { act(b) { a -> when (a) {
                            Btn.Send -> send()
                            Btn.Stop -> store.interrupt(key) { say(it) }
                            Btn.Dictate -> if (dictating) dict.stop() else { dict.latched = true; dict.start() }
                            else -> {}
                        } } } }
                    }
                }
            }
        },
    ) {
        Box(Modifier.size(1.dp).semantics { liveRegion = LiveRegionMode.Polite; contentDescription = announced ?: "" })
        if (t.detachedWhy != null && !t.attached) LxStatus(stringResource(R.string.detached, t.detachedWhy ?: ""), StatusTone.Warn)
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = listState) {
            if (t.loading) item(key = "loading") { LxText(stringResource(R.string.loading), Type.caption, lx.ink3) }
            items(rows, key = { rowKey(it) }) { r -> TranscriptRow(key, r) }
        }
    }

    LxMenu(
        shown = menu, title = title,
        items = listOfNotNull(
            MenuItem(stringResource(R.string.menu_model), model.ifBlank { null }) { modelMenu = true },
            if (modes.isNotEmpty()) MenuItem(stringResource(R.string.menu_mode), modes.firstOrNull { it.first == mode }?.second ?: mode.ifBlank { null }) { modeMenu = true } else null,
            if (state == "writing") MenuItem(stringResource(R.string.stop_agent), stringResource(R.string.stop_agent_caption)) { store.interrupt(key) { say(it) } } else null,
            MenuItem(stringResource(R.string.end_session), stringResource(R.string.end_caption), danger = true) { asking = true },
        ),
        onDismiss = { menu = false },
    )
    LxMenu(
        shown = modelMenu, title = stringResource(R.string.menu_model),
        items = models.map { m -> MenuItem(m, if (m == model) stringResource(R.string.in_use) else null) { store.set(key, "model", m) { say(it) } } },
        onDismiss = { modelMenu = false },
    )
    LxMenu(
        shown = modeMenu, title = stringResource(R.string.menu_mode),
        items = modes.map { (id, name) -> MenuItem(name, if (id == mode) stringResource(R.string.in_use) else null) { store.set(key, "acpMode", id) { say(it) } } },
        onDismiss = { modeMenu = false },
    )
    LxAsk(
        shown = asking,
        title = stringResource(R.string.end_ask, title), body = stringResource(R.string.end_ask_body),
        keep = stringResource(R.string.keep), confirm = stringResource(R.string.end),
        onKeep = { asking = false },
        onConfirm = { asking = false; store.end(key) { r -> say(r); if (r.ok) onGone() } },
    )
}

private inline fun act(b: Btn, f: (Btn) -> Unit) = f(b)

/** A band button; Dictate takes its hold-to-talk gesture. */
@Composable
private fun BandBtn(b: Btn, primary: Boolean, live: Boolean, dict: Dictation, onClick: () -> Unit) {
    BandButton(b, primary = primary, live = live, gesture = if (b == Btn.Dictate) Modifier.dictateGesture(dict, true) else null, onClick = onClick)
}

/**
 * The conversation strip (E1, E2): "conversation", the state word, a level
 * meter that moves only with sound (≤ 6 Hz, still when silent), and the SAME
 * waveform lit lower right: tapping it ends the conversation. Without the
 * desk's hands-free mode a hold-to-talk mic sits to its left.
 */
@Composable
private fun ConvStrip(state: ConvProtocol.State, handsFree: Boolean, take: Boolean, onEnd: () -> Unit) {
    val lx = LxTheme.current
    val ctx = LocalContext.current
    var level by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(170)   // ≤ 6 Hz
            val l = ConversationService.level.value
            val shown = if (l < 0.01f) 0f else (l * 6f).coerceIn(0f, 1f)
            if (shown != level) level = shown
        }
    }
    val word = when (state) {
        ConvProtocol.State.Listening -> stringResource(R.string.conv_state_listening)
        is ConvProtocol.State.Thinking -> stringResource(R.string.conv_state_thinking)
        ConvProtocol.State.Speaking -> stringResource(R.string.conv_state_speaking)
        is ConvProtocol.State.Error -> stringResource(R.string.conv_state_error)
        ConvProtocol.State.Idle -> if (handsFree) stringResource(R.string.conv_state_ready) else stringResource(R.string.conv_hold)
    }
    Row(
        Modifier.fillMaxWidth().padding(top = lx.u(0.55f)).heightIn(min = lx.tap),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(lx.u(0.55f)),
    ) {
        Column(Modifier.weight(1f).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }) {
            LxText(stringResource(R.string.conversation), Type.label, lx.roles.accent, maxLines = 1)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(lx.u(0.6f))) {
                LxText(word, Type.body, maxLines = 1)
                Box(Modifier.width(lx.u(4f)).height(lx.u(0.35f)).clip(RoundedCornerShape(lx.u(0.2f))).background(lx.ink(0.12f))) {
                    Box(Modifier.fillMaxWidth(level).height(lx.u(0.35f)).background(lx.roles.accent))
                }
            }
        }
        if (!handsFree) {
            val desc = stringResource(R.string.hold_to_talk)
            LxIconButton(
                symbol("mic")!!, desc, live = take,
                gesture = Modifier.pointerInput(Unit) {
                    awaitEachGesture {
                        awaitFirstDown()
                        Conversation.talk(ctx)
                        val up = waitForUpOrCancellation()
                        Conversation.release(ctx, cancel = up == null)
                    }
                },
            ) { Conversation.toggle(ctx) }
        }
        LxIconButton(symbol(Btn.EndConversation.icon)!!, Btn.EndConversation.description, primary = true, live = true, onClick = onEnd)
    }
}

/**
 * What needs you (F1, F2). A question: its answers as words, Allow once
 * lower right. A form: one field at a time, options as rows (the picked one
 * inverted), an Other field, Skip · Next / Send.
 */
@Composable
private fun AskPanel(key: Key, seq: Long, item: Item, say: (SessProtocol.Reply) -> Unit) {
    val lx = LxTheme.current
    val store = Link.sessions
    val request = (item.raw["request"] as? String) ?: item.id ?: seq.toString()
    Column(Modifier.fillMaxWidth().padding(top = lx.u(0.5f))) {
        LxText(item.title.ifBlank { item.text }, Type.heading, maxLines = 4)
        if (item.title.isNotBlank() && item.text.isNotBlank()) LxText(item.text, Type.body, lx.ink2, maxLines = 6)
        if (item.kind == SessProtocol.Kind.Question) {
            val opts = SessionLogic.questionButtons(item.options)
            Row(Modifier.fillMaxWidth().padding(top = lx.u(0.6f)), horizontalArrangement = Arrangement.spacedBy(lx.u(0.5f), Alignment.End)) {
                opts.forEachIndexed { i, o ->
                    val last = i == opts.size - 1
                    LxButton(optionLabel(o), if (last && o.kind == "allow_once") ButtonKind.Primary else ButtonKind.Quiet) {
                        store.answer(key, request, o.id) { say(it) }
                    }
                }
            }
        } else FormPanel(key, request, item, say)
    }
}

/**
 * The agent's `agent-ask` questions (the desk card's Yes / Later row), above
 * the prompt: a fixed "The agent asks" label, the agent's title and question
 * in plain words, why under it, Later on the left, Yes lower right in the
 * accent. Both button words are fixed: the agent's own Yes label is only a
 * caption ("Yes runs: …", capped), so an agent cannot dress Yes up as
 * "Later" or "Cancel". An answered one leaves at once; `askGone` takes it
 * away when the desk answered it.
 */
@Composable
private fun AgentAsks(sk: Key, asks: List<SessProtocol.Ask>, say: (SessProtocol.Reply) -> Unit) {
    val lx = LxTheme.current
    val store = Link.sessions
    var sending by remember(sk) { mutableStateOf(setOf<String>()) }
    Column(Modifier.fillMaxWidth().animateContentSize(tween(lx.fast))) {
        for (a in asks) key(a.key) {
            val busy = a.key in sending
            fun answer(word: String) {
                if (busy) return
                sending = sending + a.key
                store.answerAsk(sk, a.key, word) { r -> sending = sending - a.key; say(r) }
            }
            Column(Modifier.fillMaxWidth().padding(top = lx.u(0.5f)).semantics { liveRegion = LiveRegionMode.Polite }) {
                LxText(stringResource(R.string.agent_asks), Type.label, lx.roles.accent, maxLines = 1)
                a.title?.let { LxText(it, Type.body, lx.ink2, maxLines = 2) }
                LxText(a.what, Type.heading, maxLines = 4)
                a.why?.let { LxText(it, Type.caption, lx.ink2, maxLines = 6) }
                SessionLogic.yesRuns(a.yes)?.let { LxText(stringResource(R.string.ask_yes_runs, it), Type.caption, lx.ink2, maxLines = 2) }
                Row(Modifier.fillMaxWidth().padding(top = lx.u(0.6f)), horizontalArrangement = Arrangement.spacedBy(lx.u(0.5f), Alignment.End)) {
                    LxButton(
                        stringResource(R.string.ask_later), icon = symbol("schedule"), enabled = !busy,
                        contentDescription = stringResource(R.string.ask_later_caption),
                    ) { answer("later") }
                    LxButton(stringResource(R.string.ask_yes), ButtonKind.Primary, icon = symbol("check"), enabled = !busy) { answer("yes") }
                }
            }
        }
    }
}

@Composable
private fun optionLabel(o: SessProtocol.QuestionOption): String = when (o.kind) {
    "allow_once" -> stringResource(R.string.allow_once)
    "allow_always" -> stringResource(R.string.always)
    "reject_once" -> stringResource(R.string.reject)
    "reject_always" -> stringResource(R.string.reject_always)
    else -> o.name
}

@Composable
private fun FormPanel(key: Key, request: String, item: Item, say: (SessProtocol.Reply) -> Unit) {
    val lx = LxTheme.current
    var steps by remember(request) { mutableStateOf(SessionLogic.FormSteps(item.fields)) }
    val f = steps.current
    fun submit(s: SessionLogic.FormSteps) = Link.sessions.submit(key, request, s.action(), s.content()) { say(it) }
    if (f == null) return
    Column(Modifier.fillMaxWidth().padding(top = lx.u(0.5f))) {
        LxText(
            stringResource(R.string.form_step, steps.index + 1, item.fields.size) + " · " + (f.title ?: f.key),
            Type.label, lx.roles.accent, maxLines = 2,
        )
        f.description?.let { LxText(it, Type.caption, lx.ink2, maxLines = 4) }
        Spacer(Modifier.height(lx.u(0.3f)))
        if (f.options.isNotEmpty()) {
            Column(Modifier.heightIn(max = lx.u(16f))) {
                for (o in f.options.take(8)) LxDoorRow(o.label, o.description, current = steps.picked(o.value)) { steps = steps.pick(o.value) }
            }
            if (f.otherKey != null) LxField(f.otherTitle ?: stringResource(R.string.other), steps.other[f.key] ?: "", { steps = steps.typeOther(it) })
        } else {
            LxField(f.title ?: f.key, steps.text[f.key] ?: "", { steps = steps.typeText(it) }, singleLine = false)
        }
        Row(Modifier.fillMaxWidth().padding(top = lx.u(0.6f)), horizontalArrangement = Arrangement.spacedBy(lx.u(0.5f), Alignment.End)) {
            LxButton(stringResource(R.string.skip)) {
                val s = steps.skip()
                if (s.done) submit(s) else steps = s
            }
            if (steps.canNext) LxButton(stringResource(if (steps.isLast) R.string.send else R.string.next), ButtonKind.Primary) {
                val s = steps.next()
                if (s.done) submit(s) else steps = s
            }
        }
    }
}

/** A picked picture, as JPEG no bigger than the relay takes (196608 bytes): longest edge ≤ 1280, then quality and size stepped down. */
private fun downscale(ctx: android.content.Context, uri: Uri): ByteArray? {
    val src = ImageDecoder.decodeBitmap(ImageDecoder.createSource(ctx.contentResolver, uri)) { d, info, _ ->
        d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        val edge = maxOf(info.size.width, info.size.height)
        if (edge > 1280) { val s = 1280f / edge; d.setTargetSize((info.size.width * s).toInt().coerceAtLeast(1), (info.size.height * s).toInt().coerceAtLeast(1)) }
    }
    var bmp: Bitmap = src
    repeat(6) {
        for (q in intArrayOf(85, 70, 55)) {
            val out = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.JPEG, q, out)
            if (out.size() <= 196_608) return out.toByteArray()
        }
        bmp = Bitmap.createScaledBitmap(bmp, (bmp.width * 0.75f).toInt().coerceAtLeast(1), (bmp.height * 0.75f).toInt().coerceAtLeast(1), true)
    }
    return null
}
