package com.lattice.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf

/**
 * What Android Back does on the stage, as one ordered decision (the user,
 * 2.0.0 on the phone: "the back button should just take me there", i.e. to
 * the session list):
 *
 *  1. an open dialog or menu closes (its own handler, which sits above the
 *     stage's: the chain stands aside), then an open sheet;
 *  2. the dial, if it is out, rolls back in;
 *  3. a conversation ends;
 *  4. the Desk page leaves its terminal / web view (a web page with history
 *     goes back a page first);
 *  5. a session page, the Desk page or the Todo page turns to the session list;
 *  6. on the list itself Back is the system's: the app leaves.
 */
object BackNav {
    enum class Page { Todo, Desk, List, Session }

    enum class Action { Dialog, CloseSheet, CloseDial, LeaveConversation, LeaveDeskView, ToList, Exit }

    data class State(
        val page: Page,
        val dialog: Boolean = false,
        val sheet: Boolean = false,
        val dialOut: Boolean = false,
        val conversing: Boolean = false,
        val deskView: Boolean = false,
    )

    fun decide(s: State): Action = when {
        s.dialog -> Action.Dialog
        s.sheet -> Action.CloseSheet
        s.dialOut -> Action.CloseDial
        s.conversing && s.page == Page.Session -> Action.LeaveConversation
        s.deskView && s.page == Page.Desk -> Action.LeaveDeskView
        s.page == Page.List -> Action.Exit
        else -> Action.ToList
    }

    /** Whether the stage's handler takes Back at all ([Action.Dialog]: the dialog's own does; [Action.Exit]: the system does). */
    fun handled(a: Action): Boolean = a != Action.Dialog && a != Action.Exit

    fun page(index: Int): Page = when (index) {
        SessionLogic.TODO -> Page.Todo
        SessionLogic.DESK -> Page.Desk
        SessionLogic.LIST -> Page.List
        else -> Page.Session
    }
}

/**
 * Where a page tells the stage's Back chain it has a mode Back leaves: the
 * session page's conversation, the Desk page's terminal / web view. Each is
 * the action that leaves it, or null.
 */
class BackSlots {
    var conversation by mutableStateOf<(() -> Unit)?>(null)
    var deskView by mutableStateOf<(() -> Unit)?>(null)
}

val LocalBackSlots = staticCompositionLocalOf { BackSlots() }
