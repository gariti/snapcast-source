package com.lattice.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Monitor
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.ViewColumn
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.lattice.app.lx.ButtonKind
import com.lattice.app.lx.LxAsk
import com.lattice.app.lx.LxButton
import com.lattice.app.lx.LxCaption
import com.lattice.app.lx.LxCard
import com.lattice.app.lx.LxDivider
import com.lattice.app.lx.LxRow
import com.lattice.app.lx.LxSection
import com.lattice.app.lx.LxWordmark
import org.json.JSONObject

/**
 * What to DO to one desk window (a long-press on its row): the compositor's
 * verbs as rows with a plain-words hint, never niri's names, and Close, which
 * asks in red.
 */
@Composable
fun WindowCard(
    desk: Link.Desk,
    id: Long?,
    enabled: Boolean,
    onDone: () -> Unit,
) {
    val w = desk.windows.firstOrNull { it.id == id } ?: desk.focused
    var moveOpen by remember { mutableStateOf(false) }
    var asking by remember { mutableStateOf(false) }

    fun unit(name: String) = JSONObject().put(name, JSONObject())
    /** The verbs that act on the focused column focus the window first — they have no window argument. */
    fun focusThen(vararg actions: JSONObject) {
        w ?: return
        Link.act("FocusWindow", "id" to w.id)
        actions.forEach { Link.act(it) }
        onDone()
    }

    Box {
    LxCard(
        active = true,
        top = {
            Column(Modifier.weight(1f)) {
                LxWordmark(w?.let { Names.windowTitle(it) } ?: stringResource(R.string.window))
                LxCaption(w?.let { Names.windowKind(it) } ?: stringResource(R.string.focus_something))
            }
        },
        tile = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (w != null) {
                    LxSection(stringResource(R.string.do_), here = true)
                    LxRow(stringResource(R.string.bring_to_front), icon = Icons.Filled.CenterFocusStrong, enabled = enabled) {
                        if (!w.visible) Link.act("ShowWindow", "id" to w.id)
                        Link.act("FocusWindow", "id" to w.id); onDone()
                    }
                    LxDivider()
                    LxRow(stringResource(R.string.fullscreen), icon = Icons.Filled.Fullscreen, enabled = enabled) {
                        Link.act("FullscreenWindow", "id" to w.id); onDone()
                    }
                    LxDivider()
                    LxRow(stringResource(R.string.maximize), stringResource(R.string.maximize_meta), icon = Icons.Filled.OpenInFull, enabled = enabled) {
                        focusThen(unit("MaximizeColumn"))
                    }
                    LxDivider()
                    if (w.floating) LxRow(stringResource(R.string.tile), stringResource(R.string.tile_meta), icon = Icons.Filled.ViewColumn, enabled = enabled) {
                        Link.act("ToggleWindowFloating", "id" to w.id); onDone()
                    } else LxRow(stringResource(R.string.float_), stringResource(R.string.float_meta), icon = Icons.Filled.PictureInPictureAlt, enabled = enabled) {
                        Link.act("ToggleWindowFloating", "id" to w.id); onDone()
                    }
                    LxDivider()
                    LxRow(stringResource(R.string.next_width), stringResource(R.string.next_width_meta), icon = Icons.Filled.SwapHoriz, enabled = enabled) {
                        focusThen(unit("SwitchPresetColumnWidth"))
                    }
                    LxDivider()
                    LxRow(stringResource(R.string.move), stringResource(R.string.move_meta), icon = Icons.Filled.SwapHoriz, chevron = true, current = moveOpen, enabled = enabled) {
                        moveOpen = !moveOpen
                    }
                    if (moveOpen) {
                        LxRow(stringResource(R.string.move_left), icon = Icons.Filled.KeyboardArrowLeft, enabled = enabled) { focusThen(unit("MoveColumnLeft")) }
                        LxRow(stringResource(R.string.move_right), icon = Icons.Filled.KeyboardArrowRight, enabled = enabled) { focusThen(unit("MoveColumnRight")) }
                        LxRow(stringResource(R.string.move_up), icon = Icons.Filled.ArrowUpward, enabled = enabled) { focusThen(unit("MoveWindowToWorkspaceUp")) }
                        LxRow(stringResource(R.string.move_down), icon = Icons.Filled.ArrowDownward, enabled = enabled) { focusThen(unit("MoveWindowToWorkspaceDown")) }
                        desk.outputs.filter { it.name != w.output }.forEach { o ->
                            LxRow(stringResource(R.string.move_to, Names.display(o.name, desk.outputs)), icon = Icons.Filled.Monitor, enabled = enabled) {
                                Link.act("MoveWindowToMonitor", "id" to w.id, "output" to o.name); onDone()
                            }
                        }
                    }
                    LxDivider()
                    if (w.visible) LxRow(stringResource(R.string.hide), stringResource(R.string.hide_meta), icon = Icons.Filled.VisibilityOff, enabled = enabled) {
                        Link.act("HideWindow", "id" to w.id); onDone()
                    } else LxRow(stringResource(R.string.show_window), icon = Icons.Filled.Visibility, enabled = enabled) {
                        Link.act("ShowWindow", "id" to w.id); onDone()
                    }
                }
            }
        },
        bottom = {
            Spacer(Modifier.weight(1f))
            // Close is the one destructive verb: it asks, in red.
            if (w != null) LxButton(stringResource(R.string.close), ButtonKind.Danger, enabled = enabled, contentDescription = stringResource(R.string.close_x, Names.windowTitle(w))) { asking = true }
        },
    )
    if (w != null) LxAsk(
        shown = asking,
        title = stringResource(R.string.close_ask, Names.windowTitle(w)),
        body = stringResource(R.string.close_ask_body),
        keep = stringResource(R.string.keep), confirm = stringResource(R.string.close),
        onKeep = { asking = false },
        onConfirm = { asking = false; Link.act("CloseWindow", "id" to w.id); onDone() },
    )
    }
}
