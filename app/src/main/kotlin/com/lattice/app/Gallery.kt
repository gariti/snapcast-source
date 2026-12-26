package com.lattice.app

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import com.lattice.app.SessProtocol.Key
import com.lattice.app.lx.CountOverlay
import com.lattice.app.lx.LxIconButton
import com.lattice.app.lx.LxText
import com.lattice.app.lx.LxTheme
import com.lattice.app.lx.Type
import com.lattice.app.lx.symbol

/** Whose gallery is open, if any: the pictures you chose in that session. */
object Gallery {
    var open by mutableStateOf<Key?>(null)
}

/** The gallery over everything, under the full-screen picture a tap in it opens. */
@Composable
fun GalleryLayer() {
    val lx = LxTheme.current
    val open = Gallery.open
    var last by remember { mutableStateOf(open) }
    if (open != null && open != last) last = open
    CountOverlay(open != null)
    AnimatedVisibility(open != null, enter = fadeIn(tween(lx.fast)), exit = fadeOut(tween(lx.fast))) { last?.let { GalleryPage(it) } }
    BackHandler(enabled = open != null) { Gallery.open = null }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun GalleryPage(key: Key) {
    val lx = LxTheme.current
    val store = Link.sessions
    val t by remember(key) { store.transcript(key) }.collectAsState()
    val linked by store.connected.collectAsState()
    val pics = remember(t.items) { Convo.chosen(t.items) }
    // The phone holds the newest messages; what was chosen before them is fetched.
    LaunchedEffect(t.hasMore, t.loading, linked) { if (t.hasMore && !t.loading && linked) store.loadMore(key) }
    val focus = LocalFocusManager.current
    LaunchedEffect(Unit) { focus.clearFocus() }
    val pane = stringResource(R.string.gallery)
    Column(
        Modifier.fillMaxSize().background(lx.roles.ground).pointerInput(Unit) {}
            .windowInsetsPadding(WindowInsets.safeDrawing).semantics { paneTitle = pane },
    ) {
        Row(Modifier.fillMaxWidth().padding(start = lx.u(1.1f), end = lx.u(0.6f), top = lx.u(0.3f), bottom = lx.u(0.3f)), verticalAlignment = Alignment.CenterVertically) {
            LxText(pane, Type.heading, maxLines = 1, modifier = Modifier.weight(1f))
            LxIconButton(symbol("close")!!, stringResource(R.string.close)) { Gallery.open = null }
        }
        if (t.hasMore) LxText(stringResource(R.string.gallery_older), Type.caption, lx.ink2, modifier = Modifier.padding(horizontal = lx.u(1.1f)))
        else if (pics.isEmpty()) LxText(stringResource(R.string.gallery_none), Type.body, lx.ink2, modifier = Modifier.padding(lx.u(1.1f)))
        LazyVerticalGrid(
            GridCells.Adaptive(lx.u(9f)), Modifier.fillMaxSize().padding(horizontal = lx.u(1.1f)),
            horizontalArrangement = Arrangement.spacedBy(lx.u(0.6f)), verticalArrangement = Arrangement.spacedBy(lx.u(0.6f)),
        ) {
            items(pics, key = { it.key }) { p ->
                val (bmp, failed) = rememberPreview(key, p)
                val round = RoundedCornerShape(lx.radiusRow)
                val name = p.caption.ifBlank { stringResource(R.string.picture) }
                Column(
                    Modifier.combinedClickable(
                        role = Role.Image, onClickLabel = stringResource(R.string.open_full_screen),
                        onLongClickLabel = stringResource(R.string.picture_hold), onLongClick = { PictureHold.held = key to p },
                    ) { PictureView.show(key, null, p, chosen = true) }
                        .semantics(mergeDescendants = true) { contentDescription = name },
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(
                        Modifier.fillMaxWidth().aspectRatio(4f / 3f).clip(round).background(lx.ink(0.08f)).border(lx.hairline, lx.ink(0.16f), round),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (bmp != null) Image(bmp, null, contentScale = ContentScale.Fit, modifier = Modifier.matchParentSize())
                        else LxText(stringResource(if (failed) R.string.pick_not_here else R.string.loading), Type.caption, lx.ink2)
                    }
                    LxText(name, Type.caption, lx.ink2, maxLines = 1)
                }
            }
        }
    }
}
