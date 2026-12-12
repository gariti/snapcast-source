package com.lattice.app

import android.view.HapticFeedbackConstants
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.lattice.app.lx.Lx
import com.lattice.app.lx.LxText
import com.lattice.app.lx.LxTheme
import com.lattice.app.lx.Type
import kotlin.math.hypot
import kotlin.math.roundToInt

/** The colour of a page's dot: the state, as the desk colours it. Desk and list are plain ink. */
fun dialColor(lx: Lx, state: String): Color = when (state) {
    "needs-you" -> lx.roles.caution
    "writing", "starting" -> lx.roles.accent
    "ready" -> lx.roles.ok
    "" -> lx.ink2
    else -> lx.ink3
}

/**
 * The session dial (frames B1, B2). At rest: one dot per page on the rim of
 * the edge used last, the current one larger. Both edges are live: a thumb
 * down in the outer 32 dp of either edge, inside the band (a knob in
 * Settings, exempt from the system back gesture), rolls the dial out (hub
 * just off-screen, radius ≈ 200 dp). Dragging along the curve turns it a
 * detent at a time with a tick; the page under the pointer is named beside
 * it and previews dimmed behind. Lift = go there; sliding back off the edge
 * or Back = cancel; a quick flick = one detent. No wrap, no bounce.
 */
@Composable
fun SessionDial(
    app: AppState,
    n: Int,
    index: Int,
    titles: List<String>,
    states: List<String>,
    onOut: (Boolean) -> Unit,
    onPreview: (Int?) -> Unit,
    onGo: (Int) -> Unit,
    cancel: Int = 0,
) {
    val lx = LxTheme.current
    val ctx = LocalContext.current
    val view = LocalView.current
    val density = LocalDensity.current
    val dp = density.density

    var out by remember { mutableStateOf(false) }
    var rightEdge by remember { mutableStateOf(app.dialRight) }
    var turn by remember { mutableDoubleStateOf(index.toDouble()) }
    var hubY by remember { mutableFloatStateOf(0f) }
    val curIndex by rememberUpdatedState(index)
    val curN by rememberUpdatedState(n)
    // The gesture coroutine below outlives this composition (keyed on the edge and
    // the screen size only), so it must reach the CURRENT callbacks: [onGo] closes
    // over the stage's page list, and a stale one resolved a detent against the
    // sessions that existed when the dial was first drawn (a newer session's
    // detent landed on an old page, 2026-12-12).
    val curOnGo by rememberUpdatedState(onGo)
    val curOnOut by rememberUpdatedState(onOut)
    val curOnPreview by rememberUpdatedState(onPreview)
    val cur = DialMath.detent(turn, n)

    fun close(goTo: Int?) {
        out = false
        curOnOut(false)
        curOnPreview(null)
        if (goTo != null && goTo != curIndex) curOnGo(goTo)
    }
    // Back closes the dial through the stage's one Back chain ([BackNav]): it bumps [cancel].
    LaunchedEffect(cancel) { if (cancel > 0 && out) close(null) }

    fun word(i: Int): String {
        val st = states.getOrNull(i).orEmpty()
        return if (st.isEmpty()) "" else SessionLogic.stateWord(st)
    }
    val spoken = ctx.getString(R.string.dial_state, index + 1, n, titles.getOrElse(index) { "" }, word(index)).trimEnd(',', ' ')

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wPx = constraints.maxWidth.toFloat()
        val hPx = constraints.maxHeight.toFloat()
        val bandPx = app.dialBandDp.coerceIn(120, 200) * dp
        val (bandTop, _) = DialMath.band(hPx, bandPx, app.dialPosition.coerceIn(30, 70) / 100f)
        val zone = 32.dp
        val radius = 200f * dp
        val hubOut = 24f * dp
        val stepArc = radius * DialMath.STEP_RAD

        // ── the rim at rest ────────────────────────────────────────────────
        val restAlpha by animateFloatAsState(if (out) 0f else 1f, tween(lx.fast), label = "rim")
        Column(
            Modifier
                .align(if (rightEdge) Alignment.TopEnd else Alignment.TopStart)
                .offset { IntOffset(0, (bandTop + bandPx / 2f).roundToInt()) }
                .offset(y = -(((n * 14) / 2).dp))
                .padding(horizontal = 5.dp)
                .alpha(restAlpha)
                .semantics {
                    contentDescription = ctx.getString(R.string.dial_name)
                    stateDescription = spoken
                    progressBarRangeInfo = ProgressBarRangeInfo(index.toFloat(), 0f..(n - 1).coerceAtLeast(1).toFloat(), (n - 2).coerceAtLeast(0))
                    setProgress { v -> val t = v.roundToInt().coerceIn(0, n - 1); if (t != index) onGo(t); true }
                },
            verticalArrangement = Arrangement.spacedBy(6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            for (i in 0 until n) {
                val big = i == index
                Box(
                    Modifier.size(if (big) 9.dp else 6.dp).clip(CircleShape)
                        .background(dialColor(lx, states.getOrElse(i) { "" }).copy(alpha = if (big) 1f else 0.7f)),
                )
            }
        }

        // ── the two touch zones ───────────────────────────────────────────
        for (right in listOf(false, true)) {
            var origin by remember { mutableStateOf(Offset.Zero) }
            Box(
                Modifier
                    .align(if (right) Alignment.TopEnd else Alignment.TopStart)
                    .offset { IntOffset(0, bandTop.roundToInt()) }
                    .width(zone)
                    .fillMaxHeight(bandPx / hPx)
                    .systemGestureExclusion()
                    .onGloballyPositioned { origin = it.positionInRoot() }
                    .pointerInput(right, wPx, hPx) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            down.consume()
                            val t0 = down.uptimeMillis
                            val p0 = origin + down.position
                            val in0 = DialMath.inward(p0.x, wPx, right)
                            var maxIn = in0
                            rightEdge = right
                            hubY = p0.y
                            turn = curIndex.toDouble()
                            val start = curIndex
                            var prevA = DialMath.angle(in0, p0.y, hubOut, hubY)
                            var last = start
                            out = true
                            curOnOut(true)
                            if (right != app.dialRight) {
                                app.dialRight = right
                                app.onDialChange(app.dialBandDp, app.dialPosition, right)
                            }
                            var p = p0
                            var tLast = t0
                            var ended = false
                            while (!ended) {
                                val ev = awaitPointerEvent()
                                val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                                if (!out) { ch.consume(); if (!ch.pressed) break else continue }
                                p = origin + ch.position
                                tLast = ch.uptimeMillis
                                val x = DialMath.inward(p.x, wPx, right)
                                maxIn = maxOf(maxIn, x)
                                val a = DialMath.angle(x, p.y, hubOut, hubY)
                                val dist = hypot((x + hubOut).toDouble(), (p.y - hubY).toDouble())
                                turn = DialMath.clamp(DialMath.advance(turn, prevA, a, dist, stepArc.toDouble()), curN)
                                prevA = a
                                val d = DialMath.detent(turn, curN)
                                if (d != last) {
                                    last = d
                                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                    curOnPreview(if (d == start) null else d)
                                }
                                if (ch.positionChange() != Offset.Zero) ch.consume()
                                if (!ch.pressed) ended = true
                            }
                            if (!out) return@awaitEachGesture
                            val rel = DialMath.release(
                                start, turn, curN, tLast - t0,
                                DialMath.inward(p.x, wPx, right) - in0, p.y - p0.y,
                                DialMath.inward(p.x, wPx, right), maxIn, dp, right,
                            )
                            close((rel as? DialMath.Release.Go)?.detent)
                        }
                    },
            )
        }

        // ── the dial, rolled out ──────────────────────────────────────────
        // A scrim over the page, a solid backing over the disc and the label
        // area inside it, and every detent within ±3 of the pointer named
        // beside its dot (frame B2). Labels stay 16 dp inside the screen.
        AnimatedVisibility(out, enter = fadeIn(tween(lx.fast)), exit = fadeOut(tween(lx.fast))) {
            val roll by animateFloatAsState(if (out && !lx.reduceMotion) 1f else if (lx.reduceMotion) 1f else 0f, tween(lx.fast), label = "roll")
            val rr = radius * (0.6f + 0.4f * roll)
            val hx = if (rightEdge) wPx + hubOut else -hubOut
            // Drawn for the eye; TalkBack reads the rim's slider.
            Box(Modifier.fillMaxSize().clearAndSetSemantics { }) {
                Canvas(Modifier.fillMaxSize()) {
                    val hub = Offset(hx, hubY)
                    drawRect(lx.roles.ground.copy(alpha = DialLook.SCRIM_ALPHA))
                    // Far enough to hold every label (±3 detents run the width of the screen).
                    val labelsY = rr * kotlin.math.sin(DialLook.LABEL_SPAN * DialMath.STEP_RAD).toFloat() + 40f * dp
                    val reach = maxOf(rr + DialLook.BACKING_REACH_DP * dp, hypot((wPx + hubOut).toDouble(), labelsY.toDouble()).toFloat())
                    drawCircle(lx.roles.ground.copy(alpha = DialLook.BACKING_ALPHA), reach, hub)
                    drawCircle(lx.ink(0.22f), rr, hub, style = Stroke(1f * dp))
                    // The pointer line.
                    val ex = if (rightEdge) wPx - (rr - hubOut) else rr - hubOut
                    drawLine(lx.accent(0.5f), Offset(if (rightEdge) wPx else 0f, hubY), Offset(ex, hubY), 1f * dp)
                    for (i in 0 until n) {
                        if (!DialMath.visible(i, turn)) continue
                        val (ox, oy) = DialMath.position(i, turn, rr.toDouble())
                        val c = Offset(if (rightEdge) hx - ox.toFloat() else hx + ox.toFloat(), hubY + oy.toFloat())
                        val here = i == cur
                        drawCircle(dialColor(lx, states.getOrElse(i) { "" }), (if (here) 9f else 5f) * dp, c)
                        if (i == index && !here) drawCircle(lx.ink(0.6f), 8f * dp, c, style = Stroke(1f * dp))
                    }
                }
                val margin = DialLook.MARGIN_DP * dp
                val gap = DialLook.GAP_DP * dp
                val align = if (rightEdge) TextAlign.End else TextAlign.Start
                for (i in DialLook.labelled(cur, n)) {
                    if (!DialMath.visible(i, turn)) continue
                    val (ox, oy) = DialMath.position(i, turn, rr.toDouble())
                    // The dot's distance from its edge, and the label's near end beyond it.
                    val near = (ox.toFloat() - hubOut) + gap
                    val cy = hubY + oy.toFloat()
                    val st = states.getOrElse(i) { "" }
                    DialLabel(rightEdge, near, cy, wPx, hPx, margin) {
                        if (i == cur) {
                            Column(horizontalAlignment = if (rightEdge) Alignment.End else Alignment.Start) {
                                LxText(titles.getOrElse(i) { "" }, Type.heading, lx.roles.ink, maxLines = 1, align = align)
                                val w = word(i)
                                val where = ctx.getString(R.string.dial_n_of, i + 1, n)
                                LxText(if (w.isEmpty()) where else "$w · $where", Type.caption, dialLabelColor(lx, st, null), maxLines = 1, align = align)
                            }
                        } else {
                            LxText(
                                titles.getOrElse(i) { "" }, Type.caption.copy(weight = FontWeight.Medium),
                                dialLabelColor(lx, st, i - cur), maxLines = 1, align = align,
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * The colour of a dial label: a neighbour [d] detents off is its state's
 * role (else the full ink) at the falloff; the current one's caption
 * ([d] = null) is its state's role, else the ink at the secondary level.
 * The same choices as [DialLook], which the contrast test checks.
 */
private fun dialLabelColor(lx: Lx, state: String, d: Int?): Color {
    val role = when (DialLook.stateRole(state)) {
        "caution" -> lx.roles.caution
        "accent" -> lx.roles.accent
        "ok" -> lx.roles.ok
        else -> null
    }
    return when {
        d != null -> (role ?: lx.roles.ink).copy(alpha = DialLook.labelAlpha(d))
        else -> role ?: lx.ink2
    }
}

/**
 * One label beside a dot: its near end [near] px in from the dial's edge,
 * centred on [cy]; it may run at most to the far side's [margin] and is
 * kept [margin] inside the top and bottom too.
 */
@Composable
private fun DialLabel(rightEdge: Boolean, near: Float, cy: Float, wPx: Float, hPx: Float, margin: Float, content: @Composable () -> Unit) {
    val maxW = (wPx - margin - near).roundToInt().coerceAtLeast(0)
    Box(
        Modifier.fillMaxSize().layout { m, c ->
            val p = m.measure(Constraints(0, maxW, 0, c.maxHeight))
            layout(c.maxWidth, c.maxHeight) {
                val x = if (rightEdge) (wPx - near - p.width).roundToInt() else near.roundToInt()
                val y = (cy - p.height / 2f).coerceIn(margin, (hPx - margin - p.height).coerceAtLeast(margin)).roundToInt()
                p.place(x, y)
            }
        },
    ) { content() }
}
