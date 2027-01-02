package com.lattice.app.lx

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AddPhotoAlternate
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.Keyboard
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Wallpaper
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.TextFields
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.animation.animateColorAsState

/*
 * The pieces the session UI adds to the kit: round icon buttons, door rows
 * (a title and a line saying what will happen), a section label, a menu of
 * verbs and the red ask. All flat: no shadow, no glow.
 */

/** A Material Symbols (outlined) picture by its name, for [com.lattice.app.SessionLogic.Btn.icon]. */
fun symbol(name: String?): ImageVector? = when (name) {
    "mic" -> Icons.Outlined.Mic
    "arrow_upward" -> Icons.Outlined.ArrowUpward
    "stop" -> Icons.Outlined.Stop
    "graphic_eq" -> Icons.Outlined.GraphicEq
    "add_photo_alternate" -> Icons.Outlined.AddPhotoAlternate
    "attach_file" -> Icons.Outlined.AttachFile
    "add" -> Icons.Outlined.Add
    "keyboard" -> Icons.Outlined.Keyboard
    "text_fields" -> Icons.Outlined.TextFields
    "volume_up" -> Icons.AutoMirrored.Outlined.VolumeUp
    "link" -> Icons.Outlined.Link
    "settings" -> Icons.Outlined.Settings
    "check" -> Icons.Outlined.Check
    "schedule" -> Icons.Outlined.Schedule
    "close" -> Icons.Outlined.Close
    "download" -> Icons.Outlined.Download
    "share" -> Icons.Outlined.Share
    "wallpaper" -> Icons.Outlined.Wallpaper
    "chevron_right" -> Icons.AutoMirrored.Outlined.KeyboardArrowRight
    "expand_more" -> Icons.Outlined.KeyboardArrowDown
    "arrow_downward" -> Icons.Outlined.ArrowDownward
    else -> null
}

/**
 * A round icon button, 54 dp: a picture with a common meaning. [primary] =
 * the lower-right one: an accent TINT at rest, SOLID accent only while [live].
 * [description] is its spoken name and its long-press tooltip. [modifier]
 * may carry a press gesture of its own (hold-to-dictate); then [onClick] is
 * what TalkBack's double-tap does.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LxIconButton(
    icon: ImageVector,
    description: String,
    primary: Boolean = false,
    live: Boolean = false,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
    gesture: Modifier? = null,
    onClick: () -> Unit,
) {
    val lx = LxTheme.current
    val r = lx.roles
    val fill by animateColorAsState(
        when { live -> r.accent; primary -> r.accent.copy(alpha = 0.22f); else -> r.ink.copy(alpha = 0.12f) },
        tween(lx.instant), label = "icFill",
    )
    val border = when { live -> r.accent; primary -> r.accent.copy(alpha = 0.55f); else -> r.ink.copy(alpha = 0.24f) }
    val fg = if (live) r.onAccent else r.ink
    TooltipBox(
        positionProvider = TooltipDefaults.rememberPlainTooltipPositionProvider(),
        tooltip = { PlainTooltip { LxText(description, Type.caption, lx.roles.ground) } },
        state = rememberTooltipState(),
    ) {
        Box(
            modifier
                .size(lx.u(3.6f))
                .clip(CircleShape)
                .background(fill)
                .border(lx.hairline, border, CircleShape)
                .then(gesture ?: Modifier.clickable(enabled = enabled, role = Role.Button, onClickLabel = description, onClick = onClick))
                .lxFocusRing(true)
                .semantics { contentDescription = description },
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, null, Modifier.size(lx.u(1.6f)), tint = fg.copy(alpha = if (enabled) 1f else Alpha.pending))
        }
    }
}

/** The section label of a bare card: small caps in the accent, a rule under it. */
@Composable
fun LxSect(label: String, dim: Boolean = false, modifier: Modifier = Modifier) {
    val lx = LxTheme.current
    val c = if (dim) lx.ink(0.5f) else lx.roles.accent
    Column(modifier.fillMaxWidth().padding(top = lx.u(0.4f)).semantics { heading() }) {
        LxText(label, Type.label, c, maxLines = 1)
        Spacer(Modifier.height(lx.u(0.33f)))
        Box(Modifier.fillMaxWidth().height(lx.hairline).background(c.copy(alpha = if (dim) 0.3f else 0.45f)))
        Spacer(Modifier.height(lx.u(0.15f)))
    }
}

/**
 * A row in a bare card: a title, an optional line under it, and a word on
 * the right (a state, "open here", "›"). [current] inverts it (the accent
 * fill, its text in onAccent). The caption is part of what TalkBack says.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun LxDoorRow(
    title: String,
    caption: String? = null,
    trailing: String? = null,
    trailingColor: Color? = null,
    icon: ImageVector? = null,
    /** What [icon] says, read after the title (a row's icon that carries a fact, not decoration). */
    iconLabel: String? = null,
    current: Boolean = false,
    dim: Boolean = false,
    enabled: Boolean = true,
    longClickLabel: String? = null,
    onLongClick: (() -> Unit)? = null,
    onClick: (() -> Unit)? = null,
) {
    val lx = LxTheme.current
    val r = lx.roles
    val fg = if (current) r.onAccent else r.ink
    val bg by animateColorAsState(if (current) r.accent else Color.Transparent, tween(lx.fast), label = "rowBg")
    val spoken = listOfNotNull(title, iconLabel, trailing?.takeIf { it != "›" && it != "▸" }, caption).joinToString(", ")
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = lx.rowHeight)
            .clip(RoundedCornerShape(lx.radiusRow))
            .background(bg)
            .then(
                if (onClick != null || onLongClick != null) Modifier.combinedClickable(
                    enabled = enabled, role = Role.Button, onLongClickLabel = longClickLabel,
                    onLongClick = onLongClick, onClick = { onClick?.invoke() },
                ) else Modifier
            )
            .lxFocusRing(onClick != null)
            .semantics(mergeDescendants = true) { contentDescription = spoken }
            .padding(horizontal = lx.u(0.6f), vertical = lx.u(0.5f)),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(lx.u(0.7f)),
    ) {
        val a = if (dim) 0.5f else 1f
        if (icon != null) Icon(icon, null, Modifier.size(lx.u(1.5f)), tint = (if (current) fg else lx.ink2).copy(alpha = a))
        Column(Modifier.weight(1f)) {
            LxText(title, Type.body.copy(weight = FontWeight.Medium), fg.copy(alpha = a), maxLines = 1)
            if (caption != null) LxText(caption, Type.caption, (if (current) fg else lx.ink3).copy(alpha = a), maxLines = 2)
        }
        if (trailing != null) LxText(
            trailing, Type.caption.copy(weight = FontWeight.Medium),
            (if (current) fg else trailingColor ?: lx.ink3).copy(alpha = a), maxLines = 1,
        )
    }
}

/**
 * How many menus and asks are up. The stage's Back chain ([com.lattice.app.BackNav])
 * stands aside while any is, so their own Back handler closes them first.
 */
object LxOverlays {
    var open by mutableIntStateOf(0)
}

/** Counts this overlay in [LxOverlays] while [shown]. */
@Composable
internal fun CountOverlay(shown: Boolean) {
    DisposableEffect(shown) {
        if (shown) LxOverlays.open++
        onDispose { if (shown) LxOverlays.open-- }
    }
}

/** One verb in an [LxMenu]: [danger] verbs are drawn in the warn text (their ask is the red one). */
data class MenuItem(val label: String, val caption: String? = null, val danger: Boolean = false, val enabled: Boolean = true, val run: () -> Unit)

/**
 * A menu of verbs rising from the bottom over a scrim: a title and its rows.
 * Tap the scrim or Back to close. Show and hide both animate.
 */
@Composable
fun LxMenu(shown: Boolean, title: String, items: List<MenuItem>, onDismiss: () -> Unit) {
    val lx = LxTheme.current
    BackHandler(enabled = shown, onBack = onDismiss)
    CountOverlay(shown)
    LxOverlay(shown, onDismiss) {
        Column(
            Modifier.fillMaxWidth().semantics { paneTitle = title },
        ) {
            LxText(title, Type.heading, maxLines = 2, modifier = Modifier.padding(horizontal = lx.u(0.6f), vertical = lx.u(0.4f)))
            for (it in items) {
                LxDoorRow(
                    title = it.label, caption = it.caption, enabled = it.enabled,
                    trailingColor = if (it.danger) lx.warnText else null,
                    trailing = if (it.danger) "!" else null,
                ) { onDismiss(); it.run() }
            }
        }
    }
}

/**
 * The red ask (C3): a question, what it means, the safe answer on the left
 * and the ONE red answer lower right. Back or the scrim = the safe answer.
 * [danger] = false is the plain ask: no red, the confirming answer is the
 * accent Primary lower right, the same safe answer on its left.
 */
@Composable
fun LxAsk(
    shown: Boolean, title: String, body: String, keep: String, confirm: String,
    onKeep: () -> Unit, onConfirm: () -> Unit, danger: Boolean = true,
    /**
     * A second, destructive answer, between Keep and the confirming button
     * (the pair ask: Keep · Replace · Add). It is the one red on the ask, so
     * [danger] must be false when it is given.
     */
    alt: String? = null, onAlt: () -> Unit = {},
) {
    val lx = LxTheme.current
    BackHandler(enabled = shown, onBack = onKeep)
    CountOverlay(shown)
    LxOverlay(shown, onKeep, rim = if (danger || alt != null) lx.roles.confirm else null) {
        Column(Modifier.fillMaxWidth().semantics { paneTitle = title }) {
            LxText(title, Type.heading, maxLines = 3)
            Spacer(Modifier.height(lx.u(0.4f)))
            LxText(body, Type.body, lx.ink(0.75f))
            Spacer(Modifier.height(lx.u(1f)))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(lx.u(0.6f), Alignment.End)) {
                LxButton(keep, onClick = onKeep)
                if (alt != null) LxButton(alt, ButtonKind.Danger, onClick = onAlt)
                if (danger) LxButton(confirm, ButtonKind.Danger, armed = true, onClick = onConfirm)
                else LxButton(confirm, ButtonKind.Primary, onClick = onConfirm)
            }
        }
    }
}

/** A panel over a scrim, anchored to the bottom, above the navigation bar. */
@Composable
fun LxOverlay(shown: Boolean, onDismiss: () -> Unit, rim: Color? = null, content: @Composable () -> Unit) {
    val lx = LxTheme.current
    val r = lx.roles
    val fade = tween<Float>(lx.fast)
    AnimatedVisibility(shown, enter = fadeIn(fade), exit = fadeOut(fade)) {
        Box(
            Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.7f))
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onDismiss),
        )
    }
    AnimatedVisibility(
        shown,
        enter = if (lx.reduceMotion) fadeIn(fade) else slideInVertically(tween(lx.fast)) { it / 4 } + fadeIn(fade),
        exit = if (lx.reduceMotion) fadeOut(fade) else slideOutVertically(tween(lx.fast)) { it / 4 } + fadeOut(fade),
    ) {
        Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.navigationBars), contentAlignment = Alignment.BottomCenter) {
            Box(
                Modifier.padding(lx.u(0.95f)).fillMaxWidth()
                    .clip(RoundedCornerShape(lx.unit))
                    .background(androidx.compose.ui.graphics.lerp(r.ground, r.ink, 0.06f))
                    .border(lx.hairline, rim ?: r.ink.copy(alpha = 0.2f), RoundedCornerShape(lx.unit))
                    // Taps inside never reach the scrim.
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
                    .padding(lx.u(1.1f)),
            ) { content() }
        }
    }
}

/** A row of buttons, right-aligned: lower left holds nothing. */
@Composable
fun LxBtns(modifier: Modifier = Modifier, lead: (@Composable RowScope.() -> Unit)? = null, content: @Composable RowScope.() -> Unit) {
    val lx = LxTheme.current
    Row(
        modifier.fillMaxWidth().padding(top = lx.u(0.6f)),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(lx.u(0.55f)),
    ) {
        if (lead != null) lead()
        Spacer(Modifier.weight(1f))
        content()
    }
}

private val Int.dpZero get() = androidx.compose.ui.unit.Dp(0f)
