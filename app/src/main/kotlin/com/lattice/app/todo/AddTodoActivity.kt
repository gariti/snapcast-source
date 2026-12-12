package com.lattice.app.todo

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import com.lattice.app.Prefs
import com.lattice.app.PromptField
import com.lattice.app.R
import com.lattice.app.TodoComposeChips
import com.lattice.app.TodoTokens
import com.lattice.app.lx.ButtonKind
import com.lattice.app.lx.LxButton
import com.lattice.app.lx.LxText
import com.lattice.app.lx.LxTheme
import com.lattice.app.lx.Type
import kotlinx.coroutines.delay
import java.time.LocalDate

/**
 * The widget's `+` (W6): a small sheet over the home screen, not the app.
 * One field with the caret in it and the keyboard up; tokens colour as you
 * type and read back underneath; A / B / C set the priority. Add (lower
 * right, only once there is text) or the keyboard's Enter adds; Cancel,
 * Back or the scrim closes and keeps the draft for the next `+`. Rises and
 * sinks in 150 ms, instantly under reduce motion.
 */
class AddTodoActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        Todos.init(this)
        setContent {
            com.lattice.app.lx.LxTheme { AddSheet(onGone = { finish(); overridePendingTransition(0, 0) }) }
        }
    }
}

private const val KEY_DRAFT = "todo_draft"
private const val KEY_DRAFT_PRI = "todo_draft_priority"

@Composable
private fun AddSheet(onGone: () -> Unit) {
    val lx = LxTheme.current
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val prefs = remember { Prefs.of(ctx) }
    var text by rememberSaveable { mutableStateOf(prefs.getString(KEY_DRAFT, "") ?: "") }
    var priority by rememberSaveable { mutableStateOf(prefs.getString(KEY_DRAFT_PRI, "") ?: "") }
    val today = LocalDate.now()
    val shown = remember { MutableTransitionState(false).apply { targetState = true } }
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current

    fun close(keepDraft: Boolean) {
        prefs.edit().putString(KEY_DRAFT, if (keepDraft) text else "").putString(KEY_DRAFT_PRI, if (keepDraft) priority else "").apply()
        keyboard?.hide()
        shown.targetState = false
    }
    fun add() {
        if (text.isBlank()) return
        TodoStore.add(text, priority)
        close(keepDraft = false)
    }
    // Gone once the sink has finished.
    LaunchedEffect(shown.currentState, shown.targetState) { if (!shown.targetState && shown.isIdle) onGone() }
    LaunchedEffect(Unit) { delay(60); focus.requestFocus(); keyboard?.show() }
    BackHandler { close(keepDraft = true) }

    val ms = if (lx.reduceMotion) 0 else 150
    Box(Modifier.fillMaxSize()) {
        AnimatedVisibility(shown, enter = fadeIn(tween(ms)), exit = fadeOut(tween(ms))) {
            Box(
                Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.45f))
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { close(keepDraft = true) },
            )
        }
        AnimatedVisibility(
            shown,
            modifier = Modifier.align(Alignment.BottomCenter),
            enter = if (lx.reduceMotion) fadeIn(tween(0)) else slideInVertically(tween(ms)) { it } + fadeIn(tween(ms)),
            exit = if (lx.reduceMotion) fadeOut(tween(0)) else slideOutVertically(tween(ms)) { it } + fadeOut(tween(ms)),
        ) {
            val title = stringResource(R.string.todo_new)
            Column(
                Modifier.fillMaxWidth()
                    .windowInsetsPadding(WindowInsets.ime.union(WindowInsets.navigationBars))
                    .padding(horizontal = lx.u(0.6f), vertical = lx.u(0.6f))
                    .background(lx.roles.ground.copy(alpha = 0.96f), RoundedCornerShape(lx.radiusPane))
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
                    .padding(lx.u(1f))
                    .semantics { paneTitle = title },
            ) {
                LxText(title, Type.heading, maxLines = 1)
                Spacer(Modifier.height(lx.u(0.6f)))
                PromptField(
                    text, { text = it }, title,
                    focus = focus,
                    visualTransformation = remember(lx.roles.accent) { TodoTokens(lx.roles.accent) },
                    onEnter = { add() },
                )
                Spacer(Modifier.height(lx.u(0.4f)))
                TodoComposeChips(text, priority, today) { priority = it }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(lx.u(0.6f), Alignment.End)) {
                    LxButton(stringResource(R.string.cancel)) { close(keepDraft = true) }
                    if (text.isNotBlank()) LxButton(stringResource(R.string.todo_add), ButtonKind.Primary) { add() }
                }
            }
        }
    }
}
