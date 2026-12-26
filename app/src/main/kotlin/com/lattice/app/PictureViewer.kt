package com.lattice.app

import android.content.Context
import android.widget.Toast
import android.graphics.Bitmap
import android.hardware.display.DisplayManager
import android.view.Display
import android.view.accessibility.AccessibilityManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.key.Key as K
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import com.lattice.app.Convo.Pic
import com.lattice.app.PictureMath.Size
import com.lattice.app.PictureMath.View
import com.lattice.app.Pictures.Original
import com.lattice.app.Pictures.Why
import com.lattice.app.SessProtocol.Key
import com.lattice.app.lx.ButtonKind
import com.lattice.app.lx.CountOverlay
import com.lattice.app.lx.LxButton
import com.lattice.app.lx.LxIconButton
import com.lattice.app.lx.LxMenu
import com.lattice.app.lx.LxStatus
import com.lattice.app.lx.LxText
import com.lattice.app.lx.LxTheme
import com.lattice.app.lx.MenuItem
import com.lattice.app.lx.StatusTone
import com.lattice.app.lx.Type
import com.lattice.app.lx.symbol
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Which picture is full screen, if any. It outlives the activity on purpose:
 * setting a wallpaper changes the system's colours, which restarts it.
 */
object PictureView {
    /** [helper]: the helper's own view it was opened from; [pic] = [Pic.key]; [chosen]: from the gallery, which it stays in. */
    data class Open(val key: Key, val helper: String?, val pic: String, val chosen: Boolean = false)

    var open by mutableStateOf<Open?>(null)
        private set
    /** Placing it as the wallpaper: the original it is cut from. */
    var placing by mutableStateOf<Original.Ready?>(null)
    /** What the last press came to: saved, set, or why not. */
    var note by mutableStateOf<Pair<String, StatusTone>?>(null)
    /** The press being worked on; a second one waits for it. */
    var busy by mutableStateOf(false)

    /** Finishes a press even when the activity is restarted under it. */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    fun show(key: Key, helper: String?, pic: Pic, chosen: Boolean = false) { note = null; placing = null; open = Open(key, helper, pic.key, chosen) }
    fun turnedTo(pic: Pic) { open?.let { if (it.pic != pic.key) { open = it.copy(pic = pic.key); note = null } } }
    fun close() { open = null; placing = null; note = null }
}

/** The full-screen picture over everything, faded in and out. */
@Composable
fun PictureLayer() {
    val lx = LxTheme.current
    val open = PictureView.open
    var last by remember { mutableStateOf(open) }
    if (open != null && open != last) last = open
    CountOverlay(open != null)
    AnimatedVisibility(open != null, enter = fadeIn(tween(lx.fast)), exit = fadeOut(tween(lx.fast))) {
        last?.let { Viewer(it) }
    }
    // After the viewer, so it is asked first.
    BackHandler(enabled = open != null) { if (PictureView.placing != null) PictureView.placing = null else PictureView.close() }
}

@Composable
private fun Viewer(o: PictureView.Open) {
    val lx = LxTheme.current
    val ctx = LocalContext.current
    val store = Link.sessions
    val t by remember(o.key) { store.transcript(o.key) }.collectAsState()
    val linked by store.connected.collectAsState()
    val found = remember(t.items, o.helper, o.chosen) { if (o.chosen) Convo.chosen(t.items) else Convo.pictures(t.items, o.helper) }
    // A replay starts from an empty conversation: what was here stays until it is truly gone.
    var pics by remember(o.key, o.helper, o.chosen) { mutableStateOf(found) }
    if (found.isNotEmpty() && found != pics) pics = found
    LaunchedEffect(found.isEmpty(), t.attached) { if (found.isEmpty() && (t.attached || pics.isEmpty())) { delay(3000); PictureView.close() } }
    if (pics.isEmpty()) return
    val pager = rememberPagerState(initialPage = pics.indexOfFirst { it.key == o.pic }.coerceAtLeast(0)) { pics.size }
    val at = pager.settledPage.coerceIn(0, pics.size - 1)
    val pic = pics[at]
    val pane = stringResource(R.string.picture_pane)
    val scope = rememberCoroutineScope()

    // The page it is on, by picture: older ones may load in front of it.
    val live by rememberUpdatedState(pics)
    LaunchedEffect(pager) { snapshotFlow { pager.settledPage }.collect { p -> live.getOrNull(p)?.let { PictureView.turnedTo(it) } } }
    // At the first one, the conversation may hold older ones.
    LaunchedEffect(at == 0, t.hasMore, t.loading, linked) { if (at == 0 && t.hasMore && !t.loading && linked) store.loadMore(o.key) }
    // Again after a while: the desk's own programs come back later than the link.
    LaunchedEffect(pic.key, linked) {
        for (wait in Pictures.AGAIN) {
            if ((Pictures.await(ctx, o.key, pic) as? Original.Failed)?.why != Why.Link || !linked) break
            delay(wait)
        }
    }
    val focus = LocalFocusManager.current
    LaunchedEffect(Unit) { focus.clearFocus() }   // the prompt's keyboard goes

    val a11y = remember { ctx.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager }
    var touch by remember { mutableStateOf(a11y?.isTouchExplorationEnabled == true) }
    DisposableEffect(a11y) {
        val l = AccessibilityManager.TouchExplorationStateChangeListener { touch = it }
        a11y?.addTouchExplorationStateChangeListener(l)
        onDispose { a11y?.removeTouchExplorationStateChangeListener(l) }
    }
    var bars by remember { mutableStateOf(true) }

    Box(Modifier.fillMaxSize().background(lx.roles.ground).semantics { paneTitle = pane }) {
        HorizontalPager(pager, Modifier.fillMaxSize(), key = { pics.getOrNull(it)?.key ?: it }, beyondViewportPageCount = 1) { p ->
            pics.getOrNull(p)?.let { one ->
                PicturePage(
                    o.key, one, stringResource(R.string.picture_of_n, p + 1, pics.size), here = p == at,
                    onTap = { if (!touch) bars = !bars },
                    onTurn = { d -> if (p + d in pics.indices) { scope.launch { if (lx.reduceMotion) pager.scrollToPage(p + d) else pager.animateScrollToPage(p + d) }; true } else false },
                )
            }
        }
        val fade = tween<Float>(lx.instant)
        AnimatedVisibility(bars || touch, Modifier.align(Alignment.TopCenter), enter = fadeIn(fade), exit = fadeOut(fade)) {
            Row(
                Modifier.fillMaxWidth().background(lx.roles.ground.copy(alpha = 0.88f))
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                    .padding(start = lx.u(1.1f), end = lx.u(0.6f), top = lx.u(0.3f), bottom = lx.u(0.3f)),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                LxText(stringResource(R.string.picture_of_n, at + 1, pics.size), Type.body, maxLines = 1, modifier = Modifier.weight(1f))
                LxIconButton(symbol("close")!!, stringResource(R.string.close)) { PictureView.close() }
            }
        }
        AnimatedVisibility(bars || touch, Modifier.align(Alignment.BottomCenter), enter = fadeIn(fade), exit = fadeOut(fade)) { Bottom(o.key, pic) }

        AnimatedVisibility(PictureView.placing != null, enter = fadeIn(tween(lx.fast)), exit = fadeOut(tween(lx.fast))) {
            var file by remember { mutableStateOf(PictureView.placing) }
            PictureView.placing?.let { file = it }
            file?.let { WallpaperPlacer(it) }
        }
    }
}

/** The caption, what is going on, and the three things to do with it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Bottom(key: Key, pic: Pic) {
    val lx = LxTheme.current
    val ctx = LocalContext.current
    val state by remember(key, pic.key) { Pictures.original(key, pic) }.collectAsState()
    val caption = remember(pic.caption) { plainText(pic.caption) }
    // Only a fetch that takes a while is worth a line.
    var slow by remember(pic.key) { mutableStateOf(false) }
    LaunchedEffect(pic.key, state is Original.Loading) { slow = false; if (state is Original.Loading) { delay(500); slow = true } }

    fun withOriginal(run: suspend (Original.Ready) -> Pair<String, StatusTone>?) {
        if (PictureView.busy) return
        PictureView.busy = true
        PictureView.note = null
        val app = ctx.applicationContext
        PictureView.scope.launch {
            try {
                val o = Pictures.await(app, key, pic)
                if (PictureView.open?.pic != pic.key) return@launch   // closed or turned meanwhile
                PictureView.note = when (o) {
                    is Original.Ready -> run(o)
                    is Original.Failed -> whyText(app, o.why)
                    else -> null
                }
            } finally { PictureView.busy = false }
        }
    }

    Column(
        Modifier.fillMaxWidth().background(lx.roles.ground.copy(alpha = 0.88f))
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
            .padding(horizontal = lx.u(1.1f), vertical = lx.u(0.6f)),
        verticalArrangement = Arrangement.spacedBy(lx.u(0.5f)),
    ) {
        if (caption.isNotEmpty()) LxText(caption, Type.caption, lx.ink2, maxLines = 3)
        val note = PictureView.note
        val s = state
        when {
            note != null -> LxStatus(note.first, note.second)
            s is Original.Failed -> whyText(ctx, s.why).let { LxStatus(it.first, it.second) }
            s is Original.Loading && slow -> LxText(
                if (s.size > 0) stringResource(R.string.picture_loading_pct, (100 * s.got / s.size).toInt()) else stringResource(R.string.picture_loading),
                Type.caption, lx.ink2, maxLines = 1,
            )
        }
        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(lx.u(0.5f), Alignment.End), verticalArrangement = Arrangement.spacedBy(lx.u(0.4f)),
        ) {
            LxButton(stringResource(R.string.download), icon = symbol("download")) {
                withOriginal { o -> saveWords(ctx.applicationContext, o) }
            }
            LxButton(stringResource(R.string.share), icon = symbol("share")) {
                withOriginal { o -> if (PictureOut.share(ctx, o)) null else ctx.getString(R.string.picture_share_failed) to StatusTone.Error }
            }
            LxButton(stringResource(R.string.wallpaper), icon = symbol("wallpaper")) {
                if (!PictureOut.canSetWallpaper(ctx)) PictureView.note = ctx.getString(R.string.wallpaper_not_allowed) to StatusTone.Warn
                else withOriginal { o -> PictureView.placing = o; null }
            }
        }
    }
}

private suspend fun saveWords(ctx: Context, o: Original.Ready): Pair<String, StatusTone> = when (PictureOut.download(ctx, o)) {
    PictureOut.Saved.New -> ctx.getString(R.string.picture_saved) to StatusTone.Ok
    PictureOut.Saved.Already -> ctx.getString(R.string.picture_saved_already) to StatusTone.Ok
    PictureOut.Saved.Failed -> ctx.getString(R.string.picture_save_failed) to StatusTone.Error
}

/** The picture being held, in a conversation or the gallery: [PictureMenu] asks what to do with it. */
object PictureHold {
    var held by mutableStateOf<Pair<Key, Pic>?>(null)
}

/**
 * What holding a picture offers, without opening it: Download and Share, the
 * full picture either way. The words come as a toast: whatever is on screen by
 * then has no line for them.
 */
@Composable
fun PictureMenu() {
    val ctx = LocalContext.current
    val app = ctx.applicationContext
    fun say(words: String) = Toast.makeText(app, words, Toast.LENGTH_LONG).show()
    fun take(what: Pair<Key, Pic>, run: suspend (Original.Ready) -> String?) {
        if (PictureView.busy) return
        PictureView.busy = true
        PictureView.scope.launch {
            val slow = launch { delay(700); say(app.getString(R.string.picture_loading)) }
            try {
                val o = Pictures.await(app, what.first, what.second)
                slow.cancel()
                when (o) {
                    is Original.Ready -> run(o)
                    is Original.Failed -> whyText(app, o.why).first
                    else -> null
                }?.let { say(it) }
            } finally { slow.cancel(); PictureView.busy = false }
        }
    }
    val held = PictureHold.held
    var last by remember { mutableStateOf(held) }
    if (held != null) last = held
    LxMenu(
        shown = held != null, title = stringResource(R.string.picture),
        items = last?.let { what ->
            listOf(
                MenuItem(stringResource(R.string.download)) { take(what) { saveWords(app, it).first } },
                MenuItem(stringResource(R.string.share)) { take(what) { if (PictureOut.share(ctx, it)) null else app.getString(R.string.picture_share_failed) } },
            )
        }.orEmpty(),
        onDismiss = { PictureHold.held = null },
    )
}

private fun whyText(ctx: Context, w: Why): Pair<String, StatusTone> = when (w) {
    Why.Desk -> ctx.getString(R.string.picture_desk_old) to StatusTone.Warn
    Why.Link -> ctx.getString(R.string.picture_no_link) to StatusTone.Warn
    Why.Gone -> ctx.getString(R.string.picture_gone) to StatusTone.Error
    Why.Unreadable -> ctx.getString(R.string.picture_unreadable) to StatusTone.Error
}

private fun plainText(md: String): String = Markdown.parse(md).joinToString(" ") { b ->
    when (b) {
        is Markdown.Block.Para -> Markdown.plain(b.spans)
        is Markdown.Block.Heading -> Markdown.plain(b.spans)
        is Markdown.Block.Code -> b.text
        is Markdown.Block.Items -> b.items.joinToString(" ") { it.first + " " + Markdown.plain(it.second) }
        is Markdown.Block.Table -> ""
    }
}.trim()

/** Where one picture sits, and how big its box is. */
private class Zoom {
    var view by mutableStateOf(View())
    var box by mutableStateOf(Size(1f, 1f))
}

@Composable
private fun PicturePage(key: Key, pic: Pic, name: String, here: Boolean, onTap: () -> Unit, onTurn: (Int) -> Boolean) {
    val lx = LxTheme.current
    val ctx = LocalContext.current
    val original by remember(key, pic.key) { Pictures.original(key, pic) }.collectAsState()
    val linked by Link.sessions.connected.collectAsState()
    var small by remember(pic.key) { mutableStateOf(Pictures.cached(key, pic)) }
    var full by remember(pic.key) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(pic.key, linked) {
        for (wait in Pictures.AGAIN) {
            if (small == null) small = Pictures.preview(ctx, key, pic)
            if (small != null || !linked) break
            delay(wait)
        }
    }
    // Whole pixels only for the page you are on: neighbours keep their preview.
    LaunchedEffect(original, here) {
        val o = original
        if (!here) { delay(400); full = null } else if (o is Original.Ready && full == null) full = Pictures.decode(o.file)?.asImageBitmap()
    }
    val zoom = remember(pic.key) { Zoom() }
    LaunchedEffect(here) { if (!here) zoom.view = View() }
    val scope = rememberCoroutineScope()
    val anim = remember { Animatable(0f) }
    val bmp = full ?: small
    val base = bmp?.let { PictureMath.fit(Size(it.width.toFloat(), it.height.toFloat()), zoom.box) }
    fun glide(to: View) {
        val from = zoom.view
        scope.launch {
            anim.snapTo(0f)
            anim.animateTo(1f, tween(lx.fast)) { zoom.view = mix(from, to, value) }
            zoom.view = to
        }
    }
    fun step(k: Float): Boolean { base ?: return false; glide(PictureMath.zoom(zoom.view, k, 0f, 0f, 0f, 0f, base, zoom.box)); return true }
    /** The view goes [dx], [dy] quarter screens; false at the edge. */
    fun look(dx: Int, dy: Int): Boolean {
        base ?: return false
        if (zoom.view.scale <= 1.01f) return false
        val to = PictureMath.clamp(zoom.view.copy(x = zoom.view.x - dx * zoom.box.w / 4, y = zoom.view.y - dy * zoom.box.h / 4), base, zoom.box)
        if (abs(to.x - zoom.view.x) < 1f && abs(to.y - zoom.view.y) < 1f) return false
        glide(to); return true
    }
    val looks = listOf(R.string.look_left to (-1 to 0), R.string.look_right to (1 to 0), R.string.look_up to (0 to -1), R.string.look_down to (0 to 1))
        .map { (s, d) -> stringResource(s) to d }
    val zoomed = zoom.view.scale > 1.01f
    val zoomIn = stringResource(R.string.zoom_in); val zoomOut = stringResource(R.string.zoom_out)
    val next = stringResource(R.string.next_picture); val prev = stringResource(R.string.previous_picture)
    val spoken = if (pic.caption.isBlank()) name else name + ". " + plainText(pic.caption)
    val focus = remember { FocusRequester() }
    LaunchedEffect(here) { if (here) runCatching { focus.requestFocus() } }
    Box(
        Modifier.fillMaxSize()
            .semantics {
                contentDescription = spoken; role = Role.Image
                customActions = listOf(
                    CustomAccessibilityAction(next) { onTurn(1) }, CustomAccessibilityAction(prev) { onTurn(-1) },
                    CustomAccessibilityAction(zoomIn) { step(1.6f) }, CustomAccessibilityAction(zoomOut) { step(1 / 1.6f) },
                ) + if (zoomed) looks.map { (s, d) -> CustomAccessibilityAction(s) { look(d.first, d.second) } } else emptyList()
            }
            .onKeyEvent { e ->
                if (e.type != KeyEventType.KeyDown) false else when (e.key) {
                    K.DirectionRight -> look(1, 0) || onTurn(1)
                    K.DirectionLeft -> look(-1, 0) || onTurn(-1)
                    K.DirectionUp -> look(0, -1)
                    K.DirectionDown -> look(0, 1)
                    K.Plus, K.Equals, K.NumPadAdd -> step(1.6f)
                    K.Minus, K.NumPadSubtract -> step(1 / 1.6f)
                    K.Zero -> { glide(View()); true }
                    K.Escape -> { PictureView.close(); true }
                    else -> false
                }
            }
            .focusRequester(focus).focusable(),
        contentAlignment = Alignment.Center,
    ) {
        if (bmp != null && base != null) {
            ZoomPicture(bmp, base, zoom, turns = true, onTap = onTap, onDoubleTap = { x, y -> glide(PictureMath.doubleTap(zoom.view, x, y, base, zoom.box)) })
        } else {
            // Not here yet: says so, and a tap still hides the bars.
            Box(Modifier.fillMaxSize().onSizeChanged { zoom.box = Size(it.width.toFloat(), it.height.toFloat()) }.pointerInput(Unit) { detectTapGestures { onTap() } }, contentAlignment = Alignment.Center) {
                if (original !is Original.Failed) LxText(stringResource(R.string.loading), Type.caption, lx.ink2)
            }
        }
    }
}

private fun mix(a: View, b: View, t: Float) =
    View(a.scale + (b.scale - a.scale) * t, a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t)

/**
 * A picture under the fingers: two pinch and move it, one moves it while it is
 * bigger than its box, a double tap is [onDoubleTap]. With [turns], a one-finger
 * drag that finds the picture's edge is left to the pager, which turns the page.
 */
@Composable
private fun ZoomPicture(bmp: ImageBitmap, base: Size, zoom: Zoom, turns: Boolean, onTap: () -> Unit, onDoubleTap: (Float, Float) -> Unit) {
    val b by rememberUpdatedState(base)
    val tap by rememberUpdatedState(onTap)
    val twice by rememberUpdatedState(onDoubleTap)
    Canvas(
        Modifier.fillMaxSize()
            .onSizeChanged { zoom.box = Size(it.width.toFloat(), it.height.toFloat()) }
            .pointerInput(Unit) {
                detectTapGestures(onTap = { tap() }, onDoubleTap = { twice(it.x - size.width / 2f, it.y - size.height / 2f) })
            }
            // Inner of the two: it takes a move before the tap detector or the pager sees it.
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    var pinch = false; var moving = false; var gone = Offset.Zero
                    while (true) {
                        val ev = awaitPointerEvent()
                        val down = ev.changes.count { it.pressed }
                        if (down == 0) break
                        if (down >= 2) pinch = true
                        val pan = ev.calculatePan()
                        if (pinch) {
                            val c = ev.calculateCentroid(useCurrent = false)
                            if (c != Offset.Unspecified) {
                                zoom.view = PictureMath.zoom(zoom.view, ev.calculateZoom(), c.x - size.width / 2f, c.y - size.height / 2f, pan.x, pan.y, b, zoom.box)
                            }
                            // Every change: a second finger alone must not read as a tap or a page turn.
                            ev.changes.forEach { it.consume() }
                            continue
                        }
                        if (!moving) {
                            gone += pan
                            if (hypot(gone.x, gone.y) < viewConfiguration.touchSlop) continue
                            if (turns && abs(gone.x) > abs(gone.y) && !PictureMath.canPan(zoom.view, gone.x, b, zoom.box)) break
                            if (turns && zoom.view.scale <= 1.01f) break
                            moving = true
                        }
                        zoom.view = PictureMath.clamp(zoom.view.copy(x = zoom.view.x + pan.x, y = zoom.view.y + pan.y), b, zoom.box)
                        ev.changes.forEach { if (it.positionChanged()) it.consume() }
                    }
                }
            },
    ) {
        val v = zoom.view
        val w = base.w * v.scale; val h = base.h * v.scale
        drawImage(
            bmp, srcSize = IntSize(bmp.width, bmp.height),
            dstOffset = IntOffset(((size.width - w) / 2 + v.x).toInt(), ((size.height - h) / 2 + v.y).toInt()),
            dstSize = IntSize(w.toInt().coerceAtLeast(1), h.toInt().coerceAtLeast(1)), filterQuality = FilterQuality.High,
        )
    }
}

/**
 * Placing it as the wallpaper: the picture fills the phone's screen exactly as
 * the wallpaper will, moved and zoomed under the fingers; Set asks which screen.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WallpaperPlacer(o: Original.Ready) {
    val lx = LxTheme.current
    val ctx = LocalContext.current
    var bmp by remember(o) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(o) {
        bmp = Pictures.decode(o.file)
        if (bmp == null) { PictureView.note = ctx.getString(R.string.picture_unreadable) to StatusTone.Error; PictureView.placing = null }
    }
    // The panel as it is held upright, whatever way it is turned now.
    val panel = remember { ctx.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)?.mode?.let { IntSize(it.physicalWidth, it.physicalHeight) } ?: IntSize(1080, 2400) }
    val zoom = remember(o) { Zoom() }
    var asking by remember { mutableStateOf(false) }
    val img = remember(bmp) { bmp?.asImageBitmap() }
    val base = img?.let { PictureMath.cover(Size(it.width.toFloat(), it.height.toFloat()), zoom.box) }
    val pane = stringResource(R.string.wallpaper_pane)
    val names = listOf(R.string.zoom_in, R.string.zoom_out, R.string.move_left, R.string.move_right, R.string.move_picture_up, R.string.move_picture_down).map { stringResource(it) }
    fun nudge(k: Float, dx: Float, dy: Float): Boolean {
        base ?: return false
        zoom.view = PictureMath.zoom(zoom.view, k, 0f, 0f, dx * zoom.box.w / 8, dy * zoom.box.h / 8, base, zoom.box)
        return true
    }
    fun set(where: PictureOut.Where) {
        val b = bmp ?: return
        base ?: return
        if (PictureView.busy) return
        PictureView.busy = true
        val crop = PictureMath.crop(zoom.view, Size(b.width.toFloat(), b.height.toFloat()), base, zoom.box)
        val app = ctx.applicationContext
        PictureView.scope.launch {
            try {
                val ok = PictureOut.wallpaper(app, b, crop, panel.width, panel.height, where)
                PictureView.note = when {
                    !ok -> app.getString(R.string.wallpaper_failed) to StatusTone.Error
                    where == PictureOut.Where.Home -> app.getString(R.string.wallpaper_set_home) to StatusTone.Ok
                    where == PictureOut.Where.Lock -> app.getString(R.string.wallpaper_set_lock) to StatusTone.Ok
                    else -> app.getString(R.string.wallpaper_set_both) to StatusTone.Ok
                }
                PictureView.placing = null
            } finally { PictureView.busy = false }
        }
    }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    // Opaque and touched first: nothing under it moves.
    Box(Modifier.fillMaxSize().background(lx.roles.ground).pointerInput(Unit) { detectTapGestures { } }.semantics { paneTitle = pane }, contentAlignment = Alignment.Center) {
        Box(
            Modifier.aspectRatio(panel.width.toFloat() / panel.height)
                .semantics {
                    contentDescription = pane; role = Role.Image
                    customActions = listOf(
                        CustomAccessibilityAction(names[0]) { nudge(1.3f, 0f, 0f) }, CustomAccessibilityAction(names[1]) { nudge(1 / 1.3f, 0f, 0f) },
                        CustomAccessibilityAction(names[2]) { nudge(1f, -1f, 0f) }, CustomAccessibilityAction(names[3]) { nudge(1f, 1f, 0f) },
                        CustomAccessibilityAction(names[4]) { nudge(1f, 0f, -1f) }, CustomAccessibilityAction(names[5]) { nudge(1f, 0f, 1f) },
                    )
                }
                .onKeyEvent { e ->
                    if (e.type != KeyEventType.KeyDown) false else when (e.key) {
                        K.DirectionLeft -> nudge(1f, -1f, 0f); K.DirectionRight -> nudge(1f, 1f, 0f)
                        K.DirectionUp -> nudge(1f, 0f, -1f); K.DirectionDown -> nudge(1f, 0f, 1f)
                        K.Plus, K.Equals, K.NumPadAdd -> nudge(1.3f, 0f, 0f); K.Minus, K.NumPadSubtract -> nudge(1 / 1.3f, 0f, 0f)
                        K.Escape -> { PictureView.placing = null; true }
                        else -> false
                    }
                }
                .focusRequester(focus).focusable(),
        ) {
            if (img != null && base != null) ZoomPicture(img, base, zoom, turns = false, onTap = {}, onDoubleTap = { x, y -> zoom.view = PictureMath.doubleTap(zoom.view, x, y, base, zoom.box) })
            else Box(Modifier.fillMaxSize().onSizeChanged { zoom.box = Size(it.width.toFloat(), it.height.toFloat()) })
        }
        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(lx.roles.ground.copy(alpha = 0.88f))
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                .padding(horizontal = lx.u(1.1f), vertical = lx.u(0.6f)),
            verticalArrangement = Arrangement.spacedBy(lx.u(0.5f)),
        ) {
            LxText(stringResource(if (PictureView.busy) R.string.wallpaper_setting else R.string.wallpaper_how), Type.caption, lx.ink2, maxLines = 3)
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(lx.u(0.5f), Alignment.End), verticalArrangement = Arrangement.spacedBy(lx.u(0.4f)),
            ) {
                LxButton(stringResource(R.string.cancel)) { PictureView.placing = null }
                LxButton(stringResource(R.string.wallpaper_set), ButtonKind.Primary, enabled = img != null && !PictureView.busy) { asking = true }
            }
        }
        LxMenu(
            shown = asking, title = stringResource(R.string.wallpaper_where),
            items = listOf(
                MenuItem(stringResource(R.string.wallpaper_home)) { set(PictureOut.Where.Home) },
                MenuItem(stringResource(R.string.wallpaper_lock)) { set(PictureOut.Where.Lock) },
                MenuItem(stringResource(R.string.wallpaper_both)) { set(PictureOut.Where.Both) },
            ),
            onDismiss = { asking = false },
        )
    }
}
