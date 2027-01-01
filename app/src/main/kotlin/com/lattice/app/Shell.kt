package com.lattice.app

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Tune
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.lattice.app.SessProtocol.Key
import com.lattice.app.lx.ButtonKind
import com.lattice.app.lx.Hint
import com.lattice.app.lx.LxButton
import com.lattice.app.lx.LxCaption
import com.lattice.app.lx.LxCard
import com.lattice.app.lx.LxEmptyState
import com.lattice.app.lx.LxOverlays
import com.lattice.app.lx.LxHints
import com.lattice.app.lx.LxStage
import com.lattice.app.lx.LxAsk
import com.lattice.app.lx.LxStatus
import com.lattice.app.lx.LxText
import com.lattice.app.lx.LxTheme
import com.lattice.app.lx.LxWordmark
import com.lattice.app.lx.StatusTone
import com.lattice.app.lx.Type
import com.lattice.app.lx.lxBackdrop
import com.lattice.app.lx.lxFocusRing
import kotlinx.coroutines.flow.MutableStateFlow
import java.text.DateFormat
import java.util.Date

/** A card that rises over the pages: the Desk page's doors and a window's verbs. */
enum class Sheet { Keyboard, SendText, Sound, Pairing, Settings, Window, Files }

/** A page inside Settings. */
enum class MorePage { Music, Hidden, Link }

/**
 * The app: one STAGE of pages on the bare card (the desk's blurred wallpaper
 * under a haze). Detent 0 is the Todo page, 1 the Desk (everything the app did before
 * sessions, minus the mirror), detent 1 the session list, then one page per
 * awake Agent Session. The session dial on either edge turns between them.
 * Before pairing, or while the desk does not answer, one card replaces the
 * stage as before.
 */
@Composable
fun LatticeApp(app: AppState) {
    val client by Link.client.collectAsState()
    val linkState by (client?.state ?: remember { MutableStateFlow(ControlChannelClient.LinkState.Disconnected) }).collectAsState()
    val bridgeUp by (client?.bridgeUp ?: remember { MutableStateFlow(false) }).collectAsState()

    var sheet by rememberSaveable { mutableStateOf<Sheet?>(null) }
    var morePage by rememberSaveable { mutableStateOf<MorePage?>(null) }
    var windowId by rememberSaveable { mutableStateOf<Long?>(null) }
    var mockup by rememberSaveable { mutableStateOf<String?>(null) }
    // Back over a sheet is the first link of the stage's one chain ([BackNav]).
    val closeSheet = { if (sheet == Sheet.Settings && morePage != null) morePage = null else sheet = null }

    // ONE meaning of "linked": every surface gates on this.
    val ready = bridgeUp && (linkState as? ControlChannelClient.LinkState.Connected)?.proto?.let { it >= 2 } == true
    var linkedSince by remember { mutableLongStateOf(0L) }
    var lostSince by remember { mutableLongStateOf(0L) }
    LaunchedEffect(ready) {
        val now = System.currentTimeMillis()
        if (ready) linkedSince = now else lostSince = now
    }
    val paired = app.paired
    // A pair link's outcome (refused, already paired, checking…) is the pairing
    // card's status line: a paired app opens that card so the line is seen.
    val notice by PairGate.notice.collectAsState()
    LaunchedEffect(notice) {
        if (notice) { PairGate.notice.value = false; if (paired) { sheet = Sheet.Pairing; windowId = null } }
    }

    // The todo widget opened the app while the desk is not linked: the Todo page
    // alone (it talks to home-services, not the desk); Back returns to the card.
    var todoAlone by remember { mutableStateOf(false) }
    LaunchedEffect(app.todoFocus, ready) { if (app.todoFocus != null && !ready) todoAlone = true; if (ready) todoAlone = false }
    BackHandler(enabled = todoAlone && !ready && sheet == null) { todoAlone = false }

    Box(Modifier.fillMaxSize().lxBackdrop()) {
      // Under a full-screen picture nothing else is there, for TalkBack neither.
      Box(if (PictureView.open != null) Modifier.fillMaxSize().clearAndSetSemantics {} else Modifier.fillMaxSize()) {
        when {
            todoAlone && !ready && sheet == null -> TodoPage(app, emptyList(), onTurn = {})
            !paired -> LxStage(Modifier.stageInsets()) { FirstRunCard(app, Modifier.weight(1f)) }
            !ready && sheet == null -> LxStage(Modifier.stageInsets()) {
                LinkLostCard(app = app, since = lostSince, modifier = Modifier.weight(1f), onMore = { sheet = Sheet.Settings; morePage = null })
            }
            // A chat's mockup link opens that page in the Files card, over the chat.
            else -> CompositionLocalProvider(LocalOpenMockup provides { rel -> mockup = rel; sheet = Sheet.Files }) {
                Stage(
                    app = app, ready = ready,
                    sheetOpen = sheet != null, onCloseSheet = closeSheet,
                    onSheet = { s, w -> sheet = s; windowId = w; if (s != Sheet.Settings) morePage = null },
                )
            }
        }

        // The card a door opens, over the pages; rendered for the LAST sheet so the hide animates a full card.
        var shown by remember { mutableStateOf(Sheet.Settings) }
        LaunchedEffect(sheet) { sheet?.let { shown = it } }
        val lx = LxTheme.current
        val fade = tween<Float>(lx.fast)
        AnimatedVisibility(
            visible = paired && sheet != null,
            enter = if (lx.reduceMotion) fadeIn(fade) else fadeIn(fade) + slideInVertically(tween(lx.fast)) { it / 12 },
            exit = if (lx.reduceMotion) fadeOut(fade) else fadeOut(fade) + slideOutVertically(tween(lx.fast)) { it / 12 },
        ) {
            val desk by Link.desk.collectAsState()
            LxStage(Modifier.stageInsets()) {
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    when (shown) {
                        Sheet.Keyboard -> KeysCard(ready = ready, termMode = DeskState.termSession != null, focused = desk.focused)
                        Sheet.SendText -> SayCard(ready = ready, focused = desk.focused, onDone = { if (sheet == Sheet.SendText) sheet = null })
                        Sheet.Sound -> EarsCard(app = app, ready = ready)
                        Sheet.Pairing -> PairingCard(app = app, linkedSince = linkedSince)
                        Sheet.Files -> FilesCard(onPair = { sheet = Sheet.Pairing }, mockup = mockup, onMockupTaken = { mockup = null }, onDone = { sheet = null })
                        Sheet.Settings -> MoreCard(app = app, desk = desk, page = morePage, onPage = { morePage = it })
                        Sheet.Window -> WindowCard(
                            desk = desk, id = windowId, enabled = ready,
                            onDone = { sheet = null; Link.requestDesk() },
                        )
                    }
                }
            }
        }

      }

        // The pictures chosen in a session, and one of them (or any) full screen.
        GalleryLayer()
        PictureMenu()
        PictureLayer()

        // A lattice://pair link asks here, over everything; nothing is stored until the answer.
        PairAsk(app)
    }
}

/** The stage's own insets: under the status bar, above the keyboard or the navigation bar. */
@Composable
fun Modifier.stageInsets(): Modifier = this
    .windowInsetsPadding(WindowInsets.statusBars)
    .windowInsetsPadding(WindowInsets.ime.union(WindowInsets.navigationBars))

/** Which desk window, if any, the Desk page is showing here (terminal or page). Read by the keyboard sheet. */
object DeskState {
    var termSession by mutableStateOf<String?>(null)
}

/**
 * The pages and the dial. The session pages come from [Sessions.pages]
 * (frozen while a session page or the dial is up, so nothing reorders under
 * the thumb); the current page and its neighbours stay attached (four at
 * most); the page on screen is remembered across launches.
 */
@Composable
private fun Stage(
    app: AppState,
    ready: Boolean,
    sheetOpen: Boolean,
    onCloseSheet: () -> Unit,
    onSheet: (Sheet, Long?) -> Unit,
) {
    val ctx = LocalContext.current
    val lx = LxTheme.current
    val sessOk by Link.sessAvailable.collectAsState()
    val brokers by Link.sessions.brokers.collectAsState()
    var dialOut by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf<Int?>(null) }
    var savedKey by rememberSaveable { mutableStateOf(app.lastPage ?: "list") }

    val onSession = savedKey.startsWith("s:")
    val pages: List<SessProtocol.Session> = remember(brokers, sessOk, onSession || dialOut) {
        if (sessOk) Link.sessions.pages(frozen = onSession || dialOut) else emptyList()
    }
    val keys = pages.map { it.key }
    val n = SessionLogic.FIRST + keys.size
    // A remembered session that is gone (asleep, ended) falls back to the list.
    val index = SessionLogic.indexOf(savedKey, keys).coerceIn(0, n - 1)
    fun go(i: Int) {
        val k = SessionLogic.pageKey(i.coerceIn(0, n - 1), keys)
        savedKey = k
        app.lastPage = k
        app.onLastPageChange(k)
    }

    // Deep links: a notification or the Converse tile names a session.
    var converseOn by remember { mutableStateOf<Key?>(null) }
    var pendingPage by remember { mutableStateOf<Key?>(null) }
    LaunchedEffect(app.openRequest, brokers) {
        val known = brokers.flatMap { br -> br.sessions.filter { it.awake }.map { it.key } }
        when (val o = SessionLogic.open(app.openRequest, app.lastPage, known, loaded = brokers.isNotEmpty())) {
            SessionLogic.Open.Wait -> return@LaunchedEffect
            SessionLogic.Open.Nothing -> {}
            SessionLogic.Open.List -> go(SessionLogic.LIST)
            is SessionLogic.Open.Page -> {
                pendingPage = o.key
                if (o.converse) converseOn = o.key
            }
        }
        app.openRequest = null
    }
    // The todo widget opened the app: its page (the page scrolls itself and clears the request).
    LaunchedEffect(app.todoFocus) { if (app.todoFocus != null && index != SessionLogic.TODO) go(SessionLogic.TODO) }

    // The page appears once the store lists it as a page; then go there.
    LaunchedEffect(pendingPage, keys) {
        val k = pendingPage ?: return@LaunchedEffect
        val i = keys.indexOf(k)
        if (i >= 0) { go(i + SessionLogic.FIRST); pendingPage = null }
    }

    val shown = preview ?: index
    LaunchedEffect(shown, keys, sessOk) {
        if (sessOk) Link.sessions.attachOnly(SessionLogic.attachKeys(shown, keys))
    }

    val titles = remember(pages) {
        listOf(ctx.getString(R.string.todo_page), ctx.getString(R.string.desk_title), ctx.getString(R.string.all_sessions)) + pages.map { it.title.ifBlank { it.name } }
    }
    val states = listOf("", "", "") + pages.map { it.state }
    val nextA = stringResource(R.string.act_next_session)
    val prevA = stringResource(R.string.act_prev_session)
    val actions = listOf(
        CustomAccessibilityAction(nextA) { if (index < n - 1) { go(index + 1); true } else false },
        CustomAccessibilityAction(prevA) { if (index > 0) { go(index - 1); true } else false },
    )
    val turn: (Int) -> Unit = { dir -> go(index + dir) }

    // ── Back: ONE ordered chain (BackNav), registered before the pages so a
    // menu or ask they raise (its own handler) sits above it. Turning to the
    // list is go(), so it animates like any page turn (a fade under reduce-motion).
    val slots = remember { BackSlots() }
    var dialCancel by remember { mutableIntStateOf(0) }
    val back = BackNav.decide(
        BackNav.State(
            page = BackNav.page(index),
            dialog = LxOverlays.open > 0,
            sheet = sheetOpen,
            dialOut = dialOut,
            conversing = slots.conversation != null,
            helper = slots.helper != null,
            deskView = slots.deskView != null,
        )
    )
    BackHandler(enabled = BackNav.handled(back)) {
        when (back) {
            BackNav.Action.CloseSheet -> onCloseSheet()
            BackNav.Action.CloseDial -> dialCancel++
            BackNav.Action.LeaveConversation -> slots.conversation?.invoke()
            BackNav.Action.LeaveHelper -> slots.helper?.invoke()
            BackNav.Action.LeaveDeskView -> slots.deskView?.invoke()
            BackNav.Action.ToList -> go(SessionLogic.LIST)
            BackNav.Action.Dialog, BackNav.Action.Exit -> {}
        }
    }

    CompositionLocalProvider(LocalBackSlots provides slots) {
    Box(Modifier.fillMaxSize()) {
        AnimatedContent(
            targetState = shown,
            transitionSpec = {
                val fade = tween<Float>(lx.fast)
                if (lx.reduceMotion || preview != null || dialOut) fadeIn(fade) togetherWith fadeOut(fade)
                else {
                    val dir = if (targetState > initialState) 1 else -1
                    (slideInHorizontally(tween(lx.fast)) { it / 6 * dir } + fadeIn(fade)) togetherWith
                        (slideOutHorizontally(tween(lx.fast)) { -it / 6 * dir } + fadeOut(fade))
                }
            },
            label = "page",
        ) { i ->
            Box(Modifier.fillMaxSize().alpha(if (preview != null) 0.55f else 1f)) {
                when {
                    i == SessionLogic.TODO -> TodoPage(app, actions, turn)
                    i == SessionLogic.DESK -> DeskPage(app, ready, actions, turn, onSheet, onTodo = { go(SessionLogic.TODO) })
                    !sessOk -> NoSessionsPage(app, actions, turn)
                    i == SessionLogic.LIST -> ListPage(app, actions, turn, onGo = { k -> pendingPage = k })
                    else -> keys.getOrNull(i - SessionLogic.FIRST)?.let { k ->
                        SessionPage(
                            key = k, session = pages[i - SessionLogic.FIRST], brokers = brokers, actions = actions, onTurn = turn,
                            converse = converseOn == k, onConverseTaken = { converseOn = null },
                            onGone = { go(SessionLogic.LIST) },
                        )
                    }
                }
            }
        }

        SessionDial(
            app = app, n = n, index = index, titles = titles, states = states,
            onOut = { dialOut = it; if (!it) preview = null },
            onPreview = { preview = it },
            onGo = { go(it) },
            cancel = dialCancel,
        )
    }
    }
}

/**
 * One page of the stage: the top band (title, the state line under it; a
 * horizontal fling on it turns one page), the body, and the bottom band. The
 * page is a pane for TalkBack, titled with what it is, and carries the
 * "next / previous session" actions.
 */
@Composable
fun PageFrame(
    title: String,
    caption: AnnotatedString,
    paneName: String,
    actions: List<CustomAccessibilityAction>,
    onTurn: (Int) -> Unit,
    onTitle: (() -> Unit)? = null,
    titleAction: String? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
    bottom: (@Composable ColumnScope.() -> Unit)? = null,
    body: @Composable ColumnScope.() -> Unit,
) {
    val lx = LxTheme.current
    val threshold = with(LocalDensity.current) { 72.dp.toPx() }
    // The band's drag handler lives as long as the page; [onTurn] closes over the
    // stage's index, which is stale when the page was first drawn as a dial
    // preview (index still the list): a swipe then turned from the list, i.e. to
    // the Desk (2026-12-12). Always call the current one.
    val turnNow by rememberUpdatedState(onTurn)
    Column(
        Modifier.fillMaxSize().stageInsets()
            .padding(start = lx.u(1.1f), end = lx.u(1.1f), top = lx.u(0.6f), bottom = lx.u(0.6f))
            .semantics { paneTitle = paneName; customActions = actions },
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = lx.u(3.1f)).padding(bottom = lx.u(0.7f))
                .pointerInput(Unit) {
                    var dx = 0f
                    detectHorizontalDragGestures(
                        onDragStart = { dx = 0f },
                        onDragEnd = { val t = DialMath.fling(1, 3, dx, threshold); if (t != 1) turnNow(t - 1) },
                        onHorizontalDrag = { _, d -> dx += d },
                    )
                },
            verticalAlignment = Alignment.Bottom,
        ) {
            Column(
                Modifier.weight(1f)
                    .then(
                        if (onTitle != null) Modifier.clickable(role = Role.Button, onClickLabel = titleAction, onClick = onTitle).lxFocusRing(true)
                        else Modifier
                    )
                    .semantics(mergeDescendants = true) { contentDescription = "$title, $caption" },
            ) {
                LxText(title, Type.title, maxLines = 1)
                LxText(caption.text, Type.caption, lx.ink3, maxLines = 1)
            }
            trailing?.invoke(this)
        }
        Column(Modifier.weight(1f).fillMaxWidth(), content = body)
        if (bottom != null) Column(Modifier.fillMaxWidth().padding(top = lx.u(0.6f)), content = bottom)
    }
}

/** No `sess` cap on this link: one card where the list and the session pages would be. */
@Composable
private fun NoSessionsPage(app: AppState, actions: List<CustomAccessibilityAction>, onTurn: (Int) -> Unit) {
    val lx = LxTheme.current
    PageFrame(
        title = stringResource(R.string.all_sessions), caption = AnnotatedString(linkCaption(app)),
        paneName = stringResource(R.string.all_sessions), actions = actions, onTurn = onTurn,
    ) {
        Spacer(Modifier.weight(1f))
        LxEmptyState(
            headline = stringResource(R.string.sess_need_tailnet),
            footnote = stringResource(R.string.sess_need_tailnet_body),
        )
        Spacer(Modifier.height(lx.u(1f)))
        Spacer(Modifier.weight(1f))
    }
}

/** "linked · framework", "linked over Wi-Fi · framework", "not linked". */
@Composable
fun linkCaption(app: AppState): String {
    val client by Link.client.collectAsState()
    val st by (client?.state ?: remember { MutableStateFlow(ControlChannelClient.LinkState.Disconnected) }).collectAsState()
    val host = Names.host(app.host)
    return when (st) {
        is ControlChannelClient.LinkState.Connected -> stringResource(R.string.linked_host, host)
        ControlChannelClient.LinkState.Connecting -> stringResource(R.string.connecting_host, host)
        else -> stringResource(R.string.not_linked_host, host)
    }
}

/** Before pairing (frame A): one card, one job — and the code dialog over it (A2). */
@Composable
private fun FirstRunCard(app: AppState, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val lx = LxTheme.current
    val pairing = rememberPairingState()
    val strings = rememberPairingStrings()
    var typing by remember { mutableStateOf(false) }
    BackHandler(enabled = typing) { typing = false }
    LxCard(
        modifier = modifier,
        active = true,
        top = {
            Column(Modifier.weight(1f)) {
                LxWordmark(stringResource(R.string.app_name))
                LxCaption(stringResource(R.string.not_paired))
            }
        },
        tile = {
            Spacer(Modifier.weight(1f))
            Box(Modifier.alpha(if (typing) 0.45f else 1f)) {
                LxEmptyState(
                    headline = stringResource(R.string.pair_headline),
                    steps = listOf(stringResource(R.string.pair_step_1), stringResource(R.string.pair_step_2), stringResource(R.string.pair_step_3)),
                    footnote = stringResource(R.string.pair_footnote),
                )
            }
            if (typing) {
                Spacer(Modifier.height(lx.u(0.8f)))
                PairingDialog(app, pairing, enabled = !pairing.searching)
            }
            val qrStatus by MainActivity.pairStatus.collectAsState()
            if (!typing) qrStatus?.let { (text, tone) -> LxStatus(text, tone) }
            Spacer(Modifier.weight(1f))
        },
        bottom = {
            if (typing) {
                LxHints(listOf(Hint("◀", stringResource(R.string.back_to_scan))))
                // connect appears once the code is complete, never dimmed before.
                if (pairing.complete(app.psk)) LxButton(stringResource(R.string.connect), ButtonKind.Primary, enabled = !pairing.searching) {
                    pairing.connect(ctx, app, scope, strings)
                }
            } else {
                Spacer(Modifier.weight(1f))
                LxButton(stringResource(R.string.type_the_code)) { typing = true }
                LxButton(stringResource(R.string.scan), ButtonKind.Primary, icon = Icons.Filled.QrCodeScanner) { openScanner(ctx) }
            }
        },
    )
}

/**
 * The ask a lattice://pair link stages ([PairGate]). First pairing: a plain
 * ask, Cancel left, Pair lower right. Already paired: the red ask, Keep left
 * (Back and the scrim keep too), Replace in red. The title carries the hosts
 * (TalkBack reads both); the body lists every address the phone will dial,
 * one per line, as stored, and the LAN entries it ignored.
 *
 * The answer is bound to the staged id this ask DREW: [PairGate.take] applies
 * nothing if what is staged is no longer that decision.
 */
@Composable
private fun PairAsk(app: AppState) {
    val ctx = LocalContext.current
    val staged by PairGate.staged.collectAsState()
    // Keep drawing the last ask while it fades out.
    var last by remember { mutableStateOf<PairGate.Staged?>(null) }
    LaunchedEffect(staged) { staged?.let { last = it } }
    val shown = staged ?: last
    val d = shown?.decision
    val link = when (d) {
        is PairLinks.Decision.ConfirmFirst -> d.link
        is PairLinks.Decision.ConfirmReplace -> d.link
        else -> null
    }
    val replace = d as? PairLinks.Decision.ConfirmReplace
    val offerAdd = replace?.canAdd == true
    val lines = buildList {
        if (replace?.codeChanges == true && !offerAdd) add(stringResource(R.string.pair_ask_code_changes))
        if (replace?.lanChanges == true && !offerAdd) add(stringResource(R.string.pair_ask_lan_changes))
        if (link != null) {
            add("")
            add(stringResource(R.string.pair_ask_dials))
            link.candidates.forEach { add("  $it") }
            link.ignored.forEach { add(stringResource(R.string.pair_ask_ignored, it)) }
        }
    }.joinToString("\n")

    // Judge again against what is stored NOW, then act on the answer only if
    // the staged decision is still the one this ask drew. A code typed
    // meanwhile turns a first pairing into a replacement, which must ask in
    // red (a new id, so this tap cannot approve it).
    fun answer(adding: Boolean) {
        val drawn = shown ?: return
        val l = when (val dd = drawn.decision) {
            is PairLinks.Decision.ConfirmFirst -> dd.link
            is PairLinks.Decision.ConfirmReplace -> dd.link
            else -> null
        } ?: return
        val now = PairLinks.decide(l, MainActivity.stored(ctx, app.psk, app.host))
        when {
            now is PairLinks.Decision.ConfirmReplace && drawn.decision !is PairLinks.Decision.ConfirmReplace ->
                PairGate.restage(drawn.id, now)
            now is PairLinks.Decision.NoOp -> PairGate.cancel(drawn.id)
            // Add was offered for another desk; if it no longer is one, ask again.
            adding && (now as? PairLinks.Decision.ConfirmReplace)?.canAdd != true -> PairGate.restage(drawn.id, now)
            else -> if (PairGate.take(drawn.id) != null) {
                if (adding) MainActivity.applyMusicDesk(ctx, l) else MainActivity.applyPairLink(ctx, app, l)
                PairGate.notice.value = true
            }
        }
    }

    LxAsk(
        shown = staged?.decision.let { it is PairLinks.Decision.ConfirmFirst || it is PairLinks.Decision.ConfirmReplace },
        title = when {
            offerAdd -> stringResource(R.string.pair_ask_add, Names.host(replace!!.link.host))
            replace != null -> stringResource(R.string.pair_ask_replace, replace.oldHost, replace.link.host)
            else -> stringResource(R.string.pair_ask_first, link?.host ?: "")
        },
        body = when {
            offerAdd -> stringResource(R.string.pair_ask_add_body, Names.host(replace!!.link.host), Names.host(replace.oldHost))
            replace != null -> stringResource(R.string.pair_ask_replace_body, replace.oldHost, replace.link.host)
            else -> stringResource(R.string.pair_ask_first_body, link?.host ?: "")
        } + "\n\n" + lines,
        keep = stringResource(if (replace != null) R.string.keep else R.string.cancel),
        confirm = stringResource(when { offerAdd -> R.string.add; replace != null -> R.string.replace; else -> R.string.pair }),
        danger = replace != null && !offerAdd,
        alt = if (offerAdd) stringResource(R.string.replace) else null,
        onAlt = { answer(adding = false) },
        onKeep = { shown?.let { PairGate.cancel(it.id) } },
        onConfirm = { answer(adding = offerAdd) },
    )
}

/** Paired, not answering (frame L): keeps the desktop's name, retries on its own, offers Settings only. */
@Composable
private fun LinkLostCard(app: AppState, since: Long, modifier: Modifier = Modifier, onMore: () -> Unit) {
    val ctx = LocalContext.current
    val host = Names.host(app.host)
    val time = remember(since) { if (since > 0) DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(since)) else null }
    LxCard(
        modifier = modifier,
        active = true,
        top = {
            Column(Modifier.weight(1f)) {
                LxWordmark(host)
                LxCaption(time?.let { stringResource(R.string.not_answering_since, it) } ?: stringResource(R.string.not_answering))
            }
            LxButton(null, icon = Icons.Filled.Tune, contentDescription = stringResource(R.string.settings_title), onClick = onMore)
        },
        tile = {
            Spacer(Modifier.weight(1f))
            LxEmptyState(
                headline = stringResource(R.string.desktop_not_answering, host),
                steps = listOf(stringResource(R.string.lost_step_1), stringResource(R.string.lost_step_2), stringResource(R.string.lost_step_3)),
                footnote = stringResource(R.string.lost_footnote),
            )
            Spacer(Modifier.weight(1f))
            // The desk refused this phone's device key: say why, not "trying".
            val refusal by DevicePairing.refusal.collectAsState()
            refusal?.let { LxStatus(it, StatusTone.Error) }
                ?: LxStatus(time?.let { stringResource(R.string.last_answer, it) } ?: stringResource(R.string.not_answering), StatusTone.Warn)
        },
        bottom = {
            Spacer(Modifier.weight(1f))
            LxButton(stringResource(R.string.try_now), ButtonKind.Primary, icon = Icons.Filled.Refresh) {
                // The beacon owns the control channel; bouncing it reconnects now.
                MediaSessionBeaconService.restart(ctx, "try now")
            }
        },
    )
}
