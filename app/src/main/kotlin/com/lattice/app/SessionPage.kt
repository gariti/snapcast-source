package com.lattice.app

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.border
import androidx.compose.ui.layout.ContentScale
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.semantics.Role
import com.lattice.app.lx.LxBtns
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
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
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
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
    // A file of any type, whole (FileSend). Only to a session on the desk itself: the message names where the file is.
    var files by remember(key) { mutableStateOf(listOf<Pair<String, String>>()) }
    var sent by remember { mutableIntStateOf(0) }
    var filing by remember { mutableStateOf(false) }
    var attachMenu by remember { mutableStateOf(false) }
    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        filing = true; sent = 0
        scope.launch {
            try {
                val (name, size) = withContext(Dispatchers.IO) { named(ctx, uri) }
                when (val o = FileSend.send(store, key, name, size, { ctx.contentResolver.openInputStream(uri) }) { sent = it }) {
                    is FileSend.Out.Sent -> files = files + (o.ref to name)
                    is FileSend.Out.Failed -> say(o.reply)
                    FileSend.Out.Empty -> status = ctx.getString(R.string.file_empty) to StatusTone.Error
                    FileSend.Out.Big -> status = ctx.getString(R.string.file_big) to StatusTone.Error
                    FileSend.Out.Unreadable -> status = ctx.getString(R.string.file_failed) to StatusTone.Error
                }
            } finally { filing = false }
        }
    }
    fun send() {
        // What is still on its way would be left out of the message.
        if (putting || filing) return
        val v = text.trim()
        if (v.isEmpty() && pictures.isEmpty() && files.isEmpty()) return
        val imgs = pictures
        val fs = files
        store.prompt(key, v, imgs, fs.map { it.first }) { r -> say(r); if (!r.ok) { setText(v); files = fs } }
        setText(""); pictures = emptyList(); files = emptyList()
    }

    // ── what needs you ──────────────────────────────────────────────────
    val ask = SessionLogic.pendingAsk(t.items)

    // ── session menu ────────────────────────────────────────────────────
    var menu by remember { mutableStateOf(false) }
    val chosen = remember(t.items) { Convo.chosen(t.items).size }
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

    // ── the conversation, or a helper's own view of its work ───────────
    var helper by rememberSaveable(key.b, key.s) { mutableStateOf<String?>(null) }
    val helperItem = helper?.let { h -> t.items.lastOrNull { it.second.kind == SessProtocol.Kind.Subagent && it.second.agent == h }?.second }
    // A helper started by a helper goes back to that one.
    fun leaveHelper() { helper = helperItem?.parent }
    DisposableEffect(helper, helperItem?.parent, slots) {
        val leave: () -> Unit = { leaveHelper() }
        if (helper != null) slots.helper = leave
        onDispose { if (slots.helper === leave) slots.helper = null }
    }
    val rows = remember(t.items, helper) { Convo.rows(t.items, helper) }
    val rowKeys = remember(rows) { rows.map { rowKey(it) } }
    val listState = remember(key, helper) { LazyListState() }
    // Opens on the end and stays there while you are at it. Scrolling back lets go
    // (whatever moved the list: a finger, TalkBack, a key); the end takes hold again.
    var follow by remember(listState) { mutableStateOf(true) }
    var mark by remember(listState) { mutableStateOf<String?>(null) }
    var opened by remember(listState) { mutableStateOf(false) }
    val keysNow by rememberUpdatedState(rowKeys)
    val ours = remember(listState) { booleanArrayOf(false) }
    suspend fun toEnd(animate: Boolean) {
        ours[0] = true
        try {
            val last = listState.layoutInfo.totalItemsCount - 1
            if (last >= 0) if (animate) listState.animateScrollToItem(last) else listState.scrollToItem(last)
        } finally { ours[0] = false }
    }
    LaunchedEffect(listState) {
        snapshotFlow { listState.isScrollInProgress }.collect { moving ->
            if (moving && !ours[0]) { if (follow) mark = keysNow.lastOrNull(); follow = false }
            else if (!moving && !follow && !listState.canScrollForward) { follow = true; mark = null }
        }
    }
    LaunchedEffect(listState) {
        // New rows, longer text, a picture's shape, the keyboard: whatever pushes the end out of sight.
        snapshotFlow { Triple(listState.layoutInfo.totalItemsCount, listState.canScrollForward, follow && !listState.isScrollInProgress) }.collect { (n, more, go) ->
            if (n > 1 && go && (more || !opened)) { toEnd(false); opened = true }
        }
    }
    val fresh = if (follow) 0 else Convo.newSince(rowKeys, mark)
    // Scrolled to the top: older items.
    val atTop by remember(listState) { derivedStateOf { listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset == 0 } }
    LaunchedEffect(atTop, t.hasMore, t.loading, opened, rows.isEmpty()) { if ((opened && atTop || rows.isEmpty()) && t.items.isNotEmpty() && t.hasMore && !t.loading) store.loadMore(key) }
    var held by remember { mutableStateOf<Item?>(null) }
    val harness = Convo.harnessName(session.harness)
    val scene = RowScene(
        key, session.cwd, harness, helper, state, rowKeys.lastOrNull(),
        onHelper = { helper = it }, onHold = { held = it }, onRestart = { store.wake(key) { say(it) } },
    )
    // New agent text, once per turn, politely.
    val lastAgent = t.items.lastOrNull { it.second.kind == SessProtocol.Kind.Agent && it.second.done && it.second.parent == null }?.second?.text
    var announced by remember(key) { mutableStateOf<String?>(null) }
    LaunchedEffect(lastAgent, state) { if (state != "writing" && lastAgent != null) announced = lastAgent.take(400) }

    PageFrame(
        title = if (helper != null) helperItem?.title?.ifBlank { null } ?: stringResource(R.string.helper) else title,
        caption = AnnotatedString(if (helper != null) helperItem?.let { Convo.helper(it) } ?: "" else "$word · $host"),
        paneName = if (helper != null) stringResource(R.string.helper_pane, helperItem?.title.orEmpty()) else "$title, $word",
        actions = actions, onTurn = onTurn,
        onTitle = { menu = true }, titleAction = stringResource(R.string.session_verbs),
        bottom = {
            status?.let { (s, tone) -> LxStatus(s, tone) }
            dict.failure?.let { LxStatus(it, StatusTone.Error) }
            AgentAsks(key, t.asks, ::say)
            when {
                ask != null -> AskPanel(key, ask.first, ask.second, Convo.askedStep(t.items, ask.second), ::say)
                helper != null -> LxBtns { LxButton(stringResource(R.string.back_to_conversation), ButtonKind.Primary) { leaveHelper() } }
                conversing -> ConvStrip(convState, hfAvailable, convActive, onEnd = { endConv() })
                else -> {
                    files.forEach { f ->
                        val drop = stringResource(R.string.remove_attachment, f.second)
                        Box(Modifier.padding(bottom = lx.u(0.4f)).semantics { contentDescription = drop }) {
                            LxChip(FileSend.shortName(f.second) + " ×", on = true) { files = files - f }
                        }
                    }
                    if (pictures.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(lx.u(0.4f)), modifier = Modifier.padding(bottom = lx.u(0.4f))) {
                        pictures.forEachIndexed { i, ref ->
                            LxChip(stringResource(R.string.picture_n, i + 1) + " ×", on = true) { pictures = pictures - ref }
                        }
                    }
                    PromptField(
                        text, ::setText, stringResource(R.string.prompt_hint, title),
                        leading = {
                            val b = if (key.b.isEmpty() && Link.takesFiles()) Btn.Attach else Btn.AddPicture
                            SmallIcon(b.icon!!, b.description) {
                                if (putting || filing) return@SmallIcon
                                if (b == Btn.Attach) attachMenu = true
                                else pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                            }
                        },
                    )
                    val band = SessionLogic.band(text.isBlank() && pictures.isEmpty() && files.isEmpty(), state, voice, dictLive)
                    BandRow(if (dictLive) stringResource(R.string.hearing_you) else if (putting) stringResource(R.string.sending_picture) else if (filing) stringResource(R.string.sending_file, sent) else null) {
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
        Box(Modifier.weight(1f).fillMaxWidth()) {
            LazyColumn(Modifier.fillMaxSize(), state = listState) {
                if (t.loading) item(key = "loading") { LxText(stringResource(R.string.loading), Type.caption, lx.ink3) }
                items(rows, key = { rowKey(it) }) { r -> TranscriptRow(scene, r) }
                item(key = "end") { Spacer(Modifier.height(1.dp)) }
            }
            androidx.compose.animation.AnimatedVisibility(fresh > 0, Modifier.align(Alignment.BottomCenter), enter = fadeIn(tween(lx.fast)), exit = fadeOut(tween(lx.fast))) {
                var n by remember { mutableIntStateOf(fresh) }
                if (fresh > 0) n = fresh
                val said = pluralStringResource(R.plurals.new_below, n, n)
                Box(
                    Modifier.padding(bottom = lx.u(0.5f)).heightIn(min = lx.tap).clip(CircleShape)
                        .background(lerp(lx.roles.ground, lx.roles.accent, 0.3f)).border(lx.hairline, lx.accent(0.6f), CircleShape)
                        .clickable(role = Role.Button) { scope.launch { follow = true; mark = null; toEnd(!lx.reduceMotion) } }
                        .semantics { contentDescription = said; liveRegion = LiveRegionMode.Polite }
                        .padding(horizontal = lx.u(1.1f)),
                    contentAlignment = Alignment.Center,
                ) { LxText(stringResource(R.string.n_new, n), Type.caption, maxLines = 1) }
            }
        }
    }

    // "Copied." is news for a moment, not a state.
    LaunchedEffect(status) { if (status?.second == StatusTone.Info) { delay(4000); status = null } }
    MessageMenu(held, onDismiss = { held = null }, onCopied = { status = ctx.getString(R.string.copied) to StatusTone.Info })
    LxMenu(
        shown = menu, title = title,
        items = listOfNotNull(
            MenuItem(stringResource(R.string.menu_model), model.ifBlank { null }) { modelMenu = true },
            if (modes.isNotEmpty()) MenuItem(stringResource(R.string.menu_mode), modes.firstOrNull { it.first == mode }?.second ?: mode.ifBlank { null }) { modeMenu = true } else null,
            // Older messages, not here yet, may hold one: the gallery fetches them.
            if (chosen > 0 || t.hasMore) MenuItem(stringResource(R.string.gallery), if (chosen > 0 && !t.hasMore) stringResource(R.string.gallery_caption, chosen) else null) { Gallery.open = key } else null,
            if (state == "writing") MenuItem(stringResource(R.string.stop_agent), stringResource(R.string.stop_agent_caption)) { store.interrupt(key) { say(it) } } else null,
            MenuItem(stringResource(R.string.end_session), stringResource(R.string.end_caption), danger = true) { asking = true },
        ),
        onDismiss = { menu = false },
    )
    LxMenu(
        shown = attachMenu, title = stringResource(R.string.attach),
        items = listOf(
            MenuItem(stringResource(R.string.attach_picture), stringResource(R.string.attach_picture_caption)) {
                pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            },
            MenuItem(stringResource(R.string.attach_file), stringResource(R.string.attach_file_caption)) { pickFile.launch(arrayOf("*/*")) },
        ),
        onDismiss = { attachMenu = false },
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
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AskPanel(key: Key, seq: Long, item: Item, step: Pair<Long, Item>?, say: (SessProtocol.Reply) -> Unit) {
    val lx = LxTheme.current
    val store = Link.sessions
    val request = (item.raw["request"] as? String) ?: item.id ?: seq.toString()
    if (item.isPick) { PickPanel(key, seq, request, item, say); return }
    Column(Modifier.fillMaxWidth().padding(top = lx.u(0.5f))) {
        LxText(item.title.ifBlank { item.text }, Type.heading, maxLines = 4)
        val question = item.kind == SessProtocol.Kind.Question
        if (!question && item.title.isNotBlank() && item.text.isNotBlank()) Box(Modifier.heightIn(max = lx.u(9f)).verticalScroll(rememberScrollState())) {
            LxText(item.text, Type.body, lx.ink2)
        }
        // What it asks about is on the step; the desk sends a long one short, so
        // the rest is fetched, and nothing is allowed unseen.
        val linked by store.connected.collectAsState()
        val parts = listOfNotNull(step, seq to item)
        // Fetched bodies, each under the very item (and seq) it completes: a changed step is fetched anew.
        val got = remember(key, request) { mutableStateMapOf<Pair<Long, Item>, Item>() }
        var unseen by remember(key, request) { mutableStateOf(false) }
        val whole = parts.map { p -> if (p.second.cut) got[p] else p.second }
        // The question names a step that is not here (yet): what it asks is not known.
        val astray = question && step == null && item.id?.startsWith("q-") == true
        val older by remember(key) { store.transcript(key) }.collectAsState()
        if (astray) LaunchedEffect(key, request, linked, older.items.size, older.loading) { if (linked && older.hasMore && !older.loading) store.loadMore(key) }
        if (question) LaunchedEffect(key, request, linked, parts) {
            if (!linked) return@LaunchedEffect
            unseen = false
            for (wait in Pictures.AGAIN) {
                var retry = false
                for (p in parts) {
                    val (n, it) = p
                    if (!it.cut || p in got) continue
                    val r = suspendCancellableCoroutine<SessProtocol.BodyReply?> { c -> store.body(key, n) { _, r -> if (c.isActive) c.resume(r) } }
                    if (r != null && !r.cut && r.item.id == it.id) got[p] = r.item else { unseen = true; if (r == null) retry = true }
                }
                if (!retry) break
                delay(wait)
            }
        }
        // The whole of what you are asked to allow: it scrolls, it is never cut.
        val shown = parts.mapIndexed { n, (_, it) -> whole[n] ?: it }
        val q = shown.last()
        val head = q.title.ifBlank { q.text }.trim()
        val command = remember(shown, head) {
            if (!question) Convo.questionCommand(item) else (
                (shown.map { it.title.trim() } + head).filter { it != head || !Convo.fitsHeading(it) } +   // the heading may cut it
                    shown.flatMap { listOf(it.text.trim(), Convo.questionCommand(it)) }.filter { it != head }
                ).filter { it.isNotEmpty() }.distinct().joinToString("\n\n")
        }
        if (command.isNotEmpty()) Box(
            Modifier.fillMaxWidth().padding(top = lx.u(0.4f)).heightIn(max = lx.u(11f)).clip(RoundedCornerShape(lx.radiusRow))
                .background(lx.ink(0.06f)).verticalScroll(rememberScrollState()).padding(lx.u(0.6f)),
        ) { LxText(command, Type.data) }
        // Every line an edit changes; one too long to draw is not allowed from here.
        val edits = remember(shown) { if (question) shown.flatMap { Convo.diffs(it) }.map { d -> d.path to Convo.preview(d, 1000) } else emptyList() }
        if (edits.isNotEmpty()) Column(Modifier.padding(top = lx.u(0.4f)).heightIn(max = lx.u(11f)).verticalScroll(rememberScrollState())) {
            for ((path, d) in edits) { if (path != null) LxText(path, Type.caption, lx.ink2); DiffBox(d.first, d.second, whole = true) }
        }
        val tooLong = edits.any { it.second.second }
        val allShown = whole.all { it != null } && !tooLong && !astray
        if (question && !allShown) {
            if (unseen || tooLong || astray) LxStatus(stringResource(R.string.question_cut), StatusTone.Warn)
            else LxText(stringResource(R.string.question_rest), Type.caption, lx.ink2)
        }
        if (question) {
            val opts = SessionLogic.questionButtons(item.options)
            FlowRow(
                Modifier.fillMaxWidth().padding(top = lx.u(0.6f)),
                horizontalArrangement = Arrangement.spacedBy(lx.u(0.5f), Alignment.End), verticalArrangement = Arrangement.spacedBy(lx.u(0.4f)),
            ) {
                opts.forEachIndexed { i, o ->
                    val last = i == opts.size - 1
                    LxButton(optionLabel(o), if (last && o.kind == "allow_once") ButtonKind.Primary else ButtonKind.Quiet, enabled = allShown || o.kind.startsWith("reject")) {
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

/**
 * Pictures to choose among: side by side, a tap chooses one, View shows it
 * full screen, Choose answers. Nothing is answered by a tap on a picture.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PickPanel(key: Key, seq: Long, request: String, item: Item, say: (SessProtocol.Reply) -> Unit) {
    val lx = LxTheme.current
    val pics = remember(item) { Convo.pictures(listOf(seq to item), item.parent) }
    var at by remember(key, request) { mutableStateOf(0) }
    val chosen = item.options[at.coerceIn(0, pics.lastIndex)]
    Column(Modifier.fillMaxWidth().padding(top = lx.u(0.5f))) {
        LxText(item.title, Type.heading, maxLines = 4)
        Row(
            Modifier.fillMaxWidth().padding(top = lx.u(0.5f)).horizontalScroll(rememberScrollState()).selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(lx.u(0.6f)),
        ) {
            pics.forEachIndexed { i, p ->
                val (bmp, failed) = rememberPreview(key, p)
                val shape = bmp?.let { it.width.toFloat() / it.height } ?: Pictures.shape(key, p) ?: (4f / 3f)
                val tall = minOf(lx.u(12f), lx.u(17f) / shape)
                Column(
                    Modifier.width(tall * shape).selectable(at == i, role = Role.RadioButton) { at = i },
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(
                        Modifier.fillMaxWidth().height(tall).clip(RoundedCornerShape(lx.radiusRow)).background(lx.ink(0.08f))
                            .border(if (at == i) 3.dp else lx.hairline, if (at == i) lx.roles.accent else lx.ink(0.16f), RoundedCornerShape(lx.radiusRow))
                            .padding(5.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (bmp != null) Image(bmp, null, contentScale = ContentScale.Fit, modifier = Modifier.matchParentSize())
                        else LxText(stringResource(if (failed) R.string.pick_not_here else R.string.loading), Type.caption, lx.ink2)
                    }
                    LxText(item.options[i].name, Type.caption, if (at == i) lx.roles.ink else lx.ink2, maxLines = 1)
                }
            }
        }
        FlowRow(
            Modifier.fillMaxWidth().padding(top = lx.u(0.6f)),
            horizontalArrangement = Arrangement.spacedBy(lx.u(0.5f), Alignment.End), verticalArrangement = Arrangement.spacedBy(lx.u(0.4f)),
        ) {
            LxButton(item.options.last().name) { Link.sessions.answer(key, request, item.options.last().id) { say(it) } }
            LxButton(stringResource(R.string.pick_view)) { PictureView.show(key, item.parent, pics[at]) }
            LxButton(stringResource(R.string.pick_choose, chosen.name), ButtonKind.Primary) { Link.sessions.answer(key, request, chosen.id) { say(it) } }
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
            Column(Modifier.heightIn(max = lx.u(18f)).verticalScroll(rememberScrollState())) {
                for (o in f.options) {
                    LxDoorRow(o.label, o.description, current = steps.picked(o.value)) { steps = steps.pick(o.value) }
                    // What the picked answer would look like, as the asker drew it.
                    if (steps.picked(o.value) && !o.preview.isNullOrBlank()) Box(
                        Modifier.fillMaxWidth().padding(vertical = lx.u(0.3f)).clip(RoundedCornerShape(lx.radiusRow)).background(lx.ink(0.06f))
                            .horizontalScroll(rememberScrollState()).padding(lx.u(0.6f)),
                    ) { LxText(o.preview, Type.data, lx.ink2) }
                }
            }
            if (f.otherKey != null) LxField(f.otherTitle ?: stringResource(R.string.other), steps.other[f.key] ?: "", { steps = steps.typeOther(it) })
        } else {
            LxField(f.title ?: f.key, steps.text[f.key] ?: "", { steps = steps.typeText(it) }, singleLine = false)
        }
        Row(Modifier.fillMaxWidth().padding(top = lx.u(0.6f)), horizontalArrangement = Arrangement.spacedBy(lx.u(0.5f), Alignment.End)) {
            if (steps.index > 0) LxButton(stringResource(R.string.back)) { steps = steps.back() }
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

/** A picked file's own name, and its size when the phone knows it. */
private fun named(ctx: android.content.Context, uri: Uri): Pair<String, Long?> {
    val cols = arrayOf(android.provider.OpenableColumns.DISPLAY_NAME, android.provider.OpenableColumns.SIZE)
    val got = runCatching {
        ctx.contentResolver.query(uri, cols, null, null, null)?.use { c ->
            if (!c.moveToFirst()) null else c.getString(0) to (if (c.isNull(1)) null else c.getLong(1))
        }
    }.getOrNull()
    return (got?.first?.ifBlank { null } ?: "file") to got?.second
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
