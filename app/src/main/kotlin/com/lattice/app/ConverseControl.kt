package com.lattice.app

import android.Manifest
import android.content.pm.PackageManager
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.lattice.app.lx.Alpha
import com.lattice.app.lx.LxChip
import com.lattice.app.lx.LxStatus
import com.lattice.app.lx.LxText
import com.lattice.app.lx.LxTheme
import com.lattice.app.lx.StatusTone
import com.lattice.app.lx.Type
import com.lattice.app.lx.lxFocusRing
import kotlinx.coroutines.CancellationException

/** A release sooner than this after the press is a slip, not a take. */
private const val MIN_TAKE_MS = 300L

/**
 * Conversation mode in the app: ONE hold-to-talk button and ONE state line.
 * Press = start (hushing a reply that is playing), release = send; a release
 * under 300 ms or a drag off the button cancels. Absent unless the desktop
 * speaks `conv` (the caller checks [Conversation.gate]).
 *
 * Nothing moves: listening is the button's lit fill and the state line's
 * word, a state, not an animation (reduced motion holds trivially).
 * Keyboard / D-pad: Enter, Space or the centre key held = held button.
 * TalkBack: a double-tap toggles (start, then send).
 *
 * Hands-free (desktop cap `conv-hf`): a "Hands-free" switch sits next to the
 * button (persisted, off by default). On, the same button is a tap toggle,
 * Start / End, for the whole conversation (tap, Enter / Space, or a TalkBack
 * double-tap); flipping the switch while one runs ends it.
 */
@Composable
fun ConverseControl(modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val lx = LxTheme.current
    val r = lx.roles
    val taking by ConversationService.active.collectAsState()
    val hfRunning by ConversationService.handsFree.collectAsState()
    val hfAvailable by Conversation.handsFreeAvailable.collectAsState()
    val hfOn by Conversation.handsFree.collectAsState()
    // Hands-free tap toggle only when the desktop speaks it; else push-to-talk, unchanged.
    val tapMode = (hfAvailable && hfOn) || hfRunning
    val state by Conversation.state.collectAsState()
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    var pressedAt by remember { mutableLongStateOf(0L) }

    fun press() {
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            ask.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        pressedAt = SystemClock.uptimeMillis()
        Conversation.talk(ctx)
    }
    fun release(dragOff: Boolean) {
        if (pressedAt == 0L) return
        val short = SystemClock.uptimeMillis() - pressedAt < MIN_TAKE_MS
        pressedAt = 0L
        Conversation.release(ctx, cancel = dragOff || short)
    }
    /** Hands-free: Start or End. */
    fun tap() {
        pressedAt = 0L
        if (ConversationService.active.value) { Conversation.toggle(ctx); return }
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            ask.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        Conversation.talk(ctx)
    }
    val onPress by rememberUpdatedState(::press)
    val onRelease by rememberUpdatedState(::release)
    val onTap by rememberUpdatedState(::tap)

    val stateText = convStateText(ctx, state)
    val tone = when (state) {
        is ConvProtocol.State.Error -> StatusTone.Error
        ConvProtocol.State.Idle -> StatusTone.Info
        else -> StatusTone.Ok
    }
    val label = when {
        !tapMode -> stringResource(R.string.conv_hold_to_talk)
        taking -> stringResource(R.string.conv_hf_end)
        else -> stringResource(R.string.conv_hf_start)
    }
    val a11y = when {
        !tapMode -> stringResource(R.string.conv_button_a11y)
        taking -> stringResource(R.string.conv_hf_button_a11y_end)
        else -> stringResource(R.string.conv_hf_button_a11y_start)
    }
    val hfLabel = stringResource(R.string.conv_hands_free)
    val hfState = stringResource(if (hfOn) R.string.on else R.string.off)
    val lit = taking
    val fill = if (lit) r.accent.copy(alpha = Alpha.chipHot) else r.ink.copy(alpha = Alpha.keycapFill)
    val border = if (lit) r.accent.copy(alpha = 0.8f) else r.ink.copy(alpha = Alpha.keycapBorder)
    val fg = if (lit) r.accent else r.ink

    Row(
        modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(lx.u(0.6f)),
    ) {
        Row(
            Modifier
                .heightIn(min = lx.tap)
                .clip(CircleShape)
                .background(fill)
                .border(lx.hairline, border, CircleShape)
                .pointerInput(tapMode) {
                    if (tapMode) { detectTapGestures(onTap = { onTap() }); return@pointerInput }
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        down.consume()
                        onPress()
                        var off = false
                        try {
                            while (true) {
                                val ev = awaitPointerEvent()
                                val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                                if (!ch.pressed) { ch.consume(); break }
                                val p = ch.position
                                if (p.x < 0f || p.y < 0f || p.x > size.width || p.y > size.height) { off = true; break }
                            }
                        } catch (e: CancellationException) {
                            onRelease(true)
                            throw e
                        }
                        onRelease(off)
                    }
                }
                .onKeyEvent { e ->
                    val isTalkKey = e.key == Key.Enter || e.key == Key.NumPadEnter || e.key == Key.DirectionCenter || e.key == Key.Spacebar
                    if (!isTalkKey) return@onKeyEvent false
                    if (tapMode) return@onKeyEvent when (e.type) {
                        KeyEventType.KeyDown -> true
                        KeyEventType.KeyUp -> { onTap(); true }
                        else -> false
                    }
                    when (e.type) {
                        KeyEventType.KeyDown -> { if (e.nativeKeyEvent.repeatCount == 0 && pressedAt == 0L) onPress(); true }
                        KeyEventType.KeyUp -> { onRelease(false); true }
                        else -> false
                    }
                }
                .lxFocusRing(true)
                .semantics(mergeDescendants = true) {
                    contentDescription = a11y
                    stateDescription = stateText
                    role = Role.Button
                    onClick {
                        // TalkBack double-tap: a toggle, since a screen-reader user cannot "hold".
                        if (tapMode) onTap()
                        else if (ConversationService.active.value) Conversation.release(ctx, cancel = false)
                        else { pressedAt = 0L; Conversation.talk(ctx) }
                        true
                    }
                }
                .padding(horizontal = lx.u(0.7f)),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(lx.u(0.4f)),
        ) {
            Icon(Icons.Filled.Mic, null, Modifier.size(lx.u(1.3f)), tint = fg)
            LxText(label, Type.label.copy(tracking = 1.sp, weight = if (lit) FontWeight.Medium else FontWeight.Normal), fg, maxLines = 1)
        }
        if (hfAvailable) {
            LxChip(label = hfLabel, on = hfOn, role = Role.Switch, state = hfState) {
                Conversation.setHandsFree(ctx, !hfOn)
            }
        }
        Box(Modifier.weight(1f)) { LxStatus(stateText, tone) }
    }
}
