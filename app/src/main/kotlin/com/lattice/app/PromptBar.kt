package com.lattice.app

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.VisualTransformation
import androidx.core.content.ContextCompat
import com.lattice.app.SessionLogic.Btn
import com.lattice.app.lx.LxIconButton
import com.lattice.app.lx.LxText
import com.lattice.app.lx.LxTheme
import com.lattice.app.lx.Type
import com.lattice.app.lx.symbol

/**
 * Dictation into a field: the phone's mic streams to the desk's speech
 * daemon with `to:"sess"`, and the text that comes back is appended to the
 * field ([onText]); nothing is typed on the desk. [live] = the mic is open.
 */
class Dictation(private val ctx: android.content.Context) {
    var mine by mutableStateOf(false)
    var latched by mutableStateOf(false)
    var failure by mutableStateOf<String?>(null)
    var askPermission: () -> Unit = {}

    fun granted() = ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    fun start() {
        if (!granted()) { askPermission(); return }
        failure = null
        mine = true
        DictationService.startForSession(ctx)
    }

    fun stop() {
        latched = false
        DictationService.stop(ctx)
    }
}

@Composable
fun rememberDictation(onText: (String) -> Unit): Dictation {
    val ctx = LocalContext.current
    val d = remember { Dictation(ctx) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> if (ok) d.start() }
    d.askPermission = { ask.launch(Manifest.permission.RECORD_AUDIO) }
    val state by Link.dict.collectAsState()
    val add by rememberUpdatedState(onText)
    LaunchedEffect(state, d.mine) {
        if (!d.mine) return@LaunchedEffect
        when (val s = state) {
            is Link.DictState.Done -> { if (s.text.isNotBlank()) add(s.text.trim()); d.mine = false; Link.clearDict() }
            is Link.DictState.Failed -> { d.failure = s.reason; d.mine = false; Link.clearDict() }
            else -> {}
        }
    }
    return d
}

/** A press on the Dictate button: hold = talk while held; a tap latches it on until the next tap. */
fun Modifier.dictateGesture(d: Dictation, enabled: Boolean): Modifier = if (!enabled) this else pointerInput(d) {
    awaitEachGesture {
        awaitFirstDown()
        val wasOn = DictationService.active.value
        if (wasOn) { waitForUpOrCancellation(); d.stop(); return@awaitEachGesture }
        val t0 = System.currentTimeMillis()
        d.start()
        waitForUpOrCancellation()
        if (System.currentTimeMillis() - t0 < 350) d.latched = true else d.stop()
    }
}

/**
 * The boxed prompt field: rounded, multi-line, growing to five lines, with an
 * optional picture button at its left end.
 */
@Composable
fun PromptField(
    value: String,
    onValue: (String) -> Unit,
    placeholder: String,
    enabled: Boolean = true,
    leading: (@Composable () -> Unit)? = null,
    modifier: Modifier = Modifier,
    focus: FocusRequester? = null,
    /** Colours what is typed (the todo field's todo.txt tokens). */
    visualTransformation: VisualTransformation = VisualTransformation.None,
    /** Set = the keyboard's Enter does this instead of starting a new line (the todo field adds). */
    onEnter: (() -> Unit)? = null,
) {
    val lx = LxTheme.current
    val r = lx.roles
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(lx.radiusPane)
    Row(
        modifier.fillMaxWidth().heightIn(min = lx.tap)
            .clip(shape)
            .background(lx.ink(if (focused) 0.08f else 0.05f))
            .border(lx.hairline, if (focused) r.accent.copy(alpha = 0.7f) else lx.ink(0.22f), shape)
            .padding(start = if (leading != null) lx.u(0.2f) else lx.u(0.8f), end = lx.u(0.8f)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        leading?.invoke()
        BasicTextField(
            value = value,
            onValueChange = { v ->
                if (onEnter != null && v.contains('\n')) { onValue(v.replace("\n", "")); onEnter() } else onValue(v)
            },
            visualTransformation = visualTransformation,
            enabled = enabled,
            maxLines = 5,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            textStyle = TextStyle(color = r.ink, fontFamily = lx.face, fontSize = lx.sp(Type.body), lineHeight = lx.sp(Type.body) * 1.35f),
            cursorBrush = SolidColor(r.accent),
            modifier = Modifier.weight(1f).padding(vertical = lx.u(0.6f))
                .then(if (focus != null) Modifier.focusRequester(focus) else Modifier)
                .onFocusChanged { focused = it.isFocused }
                .semantics { contentDescription = placeholder },
            decorationBox = { inner ->
                Box {
                    if (value.isEmpty()) LxText(placeholder, Type.body, lx.ink(0.5f), maxLines = 1)
                    inner()
                }
            },
        )
    }
}

/**
 * One bottom-band button as [SessionLogic] chose it: a round icon with its
 * spoken name, or — when voice is off on the desk — the words saying so.
 */
@Composable
fun BandButton(btn: Btn, primary: Boolean, live: Boolean, enabled: Boolean = true, gesture: Modifier? = null, onClick: () -> Unit) {
    val lx = LxTheme.current
    val icon = symbol(btn.icon)
    if (icon == null) {
        LxText(btn.description, Type.caption, lx.ink3, maxLines = 2, modifier = Modifier.padding(horizontal = lx.u(0.3f)))
        return
    }
    LxIconButton(icon, btn.description, primary = primary, live = live, enabled = enabled, gesture = gesture, onClick = onClick)
}

/** The bottom band: [caption] lower left (words only: "hearing you"), then the buttons, the confirming one rightmost. */
@Composable
fun BandRow(caption: String?, content: @Composable () -> Unit) {
    val lx = LxTheme.current
    Row(
        Modifier.fillMaxWidth().padding(top = lx.u(0.55f)),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(lx.u(0.55f)),
    ) {
        Box(Modifier.weight(1f)) { if (caption != null) LxText(caption, Type.caption, lx.roles.accent, maxLines = 1) }
        content()
    }
}

@Composable
fun SmallIcon(name: String, description: String, onClick: () -> Unit) {
    val lx = LxTheme.current
    val icon = symbol(name) ?: return
    Box(
        Modifier.size(lx.tap).clip(RoundedCornerShape(lx.radiusButton))
            .clickable(role = Role.Button, onClickLabel = description, onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) { Icon(icon, null, Modifier.size(lx.u(1.5f)), tint = lx.ink2) }
}
